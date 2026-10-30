/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

//! Arena storage for Gecko style structs.
//!
//! Style structs have no refcount. Each thread allocates them into its own
//! `StyleStructArenas`, and `ComputedValues` hold plain pointers to them.
//! Arena elements are only moved or freed by `collect_garbage`.
//!
//! Style worker threads register their arenas. After a parallel traversal,
//! the main thread appends them to a process-wide set with
//! `merge_worker_arenas`. The main thread allocates into its own arenas.
//! Other threads allocate into the process-wide set.
//!
//! `collect_garbage` runs on the main thread at a point where no style or
//! layout code is on the stack. It moves every struct that a live
//! `ComputedValues` references into fresh arenas and destroys the rest.

use crate::properties::{
    ComputedValues, StyleStructArenas, StyleStructCollector, add_unseen_struct_bytes,
    computed_values_arena,
};
use crate::thread_state;
use arc_arena::TypedArena;
use parking_lot::Mutex;
use std::cell::{Cell, UnsafeCell};
use std::fmt;
use std::marker::PhantomData;
use std::ops::{Deref, DerefMut};
use std::ptr::NonNull;
use std::sync::atomic::{AtomicUsize, Ordering};

/// A style struct type with an arena in `StyleStructArenas`.
pub trait ArenaAllocated: Sized {
    /// Returns the arena for `Self` in `arenas`.
    fn arena(arenas: &StyleStructArenas) -> &TypedArena<Self>;

    /// Copy-constructs `self` into the uninitialized `dst`.
    ///
    /// # Safety
    ///
    /// `dst` must be valid for writes and properly aligned.
    unsafe fn clone_to(&self, dst: *mut Self);
}

/// A shared pointer to an arena-allocated style struct.
pub struct StyleStructPtr<T>(NonNull<T>);

// SAFETY: The pointee is only accessed through shared references.
unsafe impl<T: Send + Sync> Send for StyleStructPtr<T> {}
unsafe impl<T: Send + Sync> Sync for StyleStructPtr<T> {}

impl<T> Clone for StyleStructPtr<T> {
    fn clone(&self) -> Self {
        *self
    }
}

impl<T> Copy for StyleStructPtr<T> {}

impl<T> StyleStructPtr<T> {
    /// Creates a pointer from a reference to an arena-allocated or leaked
    /// style struct.
    ///
    /// # Safety
    ///
    /// `value` must be an element of a style struct arena, or leaked.
    #[inline]
    pub unsafe fn from_ref(value: &T) -> Self {
        Self(NonNull::from(value))
    }

    /// Creates a pointer to a style struct that is never freed.
    pub fn from_static(value: &'static T) -> Self {
        Self(NonNull::from(value))
    }

    /// Returns the raw pointer.
    #[inline]
    pub fn as_ptr(self) -> *const T {
        self.0.as_ptr()
    }
}

impl<T> Deref for StyleStructPtr<T> {
    type Target = T;
    #[inline]
    fn deref(&self) -> &T {
        unsafe { self.0.as_ref() }
    }
}

impl<T: fmt::Debug> fmt::Debug for StyleStructPtr<T> {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        (**self).fmt(f)
    }
}

/// A unique, mutable pointer to an arena-allocated style struct that no
/// `ComputedValues` references yet.
pub struct OwnedStyleStruct<T>(NonNull<T>, PhantomData<T>);

unsafe impl<T: Send> Send for OwnedStyleStruct<T> {}
unsafe impl<T: Sync> Sync for OwnedStyleStruct<T> {}

impl<T: ArenaAllocated> OwnedStyleStruct<T> {
    /// Moves `value` into the current thread's arena.
    #[inline]
    pub fn new(value: T) -> Self {
        Self(
            with_arenas(|arenas| T::arena(arenas).alloc_ptr(value)),
            PhantomData,
        )
    }

    /// Clones `value` directly into the current thread's arena.
    #[inline]
    pub fn new_clone(value: &T) -> Self {
        unsafe { Self::new_with(|dst| value.clone_to(dst)) }
    }

    /// Constructs a value in place in the current thread's arena.
    ///
    /// # Safety
    ///
    /// `init` must fully initialize the value, and must not allocate style
    /// structs.
    pub unsafe fn new_with(init: impl FnOnce(*mut T)) -> Self {
        Self(
            with_arenas(|arenas| unsafe { T::arena(arenas).alloc_with(init) }),
            PhantomData,
        )
    }
}

impl<T> OwnedStyleStruct<T> {
    /// Gives up mutable access so that the struct can be shared.
    #[inline]
    pub fn shareable(self) -> StyleStructPtr<T> {
        StyleStructPtr(self.0)
    }
}

impl<T> Deref for OwnedStyleStruct<T> {
    type Target = T;
    #[inline]
    fn deref(&self) -> &T {
        unsafe { self.0.as_ref() }
    }
}

impl<T> DerefMut for OwnedStyleStruct<T> {
    #[inline]
    fn deref_mut(&mut self) -> &mut T {
        unsafe { self.0.as_mut() }
    }
}

#[derive(Clone, Copy, PartialEq)]
enum ThreadKind {
    Main,
    StyleWorker,
    Other,
}

struct LocalArenas {
    arenas: UnsafeCell<StyleStructArenas>,
    kind: ThreadKind,
    /// Whether `arenas` is in `WORKER_ARENAS`. Registration happens on first
    /// use, because the thread-local only has its final address then.
    registered: Cell<bool>,
}

#[derive(Clone, Copy, PartialEq)]
struct WorkerArenasPtr(*mut StyleStructArenas);

// SAFETY: See `merge_worker_arenas`.
unsafe impl Send for WorkerArenasPtr {}

/// The arenas of the live style worker threads.
static WORKER_ARENAS: Mutex<Vec<WorkerArenasPtr>> = Mutex::new(Vec::new());

/// Arenas whose owning thread exited or finished a traversal.
static SHARED_ARENAS: Mutex<Option<StyleStructArenas>> = Mutex::new(None);

fn append_to_shared(arenas: StyleStructArenas) {
    let mut shared = SHARED_ARENAS.lock();
    match *shared {
        Some(ref shared) => shared.append(arenas),
        None => *shared = Some(arenas),
    }
}

impl LocalArenas {
    fn new() -> Self {
        let state = thread_state::get();
        let kind = if state.is_worker() {
            ThreadKind::StyleWorker
        } else if state.is_layout() {
            ThreadKind::Main
        } else {
            ThreadKind::Other
        };
        LocalArenas {
            arenas: UnsafeCell::new(StyleStructArenas::default()),
            kind,
            registered: Cell::new(false),
        }
    }
}

impl Drop for LocalArenas {
    fn drop(&mut self) {
        // Hold the registry lock until the arenas are moved out, so that
        // `merge_worker_arenas` doesn't see a half-destroyed thread.
        let mut workers = WORKER_ARENAS.lock();
        if self.registered.get() {
            let ptr = WorkerArenasPtr(self.arenas.get());
            workers.retain(|p| *p != ptr);
        }
        append_to_shared(std::mem::take(self.arenas.get_mut()));
    }
}

thread_local! {
    static LOCAL_ARENAS: LocalArenas = LocalArenas::new();
}

#[inline]
fn with_arenas<R>(f: impl FnOnce(&StyleStructArenas) -> R) -> R {
    let mut f = Some(f);
    let result = LOCAL_ARENAS.try_with(|local| {
        match local.kind {
            ThreadKind::Other => return None,
            ThreadKind::StyleWorker if !local.registered.get() => register_worker(local),
            _ => {},
        }
        // SAFETY: Only this thread touches its arenas, except for
        // `merge_worker_arenas`, which runs while this thread is idle.
        Some((f.take().unwrap())(unsafe { &*local.arenas.get() }))
    });
    match result {
        Ok(Some(r)) => r,
        // This thread is neither the main thread nor a style worker, or the
        // thread-local was destroyed during thread exit.
        Ok(None) | Err(_) => {
            let mut shared = SHARED_ARENAS.lock();
            (f.take().unwrap())(shared.get_or_insert_with(Default::default))
        },
    }
}

#[cold]
fn register_worker(local: &LocalArenas) {
    WORKER_ARENAS
        .lock()
        .push(WorkerArenasPtr(local.arenas.get()));
    local.registered.set(true);
}

/// Moves the arenas of all style worker threads into the process-wide set.
///
/// # Safety
///
/// No style worker thread may allocate style structs while this runs. This
/// holds on the main thread after a parallel traversal has completed, because
/// style workers only compute styles during traversals.
pub unsafe fn merge_worker_arenas() {
    let workers = WORKER_ARENAS.lock();
    for worker in workers.iter() {
        let arenas = unsafe { std::mem::take(&mut *worker.0) };
        append_to_shared(arenas);
    }
}

/// The arena size after the last collection.
static LIVE_BYTES_AFTER_LAST_COLLECTION: AtomicUsize = AtomicUsize::new(0);

/// The value of `used_bytes` at the last call of `maybe_collect_garbage`, or
/// after the last collection.
static USED_BYTES_AT_LAST_CHECK: AtomicUsize = AtomicUsize::new(0);

/// Returns the bytes of the structs in the main thread's and the shared
/// arenas. Style worker arenas are empty outside traversals.
fn used_bytes() -> usize {
    let shared_bytes = SHARED_ARENAS.lock().as_ref().map_or(0, |a| a.used_bytes());
    let local_bytes = LOCAL_ARENAS
        .try_with(|local| unsafe { (*local.arenas.get()).used_bytes() })
        .unwrap_or(0);
    shared_bytes + local_bytes
}

/// Runs `collect_garbage` if the arenas have grown enough since the last
/// collection, as configured by the `layout.css.style-struct-gc.*` prefs.
/// Returns whether the arenas changed since the previous call, so that the
/// caller can schedule `collect_garbage_when_idle` once they stop changing.
///
/// # Safety
///
/// See `collect_garbage`.
pub unsafe fn maybe_collect_garbage() -> bool {
    let used = used_bytes();
    let changed = USED_BYTES_AT_LAST_CHECK.swap(used, Ordering::Relaxed) != used;
    let live = LIVE_BYTES_AFTER_LAST_COLLECTION.load(Ordering::Relaxed);
    let growth_percent = static_prefs::pref!("layout.css.style-struct-gc.growth-percent") as usize;
    let min_bytes =
        static_prefs::pref!("layout.css.style-struct-gc.min-megabytes") as usize * 1024 * 1024;
    if used < min_bytes.max(live * growth_percent / 100) {
        return changed;
    }
    unsafe { collect_garbage() };
    true
}

/// Collects garbage if more than a megabyte of structs was allocated since
/// the last collection, and frees the chunk pool. For use once style
/// computation has gone idle, because `maybe_collect_garbage` leaves up to
/// the growth factor's worth of garbage behind.
///
/// # Safety
///
/// See `collect_garbage`.
pub unsafe fn collect_garbage_when_idle() {
    let live = LIVE_BYTES_AFTER_LAST_COLLECTION.load(Ordering::Relaxed);
    if used_bytes() > live + 1024 * 1024 {
        unsafe { collect_garbage() };
    }
    release_chunk_pool();
}

/// Frees the chunks that the last collection kept for reuse. The next
/// collection keeps chunks again.
pub fn release_chunk_pool() {
    arc_arena::set_chunk_pool_limit(0);
}

/// Moves every style struct that a live `ComputedValues` references into
/// fresh arenas, and destroys the others.
///
/// # Safety
///
/// Must run on the main thread, with no style traversal in progress. No
/// other thread may compute styles or read `ComputedValues`. No pointer to a
/// style struct may exist outside a `ComputedValues`: in particular, no
/// `StyleBuilder` may be alive and no style or layout code may be on the
/// stack.
pub unsafe fn collect_garbage() {
    debug_assert!(thread_state::get().is_layout() && !thread_state::get().is_worker());
    unsafe { merge_worker_arenas() };
    let old = SHARED_ARENAS.lock().take().unwrap_or_default();
    let _ = LOCAL_ARENAS.try_with(|local| {
        old.append(std::mem::take(unsafe { &mut *local.arenas.get() }));
    });
    let start = gecko_profiler::ProfilerTime::now();
    let old_bytes = old.allocated_bytes();
    let mut collector = StyleStructCollector::new(old);
    let mut live_values = 0;
    for values in computed_values_arena().iter() {
        unsafe { collector.relocate(ComputedValues::inner_ptr(values.raw_ptr().as_ptr())) };
        live_values += 1;
    }
    let (new, garbage) = collector.finish();
    let new_bytes = new.allocated_bytes();
    LIVE_BYTES_AFTER_LAST_COLLECTION.store(new.used_bytes(), Ordering::Relaxed);
    USED_BYTES_AT_LAST_CHECK.store(new.used_bytes(), Ordering::Relaxed);
    append_to_shared(new);
    // Let the garbage's chunks serve the allocations until the next
    // collection, up to the size of the live structs. The next collection
    // runs when the arenas have grown by that much.
    arc_arena::set_chunk_pool_limit(new_bytes);
    let garbage_structs = garbage.len();
    drop(garbage);
    gecko_profiler::add_text_marker(
        "StyleStructGC",
        gecko_profiler::ProfilingCategoryPair::Layout(None),
        gecko_profiler::MarkerOptions {
            timing: gecko_profiler::MarkerTiming::interval_until_now_from(start),
            ..Default::default()
        },
        &format!(
            "{} live ComputedValues, {} structs destroyed, {} KB -> {} KB",
            live_values,
            garbage_structs,
            old_bytes / 1024,
            new_bytes / 1024
        ),
    );
}

/// Memory used by the style struct arenas and the `ComputedValues` arena.
#[derive(Default)]
pub struct ArenaMemoryStats {
    /// Bytes of chunk memory held by the style struct arenas.
    pub struct_chunk_bytes: usize,
    /// Bytes of allocated style structs, reachable or not.
    pub struct_used_bytes: usize,
    /// Bytes of distinct style structs that a live `ComputedValues`
    /// references, including the leaked default structs.
    pub struct_reachable_bytes: usize,
    /// Bytes of freed chunks kept for reuse.
    pub chunk_pool_bytes: usize,
    /// Bytes of chunk memory held by the `ComputedValues` arena.
    pub computed_values_chunk_bytes: usize,
    /// Bytes of live `ComputedValues`, excluding slot headers.
    pub computed_values_live_bytes: usize,
}

/// Measures the arenas.
///
/// # Safety
///
/// Must run on the main thread, with no style traversal in progress.
pub unsafe fn memory_stats() -> ArenaMemoryStats {
    debug_assert!(thread_state::get().is_layout() && !thread_state::get().is_worker());
    let mut stats = ArenaMemoryStats::default();
    let mut add = |arenas: &StyleStructArenas| {
        stats.struct_chunk_bytes += arenas.allocated_bytes();
        stats.struct_used_bytes += arenas.used_bytes();
    };
    if let Some(ref shared) = *SHARED_ARENAS.lock() {
        add(shared);
    }
    // SAFETY: Style workers are idle outside traversals; see
    // `merge_worker_arenas`.
    for worker in WORKER_ARENAS.lock().iter() {
        add(unsafe { &*worker.0 });
    }
    let _ = LOCAL_ARENAS.try_with(|local| add(unsafe { &*local.arenas.get() }));

    let cv_arena = computed_values_arena();
    let mut seen = rustc_hash::FxHashSet::default();
    let mut live_values = 0;
    for values in cv_arena.iter() {
        stats.struct_reachable_bytes += unsafe {
            add_unseen_struct_bytes(
                ComputedValues::inner_ptr(values.raw_ptr().as_ptr()),
                &mut seen,
            )
        };
        live_values += 1;
    }
    stats.chunk_pool_bytes = arc_arena::chunk_pool_bytes();
    stats.computed_values_chunk_bytes = cv_arena.allocated_bytes();
    stats.computed_values_live_bytes = live_values * std::mem::size_of::<ComputedValues>();
    stats
}

/// Drops every arena-allocated style struct.
///
/// # Safety
///
/// Must run on the main thread at shutdown. No style struct may be accessed
/// afterwards, and no style worker may be computing styles.
pub unsafe fn free_all_arenas() {
    unsafe { merge_worker_arenas() };
    let shared = SHARED_ARENAS.lock().take();
    drop(shared);
    let _ =
        LOCAL_ARENAS.try_with(|local| drop(unsafe { std::mem::take(&mut *local.arenas.get()) }));
    arc_arena::set_chunk_pool_limit(0);
}

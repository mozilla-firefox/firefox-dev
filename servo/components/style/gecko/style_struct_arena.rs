/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

//! Arena storage for Gecko style structs.
//!
//! Style structs have no refcount. They live in one process-wide `Heap` per
//! struct type, and `ComputedValues` hold plain pointers to them. Structs
//! never move, and only `collect_garbage` frees them.
//!
//! Each thread allocates through its own `StyleStructArenas`. Style worker
//! threads register theirs, so that the main thread can retire them before
//! a collection. Threads other than the main thread and style workers share
//! one set of allocators.
//!
//! `collect_garbage` runs on the main thread when no style traversal is in
//! progress and no `StyleBuilder` is alive. It marks every struct that a
//! live `ComputedValues` references and destroys the rest.

use crate::properties::{
    ComputedValues, StyleStructArenas, add_unseen_struct_bytes, computed_values_arena,
    mark_style_structs, style_struct_chunk_bytes, style_struct_used_bytes, sweep_style_structs,
};
use crate::thread_state;
use arc_arena::LocalAllocator;
use parking_lot::Mutex;
use std::cell::{Cell, UnsafeCell};
use std::fmt;
use std::marker::PhantomData;
use std::ops::{Deref, DerefMut};
use std::ptr::NonNull;
use std::sync::atomic::{AtomicUsize, Ordering};

/// A style struct type with an arena in `StyleStructArenas`.
pub trait ArenaAllocated: Sized + 'static {
    /// Returns the allocator for `Self` in `arenas`.
    fn arena(arenas: &StyleStructArenas) -> &LocalAllocator<Self>;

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

// SAFETY: See `for_each_idle_arenas`.
unsafe impl Send for WorkerArenasPtr {}

/// The arenas of the live style worker threads.
static WORKER_ARENAS: Mutex<Vec<WorkerArenasPtr>> = Mutex::new(Vec::new());

/// The allocators of threads other than the main thread and style workers.
static SHARED_ARENAS: Mutex<Option<StyleStructArenas>> = Mutex::new(None);

/// Bytes of structs that exited threads allocated since the last collection.
static EXITED_THREADS_ALLOCATED_BYTES: AtomicUsize = AtomicUsize::new(0);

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
        // Hold the registry lock until the allocators are retired, so that
        // the main thread doesn't see a half-destroyed thread.
        let mut workers = WORKER_ARENAS.lock();
        if self.registered.get() {
            let ptr = WorkerArenasPtr(self.arenas.get());
            workers.retain(|p| *p != ptr);
        }
        let arenas = self.arenas.get_mut();
        arenas.retire();
        EXITED_THREADS_ALLOCATED_BYTES.fetch_add(arenas.take_allocated_bytes(), Ordering::Relaxed);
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
        // `for_each_idle_arenas`, which runs while this thread is idle.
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

/// Calls `f` with the allocators of every thread. `shared` is the locked
/// content of `SHARED_ARENAS`, so that other threads can't allocate while
/// the caller holds the lock.
///
/// # Safety
///
/// Must run on the main thread with no style traversal in progress. Style
/// workers are idle then, because they only compute styles during
/// traversals.
unsafe fn for_each_idle_arenas(
    shared: &Option<StyleStructArenas>,
    mut f: impl FnMut(&StyleStructArenas),
) {
    if let Some(ref shared) = *shared {
        f(shared);
    }
    for worker in WORKER_ARENAS.lock().iter() {
        f(unsafe { &*worker.0 });
    }
    let _ = LOCAL_ARENAS.try_with(|local| f(unsafe { &*local.arenas.get() }));
}

/// The bytes of structs that survived the last collection.
static LIVE_BYTES_AFTER_LAST_COLLECTION: AtomicUsize = AtomicUsize::new(0);

/// The value of `used_bytes` at the last call of `maybe_collect_garbage`.
static USED_BYTES_AT_LAST_CHECK: AtomicUsize = AtomicUsize::new(0);

/// Returns the bytes of the structs that survived the last collection plus
/// the bytes allocated since. This is an upper bound of the allocated
/// structs, because freed slots are reused.
///
/// # Safety
///
/// See `for_each_idle_arenas`.
unsafe fn used_bytes() -> usize {
    let mut bytes = LIVE_BYTES_AFTER_LAST_COLLECTION.load(Ordering::Relaxed)
        + EXITED_THREADS_ALLOCATED_BYTES.load(Ordering::Relaxed);
    let shared = SHARED_ARENAS.lock();
    unsafe { for_each_idle_arenas(&shared, |arenas| bytes += arenas.allocated_bytes()) };
    bytes
}

/// Runs `collect_garbage` if the arenas have grown past the hard threshold
/// (`layout.css.style-struct-gc.hard-*` prefs). Otherwise sets
/// `wants_idle_collection` if they have grown past the soft threshold
/// (`growth-percent` and `min-megabytes`), so that the caller can schedule
/// `collect_garbage_in_idle_task`. Returns whether the arenas changed since
/// the previous call, so that the caller can schedule
/// `collect_garbage_when_idle` once they stop changing.
///
/// # Safety
///
/// See `collect_garbage`.
pub unsafe fn maybe_collect_garbage(wants_idle_collection: &mut bool) -> bool {
    let used = unsafe { used_bytes() };
    let changed = USED_BYTES_AT_LAST_CHECK.swap(used, Ordering::Relaxed) != used;
    let hard = hard_threshold();
    if used >= hard {
        unsafe { collect_garbage(GcTrigger::RefreshTick, used, hard) };
        *wants_idle_collection = false;
        return true;
    }
    *wants_idle_collection = used >= soft_threshold();
    changed
}

/// Like `maybe_collect_garbage`, for the end of a style flush. Scripts that
/// restyle in a loop never return to the event loop, so without this
/// their garbage would grow without bound.
///
/// # Safety
///
/// See `collect_garbage`.
pub unsafe fn maybe_collect_garbage_after_style_flush() {
    let used = unsafe { used_bytes() };
    let hard = hard_threshold();
    if used >= hard {
        unsafe { collect_garbage(GcTrigger::StyleFlush, used, hard) };
    }
}

/// Runs `collect_garbage` if the arenas have grown past the soft threshold.
/// For an idle task. Returns whether it collected.
///
/// # Safety
///
/// See `collect_garbage`.
pub unsafe fn collect_garbage_in_idle_task() -> bool {
    let used = unsafe { used_bytes() };
    let soft = soft_threshold();
    if used < soft {
        return false;
    }
    unsafe { collect_garbage(GcTrigger::IdleTask, used, soft) };
    true
}

fn threshold(growth_percent: u32, min_megabytes: u32) -> usize {
    let live = LIVE_BYTES_AFTER_LAST_COLLECTION.load(Ordering::Relaxed);
    (min_megabytes as usize * 1024 * 1024).max(live * growth_percent as usize / 100)
}

fn soft_threshold() -> usize {
    threshold(
        static_prefs::pref!("layout.css.style-struct-gc.growth-percent"),
        static_prefs::pref!("layout.css.style-struct-gc.min-megabytes"),
    )
}

fn hard_threshold() -> usize {
    threshold(
        static_prefs::pref!("layout.css.style-struct-gc.hard-growth-percent"),
        static_prefs::pref!("layout.css.style-struct-gc.hard-min-megabytes"),
    )
    .max(soft_threshold())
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
    let used = unsafe { used_bytes() };
    if used > live + 1024 * 1024 {
        unsafe { collect_garbage(GcTrigger::IdleTimer, used, live + 1024 * 1024) };
    }
    release_chunk_pool();
}

/// Frees the chunks that the last collection kept for reuse. The next
/// collection keeps chunks again.
pub fn release_chunk_pool() {
    arc_arena::set_chunk_pool_limit(0);
}

/// What started a collection.
#[derive(Clone, Copy, Debug, serde::Serialize, serde::Deserialize)]
enum GcTrigger {
    RefreshTick,
    StyleFlush,
    IdleTask,
    IdleTimer,
}

/// The profiler marker of one collection.
#[derive(Debug, serde::Serialize, serde::Deserialize)]
struct StyleStructGcMarker {
    trigger: GcTrigger,
    /// `used_bytes` when the collection started.
    used_bytes_before: u64,
    /// The `used_bytes` value that triggered this collection.
    threshold_bytes: u64,
    live_bytes: u64,
    destroyed_bytes: u64,
    destroyed_structs: u64,
    live_computed_values: u64,
    /// Bytes of struct chunks after the sweep.
    chunk_bytes: u64,
    freed_chunks: u64,
    chunk_pool_bytes: u64,
    mark_ms: f64,
    sweep_ms: f64,
    /// Time since the end of the previous collection, or 0 for the first.
    since_last_ms: f64,
}

impl gecko_profiler::ProfilerMarker for StyleStructGcMarker {
    fn marker_type_name() -> &'static str {
        "StyleStructGC"
    }

    fn marker_type_display() -> gecko_profiler::MarkerSchema {
        use gecko_profiler::schema::*;
        let mut schema = MarkerSchema::new(&[
            Location::MarkerChart,
            Location::MarkerTable,
            Location::TimelineOverview,
        ]);
        schema.set_all_labels(
            "{marker.data.trigger}: {marker.data.destroyed} destroyed, {marker.data.live} live",
        );
        schema.add_key_label_format("trigger", "Trigger", Format::UniqueString);
        schema.add_key_label_format("usedBefore", "Used before", Format::Bytes);
        schema.add_key_label_format("threshold", "Threshold", Format::Bytes);
        schema.add_key_label_format("live", "Live after", Format::Bytes);
        schema.add_key_label_format("destroyed", "Destroyed", Format::Bytes);
        schema.add_key_label_format("destroyedStructs", "Destroyed structs", Format::Integer);
        schema.add_key_label_format("liveCV", "Live ComputedValues", Format::Integer);
        schema.add_key_label_format("chunkBytes", "Chunks after", Format::Bytes);
        schema.add_key_label_format("freedChunks", "Freed chunks", Format::Integer);
        schema.add_key_label_format("poolBytes", "Chunk pool", Format::Bytes);
        schema.add_key_label_format("markMs", "Mark", Format::Milliseconds);
        schema.add_key_label_format("sweepMs", "Sweep", Format::Milliseconds);
        schema.add_key_label_format("sinceLastMs", "Since last GC", Format::Milliseconds);
        schema
    }

    fn stream_json_marker_data(&self, json_writer: &mut gecko_profiler::JSONWriter) {
        let trigger = match self.trigger {
            GcTrigger::RefreshTick => "RefreshTick",
            GcTrigger::StyleFlush => "StyleFlush",
            GcTrigger::IdleTask => "IdleTask",
            GcTrigger::IdleTimer => "IdleTimer",
        };
        json_writer.unique_string_property("trigger", trigger);
        json_writer.int_property("usedBefore", self.used_bytes_before as i64);
        json_writer.int_property("threshold", self.threshold_bytes as i64);
        json_writer.int_property("live", self.live_bytes as i64);
        json_writer.int_property("destroyed", self.destroyed_bytes as i64);
        json_writer.int_property("destroyedStructs", self.destroyed_structs as i64);
        json_writer.int_property("liveCV", self.live_computed_values as i64);
        json_writer.int_property("chunkBytes", self.chunk_bytes as i64);
        json_writer.int_property("freedChunks", self.freed_chunks as i64);
        json_writer.int_property("poolBytes", self.chunk_pool_bytes as i64);
        json_writer.float_property("markMs", self.mark_ms);
        json_writer.float_property("sweepMs", self.sweep_ms);
        json_writer.float_property("sinceLastMs", self.since_last_ms);
    }
}

thread_local! {
    /// When the previous collection ended. Only the main thread collects.
    static LAST_COLLECTION_END: Cell<Option<std::time::Instant>> = const { Cell::new(None) };
}

/// Destroys every style struct that no live `ComputedValues` references.
/// Structs don't move. `used` is the current `used_bytes`, and `threshold`
/// the value it exceeded.
///
/// # Safety
///
/// Must run on the main thread, with no style traversal in progress. No
/// other thread may compute styles, or create, drop or read
/// `ComputedValues`. Every pointer
/// to a style struct must be in a live `ComputedValues` or be a document-
/// independent default struct: in particular, no `StyleBuilder` may be
/// alive.
unsafe fn collect_garbage(trigger: GcTrigger, used: usize, threshold: usize) {
    debug_assert!(thread_state::get().is_layout() && !thread_state::get().is_worker());
    let start = gecko_profiler::ProfilerTime::now();
    let start_instant = std::time::Instant::now();
    // Hold the lock so that other threads can't allocate during the sweep.
    let shared = SHARED_ARENAS.lock();
    unsafe {
        for_each_idle_arenas(&shared, |arenas| {
            arenas.retire();
            arenas.take_allocated_bytes();
        })
    };
    EXITED_THREADS_ALLOCATED_BYTES.store(0, Ordering::Relaxed);
    let mut live_values = 0;
    // SAFETY: Per this function's requirements, no other thread creates or
    // drops `ComputedValues` now.
    unsafe {
        computed_values_arena().for_each_live_unsynchronized(|values| {
            mark_style_structs(ComputedValues::inner_ptr(values.as_ptr()));
            live_values += 1;
        })
    };
    let mark_end = std::time::Instant::now();
    // Let the pool take every chunk that the sweep frees. The heaps held
    // them until now, so this doesn't raise the peak, and the next
    // allocations reuse them instead of faulting in new memory.
    arc_arena::set_chunk_pool_limit(usize::MAX);
    let stats = unsafe { sweep_style_structs() };
    drop(shared);
    LIVE_BYTES_AFTER_LAST_COLLECTION.store(stats.live_bytes, Ordering::Relaxed);
    arc_arena::set_chunk_pool_limit(stats.freed_chunks * arc_arena::CHUNK_BYTES);
    let end = std::time::Instant::now();
    let previous_end = LAST_COLLECTION_END.with(|last| last.replace(Some(end)));
    if !gecko_profiler::current_thread_is_being_profiled_for_markers() {
        return;
    }
    gecko_profiler::add_marker(
        "StyleStructGC",
        gecko_profiler::ProfilingCategoryPair::Layout(None),
        gecko_profiler::MarkerOptions {
            timing: gecko_profiler::MarkerTiming::interval_until_now_from(start),
            ..Default::default()
        },
        StyleStructGcMarker {
            trigger,
            used_bytes_before: used as u64,
            threshold_bytes: threshold as u64,
            live_bytes: stats.live_bytes as u64,
            destroyed_bytes: stats.dropped_bytes as u64,
            destroyed_structs: stats.dropped as u64,
            live_computed_values: live_values as u64,
            chunk_bytes: style_struct_chunk_bytes() as u64,
            freed_chunks: stats.freed_chunks as u64,
            chunk_pool_bytes: arc_arena::chunk_pool_bytes() as u64,
            mark_ms: (mark_end - start_instant).as_secs_f64() * 1000.0,
            sweep_ms: (end - mark_end).as_secs_f64() * 1000.0,
            since_last_ms: previous_end.map_or(0.0, |p| (start_instant - p).as_secs_f64() * 1000.0),
        },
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
    /// references, including the default structs.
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
    {
        let shared = SHARED_ARENAS.lock();
        unsafe { for_each_idle_arenas(&shared, StyleStructArenas::retire) };
        stats.struct_chunk_bytes = style_struct_chunk_bytes();
        stats.struct_used_bytes = unsafe { style_struct_used_bytes() };
    }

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

/// Drops every style struct except the document-independent default
/// structs.
///
/// # Safety
///
/// Must run on the main thread at shutdown. No style struct may be accessed
/// afterwards, and no style worker may be computing styles.
pub unsafe fn free_all_arenas() {
    {
        let shared = SHARED_ARENAS.lock();
        unsafe { for_each_idle_arenas(&shared, StyleStructArenas::retire) };
        // Nothing is marked, so this destroys everything.
        unsafe { sweep_style_structs() };
    }
    arc_arena::set_chunk_pool_limit(0);
}

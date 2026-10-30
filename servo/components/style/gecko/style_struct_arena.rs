/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

//! Arena storage for Gecko style structs.
//!
//! Style structs have no refcount. Each thread allocates them into its own
//! `StyleStructArenas`, and `ComputedValues` hold plain pointers to them.
//! Arena elements are never moved or freed while the arena (or the arena its
//! chunks were appended to) is alive. Nothing frees them yet.
//!
//! Style worker threads register their arenas. After a parallel traversal,
//! the main thread appends them to a process-wide set with
//! `merge_worker_arenas`. Other threads keep their arenas until they exit.

use crate::properties::StyleStructArenas;
use crate::thread_state;
use arc_arena::TypedArena;
use parking_lot::Mutex;
use std::cell::{Cell, UnsafeCell};
use std::fmt;
use std::marker::PhantomData;
use std::ops::{Deref, DerefMut};
use std::ptr::NonNull;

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

struct LocalArenas {
    arenas: UnsafeCell<StyleStructArenas>,
    is_style_worker: bool,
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
        let is_style_worker = thread_state::get().is_worker();
        LocalArenas {
            arenas: UnsafeCell::new(StyleStructArenas::default()),
            is_style_worker,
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
        if local.is_style_worker && !local.registered.get() {
            register_worker(local);
        }
        // SAFETY: Only this thread touches its arenas, except for
        // `merge_worker_arenas`, which runs while this thread is idle.
        (f.take().unwrap())(unsafe { &*local.arenas.get() })
    });
    match result {
        Ok(r) => r,
        // The thread-local was destroyed during thread exit.
        Err(_) => {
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
}

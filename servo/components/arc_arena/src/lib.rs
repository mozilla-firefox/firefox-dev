/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

use std::alloc::{Layout, alloc, dealloc};
use std::iter::FromIterator;
use std::marker::PhantomData;
use std::mem::{self, MaybeUninit};
use std::ops::{Deref, DerefMut};
use std::ptr::{self, NonNull};
use std::str::FromStr;
use std::sync::atomic::Ordering::*;
use std::sync::atomic::{AtomicPtr, AtomicUsize, fence};

mod arena;
mod mark_sweep;

use arena::ArcArenaStorage;
pub use arena::{ArcArena, ArcArenaIter, LocalFreeList};
pub use mark_sweep::{
    CHUNK_BYTES, Heap, LocalAllocator, SweepStats, chunk_pool_bytes, set_chunk_pool_limit,
};

/* # ArcArena Architecture Overview

## Terminology

- **Slot owned by user**: A slot that holds a storage reference and is accessible via
  Arc, UniqueArc, or UniqueMaybeUninitArc. These slots contribute to the storage refcount.
  Includes both STATE_BUILDING (unique) and STATE_ACTIVE (shared) slots.
- **Initialized slot**: A slot in a chunk that has been set up with a header and storage pointer.
  Tracked by last_initialized in each chunk.
- **Arena-allocated**: A slot allocated from an ArcArena (vs detached/heap-allocated with Arc::new).

## Lazy Chunk Initialization

ArcArenaChunk uses lazy initialization to avoid O(capacity) overhead when allocating
large chunks. When a chunk is created:

1. Only the first slot is initialized (via initialize_first_slot)
2. Subsequent slots are initialized on-demand via atomic try_alloc_slot
3. The last_claimed and last_initialized counters track how many slots have been set up

This means:
- Chunk allocation is O(1) instead of O(capacity)
- Iterator only visits initialized slots (checks last_initialized)

## Storage Refcount Management

The storage refcount tracks:
- 1 for the ArcArena itself
- +1 for each slot owned by user code

Methods:
- acquire_storage_ref(): Called when giving a slot to user (alloc, alloc_unique, alloc_uninit)
- release_storage_ref(): Called when taking a slot back (ArcArena::drop, free_slot)

## Iteration and drop

The iterator only increments a refcount that is ARENA_ACTIVE and nonzero, like
`Weak::upgrade`. The thread whose `fetch_sub` takes the count from 1 to 0 owns
the slot exclusively: no iterator can revive it afterwards. Slots can be
reallocated while an iterator runs; the iterator then either skips the slot
or yields an Arc to the new value, both of which are fine.

## Memory Ordering Summary

- **Clone**: fetch_add(Acquire) - synchronizes with alloc/into_shared Release
- **Drop**: fetch_sub(Release), then fence(Acquire) for the last owner
- **Iterator**: CAS with Acquire - synchronizes with alloc/into_shared
*/

// State bits are stored in the top 2 bits of the refcount
const REFCOUNT_MASK: usize = usize::MAX >> 1;
const REFCOUNT_BIT_ARENA_ACTIVE: usize = !REFCOUNT_MASK;
const REFCOUNT_ARENA_UNIQUE: usize = 2; // ARENA_ACTIVE bit not set, so that iterator doesn't clone an Arc from this
const REFCOUNT_DETACHED_UNIQUE: usize = 1; // ARENA_ACTIVE bit not set because detached alloc
const REFCOUNT_ARENA_FREE: usize = 0; // ARENA_ACTIVE bit not set, so that the iterator fails its CAS when trying to increment during drop

/// Special refcount value that means the data is not reference counted,
/// and that the `Arc` is really acting as a read-only static reference.
const STATIC_REFCOUNT: usize = usize::MAX;

/// Extracts the state from a combined state+refcount value.
#[inline]
pub(crate) fn is_active_arena_slot(combined: usize) -> bool {
    (combined & REFCOUNT_BIT_ARENA_ACTIVE) == REFCOUNT_BIT_ARENA_ACTIVE
}

/// Extracts the refcount from a combined state+refcount value.
#[inline]
pub(crate) fn get_refcount(combined: usize) -> usize {
    combined & REFCOUNT_MASK
}

/// Header for an ArcSlot, containing refcount and metadata pointer.
/// Type-erased - doesn't depend on T. The T parameter is moved to methods.
#[repr(C)]
pub(crate) struct ArcSlotHeader {
    pub refcount: AtomicUsize,
    /// Dual-purpose pointer that changes meaning based on slot state:
    /// - STATE_FREE: points to next free slot header (linked list)
    /// - STATE_BUILDING/ACTIVE/DYING: points to ArcArenaStorage (or null for detached)
    pub link_ptr: AtomicPtr<()>,
}

impl ArcSlotHeader {
    /// Gets the value pointer from a header pointer.
    ///
    /// # Safety
    ///
    /// `header` must point to the header field of a valid `ArcSlot<T>`.
    #[inline]
    pub unsafe fn value_from_header_ptr<T>(header: NonNull<ArcSlotHeader>) -> NonNull<T> {
        let (_slot_layout, value_offset) =
            Self::layout_for_slot_with_value_layout(Layout::new::<T>());
        NonNull::new_unchecked((header.as_ptr() as *mut u8).add(value_offset) as *mut T)
    }

    /// Returns (slot_layout, offset_of_value_from_slot_addr)
    pub fn layout_for_slot_with_value_layout(value_layout: Layout) -> (Layout, usize) {
        let header_layout = Layout::new::<ArcSlotHeader>();
        header_layout.extend(value_layout).unwrap()
    }

    /// Gets the header from a possibly unsized value pointer.
    ///
    /// The header address is derived from `value_ptr` rather than from a
    /// reference, because a reference only carries provenance for the value
    /// and not for the header in front of it.
    ///
    /// # Safety
    ///
    /// `value_ptr` must point to the `value` field of a valid `ArcSlot<T>`.
    #[inline]
    unsafe fn from_unsized_value_ptr<T: ?Sized>(value_ptr: NonNull<T>) -> NonNull<ArcSlotHeader> {
        let (_slot_layout, value_offset) =
            ArcSlotHeader::layout_for_slot_with_value_layout(Layout::for_value(value_ptr.as_ref()));

        let computed_header =
            (value_ptr.as_ptr() as *mut u8).sub(value_offset) as *mut ArcSlotHeader;
        NonNull::new_unchecked(computed_header)
    }

    /// Gets the header from a value pointer (works with ?Sized types).
    ///
    /// # Safety
    ///
    /// `value_ptr` must point to the `value` field of a valid `ArcSlot<T>`.
    #[inline]
    unsafe fn from_value_ptr<T>(value_ptr: NonNull<T>) -> NonNull<ArcSlotHeader> {
        let (_slot_layout, value_offset) =
            ArcSlotHeader::layout_for_slot_with_value_layout(Layout::new::<T>());

        let computed_header =
            (value_ptr.as_ptr() as *mut u8).sub(value_offset) as *mut ArcSlotHeader;

        NonNull::new_unchecked(computed_header)
    }

    fn alloc_detached_slot_with_value_layout(
        initial_refcount: usize,
        value_layout: Layout,
    ) -> NonNull<u8> {
        let (slot_layout, value_offset) = Self::layout_for_slot_with_value_layout(value_layout);
        let header = alloc_detached_slot(initial_refcount, slot_layout);
        unsafe { NonNull::new_unchecked((header.as_ptr() as *mut u8).add(value_offset)) }
    }

    fn alloc_detached_slot<T>(initial_refcount: usize) -> NonNull<T> {
        let value_ptr =
            Self::alloc_detached_slot_with_value_layout(initial_refcount, Layout::new::<T>());
        value_ptr.cast()
    }
}

/// A slot in the arena containing a reference-counted value.
#[repr(C)]
pub(crate) struct ArcSlot<T> {
    pub header: ArcSlotHeader,
    pub value: T,
}

/// A uniquely-owned Arc containing uninitialized data.
pub struct UniqueMaybeUninitArc<T>(NonNull<MaybeUninit<T>>);

unsafe impl<T: Send> Send for UniqueMaybeUninitArc<T> {}
unsafe impl<T: Sync> Sync for UniqueMaybeUninitArc<T> {}

impl<T> Default for UniqueMaybeUninitArc<T> {
    fn default() -> Self {
        Self::new()
    }
}

fn alloc_detached_slot(initial_refcount: usize, slot_layout: Layout) -> NonNull<ArcSlotHeader> {
    unsafe {
        let ptr = alloc(slot_layout) as *mut ArcSlotHeader;
        if ptr.is_null() {
            std::alloc::handle_alloc_error(slot_layout);
        }

        // Initialize header
        ptr::write(
            ptr,
            ArcSlotHeader {
                refcount: AtomicUsize::new(initial_refcount),
                link_ptr: AtomicPtr::new(ptr::null_mut()),
            },
        );

        NonNull::new_unchecked(ptr)
    }
}

impl<T> UniqueMaybeUninitArc<T> {
    /// Creates a new detached UniqueMaybeUninitArc (not allocated from an arena).
    pub fn new() -> Self {
        // Allocate slot on heap, and don't initialize value (it's MaybeUninit)
        let value_ptr = ArcSlotHeader::alloc_detached_slot::<T>(REFCOUNT_DETACHED_UNIQUE);
        UniqueMaybeUninitArc(value_ptr.cast())
    }

    /// Assumes the value is initialized and converts to UniqueArc.
    ///
    /// # Safety
    ///
    /// The caller must ensure the value has been properly initialized.
    pub unsafe fn assume_init(self) -> UniqueArc<T> {
        let ptr = self.0.cast::<T>();
        mem::forget(self);
        UniqueArc(ptr)
    }

    /// Writes a value and converts to UniqueArc.
    pub fn write(mut self, value: T) -> UniqueArc<T> {
        unsafe {
            self.0.as_mut().write(value);
            self.assume_init()
        }
    }
}

impl<T> Deref for UniqueMaybeUninitArc<T> {
    type Target = MaybeUninit<T>;

    fn deref(&self) -> &MaybeUninit<T> {
        unsafe { self.0.as_ref() }
    }
}

impl<T> DerefMut for UniqueMaybeUninitArc<T> {
    fn deref_mut(&mut self) -> &mut MaybeUninit<T> {
        unsafe { self.0.as_mut() }
    }
}

unsafe fn drop_unique_arc_after_value_drop(header_ptr: NonNull<ArcSlotHeader>, layout: Layout) {
    let header = unsafe { header_ptr.as_ref() };
    let refcount = header.refcount.load(Relaxed);

    // Check if arena-allocated or detached
    if refcount == REFCOUNT_ARENA_UNIQUE {
        // Arena-allocated: free to arena
        let storage_ptr = header.link_ptr.load(Relaxed) as *const ArcArenaStorage;
        debug_assert!(!storage_ptr.is_null());
        header.refcount.store(REFCOUNT_ARENA_FREE, Release);
        unsafe { (*storage_ptr).free_slot(header_ptr) };
        unsafe { ArcArenaStorage::release_storage_ref(storage_ptr) };
    } else {
        // Detached: deallocate directly
        debug_assert_eq!(refcount, REFCOUNT_DETACHED_UNIQUE);
        let slot_addr = header_ptr.as_ptr() as *mut u8;
        unsafe { dealloc(slot_addr, layout) };
    }
}

impl<T> Drop for UniqueMaybeUninitArc<T> {
    fn drop(&mut self) {
        // Do not drop the value - it may not be initialized

        let header_ptr = unsafe { ArcSlotHeader::from_value_ptr::<T>(self.0.cast()) };
        let layout = Layout::new::<ArcSlot<T>>();
        unsafe {
            drop_unique_arc_after_value_drop(header_ptr, layout);
        }
    }
}

/// A uniquely-owned Arc that allows mutation.
pub struct UniqueArc<T>(NonNull<T>);

unsafe impl<T: Send> Send for UniqueArc<T> {}
unsafe impl<T: Sync> Sync for UniqueArc<T> {}

impl<T> UniqueArc<T> {
    /// Creates a new detached UniqueArc (not allocated from an arena).
    pub fn new(value: T) -> Self {
        let mut maybe_uninit = UniqueMaybeUninitArc::new();
        let value_ptr = maybe_uninit.as_mut_ptr();
        unsafe { ptr::write(value_ptr, value) };
        unsafe { maybe_uninit.assume_init() }
    }

    /// Converts this UniqueArc into a shared Arc.
    pub fn into_shared(self) -> Arc<T> {
        let ptr = self.0;
        let header_ptr = unsafe { ArcSlotHeader::from_value_ptr(ptr) };
        let header = unsafe { header_ptr.as_ref() };
        let refcount = header.refcount.load(Relaxed);
        if refcount == REFCOUNT_ARENA_UNIQUE {
            header
                .refcount
                .store(REFCOUNT_BIT_ARENA_ACTIVE | 1, Release);
        } else {
            debug_assert_eq!(refcount, REFCOUNT_DETACHED_UNIQUE);
        }
        mem::forget(self);
        Arc(ptr)
    }
}

impl<T> Deref for UniqueArc<T> {
    type Target = T;

    fn deref(&self) -> &T {
        unsafe { self.0.as_ref() }
    }
}

impl<T> DerefMut for UniqueArc<T> {
    fn deref_mut(&mut self) -> &mut T {
        unsafe { self.0.as_mut() }
    }
}

impl<T> Drop for UniqueArc<T> {
    fn drop(&mut self) {
        // Drop the value
        unsafe { ptr::drop_in_place(self.0.as_ptr()) };

        let header_ptr = unsafe { ArcSlotHeader::from_value_ptr::<T>(self.0) };
        let layout = Layout::new::<ArcSlot<T>>();
        unsafe {
            drop_unique_arc_after_value_drop(header_ptr, layout);
        }
    }
}

/// A reference-counted pointer.
///
/// Can be allocated from an ArcArena or created independently with Arc::new().
#[derive(Debug)]
pub struct Arc<T: ?Sized>(NonNull<T>);

unsafe impl<T: ?Sized + Send + Sync> Send for Arc<T> {}
unsafe impl<T: ?Sized + Send + Sync> Sync for Arc<T> {}

impl<T> Arc<T> {
    /// Creates a new detached Arc (not allocated from an arena).
    ///
    /// This Arc can be used independently without an arena and will be
    /// deallocated directly when the last reference is dropped.
    pub fn new(value: T) -> Self {
        let value_ptr = ArcSlotHeader::alloc_detached_slot::<T>(1);
        unsafe { ptr::write(value_ptr.as_ptr(), value) };
        Arc(value_ptr)
    }

    /// Creates an intentionally-leaked Arc that will never be deallocated.
    ///
    /// The allocation will leak, but the Arc can still be cloned and used normally.
    /// This is useful for values that need to live for the entire program duration.
    pub fn new_leaked(value: T) -> Self {
        let arc = Self::new(value);
        // Mark as intentionally leaked by setting to STATIC_REFCOUNT
        unsafe {
            let header = ArcSlotHeader::from_value_ptr(arc.0);
            header.as_ref().refcount.store(STATIC_REFCOUNT, Release);
        }
        arc
    }

    /// Creates a new static Arc in the allocation provided by the `alloc` function.
    ///
    /// The Arc will have STATIC_REFCOUNT and will never be deallocated.
    /// The `alloc` function must return a pointer into a static allocation suitable
    /// for storing data with the given `Layout`. The pointer returned by `alloc` will
    /// not be freed.
    ///
    /// # Safety
    ///
    /// - The `alloc` function must return a valid pointer for the given layout
    /// - The pointer must point to a static allocation that will never be freed
    /// - The memory must be properly aligned for `ArcSlot<T>`
    pub unsafe fn new_static<F>(alloc: F, value: T) -> Self
    where
        F: FnOnce(Layout) -> *mut u8,
    {
        let layout = Layout::new::<ArcSlot<T>>();
        let ptr = alloc(layout) as *mut ArcSlot<T>;

        // Initialize header with STATIC_REFCOUNT (use addr_of_mut to avoid creating refs to uninitialized memory)
        let header = ptr::addr_of_mut!((*ptr).header);
        ptr::addr_of_mut!((*header).refcount).write(AtomicUsize::new(STATIC_REFCOUNT));
        ptr::addr_of_mut!((*header).link_ptr).write(AtomicPtr::new(ptr::null_mut()));

        // Initialize value
        let value_ptr = ptr::addr_of_mut!((*ptr).value);
        ptr::write(value_ptr, value);

        // Return Arc pointing to value
        Arc(NonNull::new_unchecked(value_ptr))
    }

    /// Converts this Arc into a raw pointer.
    pub fn into_raw(self) -> *const T {
        let ptr = self.0.as_ptr();
        mem::forget(self);
        ptr
    }

    /// Returns a mutable reference to the value if this is the only reference.
    ///
    /// Returns `None` if there are other `Arc` instances pointing to the same value.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// let mut arc = Arc::new(42);
    /// *Arc::get_mut(&mut arc).unwrap() = 100;
    /// assert_eq!(*arc, 100);
    ///
    /// let arc2 = arc.clone();
    /// assert!(Arc::get_mut(&mut arc).is_none());
    /// ```
    pub fn get_mut(this: &mut Arc<T>) -> Option<&mut T> {
        if this.is_unique() {
            unsafe { Some(&mut *this.0.as_ptr()) }
        } else {
            None
        }
    }

    /// Makes a mutable reference to the `Arc`, cloning if necessary.
    ///
    /// If this is the only reference to the value, returns a mutable reference.
    /// Otherwise, clones the value and returns a mutable reference to the new value.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// let mut arc1 = Arc::new(String::from("hello"));
    /// let arc2 = arc1.clone();
    ///
    /// // This will clone because arc2 exists
    /// Arc::make_mut(&mut arc1).push_str(" world");
    ///
    /// assert_eq!(*arc1, "hello world");
    /// assert_eq!(*arc2, "hello");  // arc2 unchanged
    /// ```
    pub fn make_mut(this: &mut Arc<T>) -> &mut T
    where
        T: Clone,
    {
        if !this.is_unique() {
            // Clone the value and replace this Arc
            let cloned = T::clone(&**this);
            *this = Arc::new(cloned);
        }
        unsafe { &mut *this.0.as_ptr() }
    }

    /// Converts this `Arc<T>` into an `Arc<U>` where `U` is an unsized type.
    ///
    /// This is a low-level primitive that allows converting concrete types to trait
    /// objects or other unsized types. The caller must ensure that the conversion
    /// from `&T` to `&U` is valid (i.e., `T` implements the trait `U` if `U` is a
    /// trait object).
    ///
    /// # Safety
    ///
    /// The caller must ensure that:
    /// - If `U` is `dyn Trait`, then `T` must implement `Trait`
    /// - `f` returns its argument, unsized to `U` (e.g. `|p| p as *mut dyn Trait`)
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// trait MyTrait {
    ///     fn value(&self) -> i32;
    /// }
    ///
    /// struct MyStruct(i32);
    /// impl MyTrait for MyStruct {
    ///     fn value(&self) -> i32 { self.0 }
    /// }
    ///
    /// let concrete = Arc::new(MyStruct(42));
    /// let trait_obj: Arc<dyn MyTrait> = unsafe {
    ///     Arc::unsize_unchecked(concrete, |x: *mut MyStruct| x as *mut dyn MyTrait)
    /// };
    /// assert_eq!(trait_obj.value(), 42);
    /// ```
    pub unsafe fn unsize_unchecked<U: ?Sized, F>(self, f: F) -> Arc<U>
    where
        F: FnOnce(*mut T) -> *mut U,
    {
        // The closure performs the unsizing cast on a raw pointer, which keeps
        // provenance for the header.
        let fat_ptr = f(self.0.as_ptr());

        // Forget self to avoid decrementing refcount
        mem::forget(self);

        // Return Arc with fat pointer
        Arc(NonNull::new_unchecked(fat_ptr))
    }
}

impl<T> Arc<[T]> {
    /// Creates an Arc containing a slice by cloning the elements.
    pub fn from_slice(slice: &[T]) -> Self
    where
        T: Clone,
    {
        slice.iter().cloned().collect()
    }
}

impl<T> FromIterator<T> for Arc<[T]> {
    fn from_iter<I: IntoIterator<Item = T>>(iter: I) -> Self {
        // Collect items to determine count
        // TODO: Use ExactSizeIter
        let items: Vec<T> = iter.into_iter().collect();
        let count = items.len();

        let slice_layout = Layout::array::<T>(count).unwrap();
        let value_ptr = ArcSlotHeader::alloc_detached_slot_with_value_layout(1, slice_layout);
        let slice_ptr = value_ptr.as_ptr() as *mut T;

        unsafe {
            // Write slice elements
            for (i, item) in items.into_iter().enumerate() {
                ptr::write(slice_ptr.wrapping_add(i), item);
            }

            // Create the fat pointer without going through a reference, so
            // that it keeps provenance for the header.
            let fat_ptr = ptr::slice_from_raw_parts_mut(slice_ptr, count);

            Arc(NonNull::new_unchecked(fat_ptr))
        }
    }
}

impl FromStr for Arc<str> {
    type Err = std::convert::Infallible;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        let bytes = s.as_bytes();
        let len = bytes.len();

        // Calculate layout for header + bytes
        let bytes_layout = Layout::array::<u8>(len).unwrap();
        let value_ptr = ArcSlotHeader::alloc_detached_slot_with_value_layout(1, bytes_layout);
        let str_ptr = value_ptr.as_ptr();
        unsafe {
            // Copy string bytes
            ptr::copy_nonoverlapping(bytes.as_ptr(), str_ptr, len);

            // Create the fat pointer without going through a reference, so
            // that it keeps provenance for the header.
            let fat_ptr = ptr::slice_from_raw_parts_mut(str_ptr, len) as *mut str;

            Ok(Arc(NonNull::new_unchecked(fat_ptr)))
        }
    }
}

impl<T: ?Sized> Arc<T> {
    /// Creates an Arc from a raw pointer.
    ///
    /// # Safety
    ///
    /// The pointer must have been obtained from Arc::into_raw.
    pub unsafe fn from_raw(ptr: *const T) -> Self {
        Arc(NonNull::new_unchecked(ptr as *mut T))
    }

    /// Creates an Arc from a raw pointer and increments the refcount.
    ///
    /// This is equivalent to calling `from_raw()` and then `clone()`, but more efficient.
    /// Useful for FFI scenarios where you need to create a new Arc from a pointer
    /// without consuming the original reference.
    ///
    /// # Safety
    ///
    /// The pointer must have been obtained from Arc::into_raw or point to a valid Arc allocation.
    pub unsafe fn from_raw_addrefed(ptr: *const T) -> Self {
        let arc = Self::from_raw(ptr);
        mem::forget(arc.clone());
        arc
    }

    /// Returns the refcount header for this Arc.
    fn header(&self) -> &ArcSlotHeader {
        unsafe { ArcSlotHeader::from_unsized_value_ptr(self.0).as_ref() }
    }

    /// Returns the storage header for this Arc, or None if this is a detached Arc.
    fn storage_header(&self) -> Option<&ArcArenaStorage> {
        unsafe {
            let header = self.header();
            let storage_ptr = header.link_ptr.load(Relaxed) as *const ArcArenaStorage;
            if storage_ptr.is_null() {
                None
            } else {
                Some(&*storage_ptr)
            }
        }
    }

    /// Returns true if this Arc was allocated from an arena.
    pub fn is_arena_allocated(&self) -> bool {
        self.storage_header().is_some()
    }

    /// Compares two `Arc`s by pointer equality.
    ///
    /// Returns `true` if the two `Arc`s point to the same allocation
    /// (not just equal values, but the same memory location).
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// let arc1 = Arc::new(5);
    /// let arc2 = arc1.clone();
    /// let arc3 = Arc::new(5);
    ///
    /// assert!(Arc::ptr_eq(&arc1, &arc2));  // Same allocation
    /// assert!(!Arc::ptr_eq(&arc1, &arc3)); // Different allocations
    /// ```
    pub fn ptr_eq(this: &Arc<T>, other: &Arc<T>) -> bool {
        ptr::eq(this.0.as_ptr(), other.0.as_ptr())
    }

    /// Returns `true` if this is the only reference to the value.
    ///
    /// This checks if the refcount is exactly 1, meaning no other `Arc`
    /// instances point to the same value. Note that this uses `Acquire`
    /// ordering to ensure proper synchronization.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// let arc = Arc::new(5);
    /// assert!(arc.is_unique());
    ///
    /// let arc2 = arc.clone();
    /// assert!(!arc.is_unique());
    /// assert!(!arc2.is_unique());
    ///
    /// drop(arc2);
    /// assert!(arc.is_unique());
    /// ```
    pub fn is_unique(&self) -> bool {
        let header = self.header();
        let combined = header.refcount.load(Acquire);
        let refcount = get_refcount(combined);
        refcount == 1
    }

    /// Returns a raw pointer to the value.
    ///
    /// The pointer is suitable for use with `Arc::from_raw`.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// let arc = Arc::new(42);
    /// let ptr = arc.raw_ptr();
    /// // ptr points to the same location as &*arc
    /// ```
    pub fn raw_ptr(&self) -> NonNull<T> {
        self.0
    }

    /// Returns a raw pointer to the allocation.
    ///
    /// This returns a pointer to the beginning of the allocation (the header),
    /// which is useful for debugging and introspection.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    /// use std::ffi::c_void;
    ///
    /// let arc = Arc::new(42);
    /// let heap_ptr: *const c_void = arc.heap_ptr();
    /// // heap_ptr points to the ArcSlot header
    /// ```
    pub fn heap_ptr(&self) -> *const std::ffi::c_void {
        if self.is_static() {
            ptr::null()
        } else {
            unsafe {
                ArcSlotHeader::from_unsized_value_ptr(self.0).as_ptr() as *const std::ffi::c_void
            }
        }
    }

    /// Returns whether this Arc is a static reference that will never be deallocated.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// let normal = Arc::new(42);
    /// assert!(!normal.is_static());
    ///
    /// let leaked = Arc::new_leaked(42);
    /// assert!(leaked.is_static());
    /// ```
    pub fn is_static(&self) -> bool {
        // Using relaxed ordering is safe since static refcount never changes
        let header = self.header();
        header.refcount.load(Relaxed) == STATIC_REFCOUNT
    }

    /// Creates an `ArcBorrow` from this `Arc`.
    ///
    /// This allows you to pass around a reference to the Arc-backed data without
    /// modifying the refcount. The `ArcBorrow` is a lightweight, `Copy` type.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// let arc = Arc::new(42);
    /// let borrow = arc.borrow_arc();
    ///
    /// assert_eq!(*borrow, 42);
    ///
    /// // Can clone the borrow cheaply (it's Copy)
    /// let borrow2 = borrow;
    /// assert_eq!(*borrow2, 42);
    /// ```
    pub fn borrow_arc(&self) -> ArcBorrow<'_, T> {
        ArcBorrow(self.0, PhantomData)
    }

    unsafe fn drop_slow(
        &mut self,
        header_ptr: *const ArcSlotHeader,
        value_ptr: *mut T,
        combined_before_decrement: usize,
    ) {
        fence(Acquire);
        if is_active_arena_slot(combined_before_decrement) {
            // Arena-allocated. Our decrement took the count to zero, so we own
            // the slot exclusively.
            (*header_ptr).refcount.store(REFCOUNT_ARENA_FREE, Relaxed);
            let storage_ptr = (*header_ptr).link_ptr.load(Relaxed) as *const ArcArenaStorage;
            debug_assert!(!storage_ptr.is_null());
            ptr::drop_in_place(value_ptr);
            (*storage_ptr).free_slot(NonNull::new_unchecked(header_ptr as *mut ArcSlotHeader));
            ArcArenaStorage::release_storage_ref(storage_ptr);
        } else {
            // Detached Arc: deallocate directly
            let value_layout = Layout::for_value(&*value_ptr);
            ptr::drop_in_place(value_ptr);
            let (slot_layout, _) = ArcSlotHeader::layout_for_slot_with_value_layout(value_layout);
            dealloc(header_ptr as *mut u8, slot_layout);
        }
    }
}

impl<T: ?Sized> Clone for Arc<T> {
    fn clone(&self) -> Self {
        let header = self.header();

        // Check for static references (using relaxed ordering is safe since
        // static refcount never changes)
        let combined = header.refcount.load(Relaxed);
        if combined == STATIC_REFCOUNT {
            // Static references don't need refcount modification
            return Arc(self.0);
        }

        // TODO: Document:
        // - what does this do for arena vs detached allocations
        // - how does it interact with the arena iterator (it doesn't really)
        header.refcount.fetch_add(1, Acquire);

        Arc(self.0)
    }
}

impl<T: ?Sized> Deref for Arc<T> {
    type Target = T;

    fn deref(&self) -> &T {
        unsafe { self.0.as_ref() }
    }
}

impl<T: ?Sized> Drop for Arc<T> {
    fn drop(&mut self) {
        unsafe {
            let value_ptr = self.0.as_ptr();
            let header_ptr = ArcSlotHeader::from_unsized_value_ptr(self.0);

            // Check for static references (using relaxed ordering is safe since
            // static refcount never changes)
            if header_ptr.as_ref().refcount.load(Relaxed) == STATIC_REFCOUNT {
                // Static references are never dropped
                return;
            }

            // Atomically decrement refcount
            let old_combined = header_ptr.as_ref().refcount.fetch_sub(1, Release);
            let old_refcount = get_refcount(old_combined);

            if old_refcount == 1 {
                // We were the last owner
                self.drop_slow(header_ptr.as_ptr(), value_ptr, old_combined);
            }
        }
    }
}

/// A "borrowed `Arc`" - a reference to an `Arc`-backed value without modifying the refcount.
///
/// This type allows you to pass around references to Arc-backed data without
/// incrementing/decrementing the reference count. It's useful for FFI or when you need
/// to temporarily treat a reference as if it were an `Arc` without the refcount overhead.
///
/// `ArcBorrow` is `Copy` and cheap to pass around.
///
/// # Example
///
/// ```
/// use arc_arena::{Arc, ArcBorrow};
///
/// let arc = Arc::new(42);
/// let borrow: ArcBorrow<i32> = arc.borrow_arc();
///
/// // Use the borrow
/// assert_eq!(*borrow, 42);
///
/// // Clone into a real Arc if needed
/// let arc2 = borrow.clone_arc();
/// assert_eq!(*arc2, 42);
/// ```
pub struct ArcBorrow<'a, T: 'a + ?Sized>(NonNull<T>, PhantomData<&'a T>);

unsafe impl<'a, T: ?Sized + Sync> Send for ArcBorrow<'a, T> {}
unsafe impl<'a, T: ?Sized + Sync> Sync for ArcBorrow<'a, T> {}

impl<'a, T: ?Sized> Copy for ArcBorrow<'a, T> {}

impl<'a, T: ?Sized> Clone for ArcBorrow<'a, T> {
    #[inline]
    fn clone(&self) -> Self {
        *self
    }
}

impl<'a, T: ?Sized> Deref for ArcBorrow<'a, T> {
    type Target = T;

    #[inline]
    fn deref(&self) -> &T {
        unsafe { self.0.as_ref() }
    }
}

impl<'a, T: ?Sized> ArcBorrow<'a, T> {
    /// Clone this as an `Arc<T>`. This bumps the refcount.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// let arc = Arc::new(String::from("hello"));
    /// let borrow = arc.borrow_arc();
    /// let arc2 = borrow.clone_arc();
    ///
    /// assert_eq!(*arc2, "hello");
    /// ```
    #[inline]
    pub fn clone_arc(&self) -> Arc<T> {
        let arc = unsafe { Arc::from_raw(self.0.as_ptr()) };
        // Increment refcount by cloning and forgetting
        mem::forget(arc.clone());
        arc
    }

    /// For constructing from a reference known to be Arc-backed,
    /// e.g. if we obtain such a reference over FFI.
    ///
    /// # Safety
    ///
    /// The reference must point to a value inside an `Arc` allocation.
    ///
    /// Under Stacked Borrows, a reference only has provenance for the value,
    /// not for the refcount header in front of it, so cloning or comparing
    /// refcounts through the result is UB there. Prefer `from_ptr`.
    #[inline]
    pub unsafe fn from_ref(r: &'a T) -> Self {
        ArcBorrow(NonNull::from(r), PhantomData)
    }

    /// For constructing from a raw pointer known to be Arc-backed, e.g. one
    /// obtained over FFI.
    ///
    /// # Safety
    ///
    /// `ptr` must point to a value inside an `Arc` allocation that stays alive
    /// for `'a`, with provenance for the whole allocation.
    #[inline]
    pub unsafe fn from_ptr(ptr: NonNull<T>) -> Self {
        ArcBorrow(ptr, PhantomData)
    }

    /// Compare two `ArcBorrow`s via pointer equality.
    ///
    /// Will only return true if they come from the same allocation.
    pub fn ptr_eq(this: &Self, other: &Self) -> bool {
        ptr::eq(this.0.as_ptr(), other.0.as_ptr())
    }

    /// Temporarily converts this borrow into a bonafide Arc and exposes it to the
    /// provided callback. The refcount is not modified.
    ///
    /// This is useful when you need to call a function that expects an `&Arc<T>`
    /// but you only have an `ArcBorrow<T>`.
    ///
    /// # Example
    ///
    /// ```
    /// use arc_arena::Arc;
    ///
    /// fn takes_arc_ref(arc: &Arc<i32>) -> i32 {
    ///     **arc * 2
    /// }
    ///
    /// let arc = Arc::new(21);
    /// let borrow = arc.borrow_arc();
    ///
    /// let result = borrow.with_arc(|arc_ref| takes_arc_ref(arc_ref));
    /// assert_eq!(result, 42);
    /// ```
    #[inline]
    pub fn with_arc<F, U>(&self, f: F) -> U
    where
        F: FnOnce(&Arc<T>) -> U,
    {
        // Synthesize transient Arc, which never touches the refcount
        let transient = unsafe { mem::ManuallyDrop::new(Arc::from_raw(self.0.as_ptr())) };

        // Expose the transient Arc to the callback, which may clone it if it wants
        f(&transient)
    }
}

#[cfg(test)]
mod tests;

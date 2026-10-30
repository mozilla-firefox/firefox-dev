/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

use std::alloc::{Layout, alloc, dealloc};
use std::cell::Cell;
use std::marker::PhantomData;
use std::ptr::{self, NonNull};
use std::sync::Mutex;
use std::sync::atomic::Ordering::*;
use std::sync::atomic::{AtomicPtr, AtomicUsize};

use crate::{
    Arc, ArcSlot, ArcSlotHeader, REFCOUNT_ARENA_FREE, REFCOUNT_ARENA_UNIQUE,
    REFCOUNT_BIT_ARENA_ACTIVE, UniqueArc, UniqueMaybeUninitArc, get_refcount, is_active_arena_slot,
};

/// Type-erased chunk containing metadata and slots.
/// The actual slots are allocated after this header in memory.
///
/// Note: This is type-erased - it doesn't store the slot layout or T.
/// The layout is passed as a parameter to methods that need it, and is stored
/// in ArcArenaStorage instead of being duplicated in every chunk.
#[repr(C)]
struct ArcArenaChunkHeader {
    next_chunk: *const ArcArenaChunkHeader,
    capacity: usize,
    /// How many slots have been "claimed" for allocation.
    allocated_count: AtomicUsize,
    /// How many of the claimed slots have a fully-initialized slot header.
    initialized_count: AtomicUsize,
    // Slots are allocated after this struct in memory
}

impl ArcArenaChunkHeader {
    /// Creates a new chunk with the given capacity and slot layout.
    fn new(
        capacity: usize,
        layout: Layout,
        next_chunk: *const ArcArenaChunkHeader,
    ) -> NonNull<Self> {
        assert!(layout.size() != 0);
        let ptr = unsafe { alloc(layout) } as *mut ArcArenaChunkHeader;
        if ptr.is_null() {
            std::alloc::handle_alloc_error(layout);
        }

        unsafe {
            ptr::write(
                ptr,
                ArcArenaChunkHeader {
                    next_chunk,
                    capacity,
                    allocated_count: AtomicUsize::new(0),
                    initialized_count: AtomicUsize::new(0),
                },
            );

            NonNull::new_unchecked(ptr)
        }
    }

    /// Returns the layout for a chunk with the given capacity and slot layout.
    fn layout_for_capacity(capacity: usize, slot_layout: Layout) -> Layout {
        let chunk_layout = Layout::new::<ArcArenaChunkHeader>();

        // Manually compute the layout for the array of slots
        let slots_size = slot_layout.size() * capacity;
        let slots_align = slot_layout.align();

        let (layout, _) = chunk_layout
            .extend(Layout::from_size_align(slots_size, slots_align).unwrap())
            .unwrap();
        layout.pad_to_align()
    }

    /// Returns a pointer to the first slot header in this chunk.
    ///
    /// # Safety
    ///
    /// `slots_offset` must be the correct offset from the chunk header to the first slot.
    ///
    /// Takes a raw pointer rather than `&self` because the slots lie outside
    /// the header struct, so a reference to it lacks provenance for them.
    #[inline]
    unsafe fn slots_ptr(this: *const Self, slots_offset: usize) -> *const ArcSlotHeader {
        (this as *const u8).add(slots_offset) as *const ArcSlotHeader
    }

    /// Gets pointer to slot header at the given index.
    ///
    /// # Safety
    ///
    /// - `idx` must be < capacity and the slot must be initialized.
    /// - `slots_offset` must be the correct offset from the chunk header to the first slot.
    /// - `slot_size` must be the size of ArcSlot<T>.
    #[inline]
    unsafe fn slot_at_index(
        this: *const Self,
        idx: usize,
        slots_offset: usize,
        slot_size: usize,
    ) -> NonNull<ArcSlotHeader> {
        let slots = Self::slots_ptr(this, slots_offset);
        let header_offset = idx * slot_size;
        NonNull::new_unchecked((slots as *mut u8).add(header_offset) as *mut ArcSlotHeader)
    }

    unsafe fn init_slot_at_index(
        this: *const Self,
        idx: usize,
        slots_offset: usize,
        slot_size: usize,
        init_header: ArcSlotHeader,
    ) -> NonNull<ArcSlotHeader> {
        let slots = Self::slots_ptr(this, slots_offset);
        let header_offset = idx * slot_size;
        let ptr = (slots as *const u8).add(header_offset) as *mut ArcSlotHeader;
        ptr::write(ptr, init_header);
        NonNull::new_unchecked(ptr)
    }

    /// Attempts to allocate the next uninitialized slot from this chunk.
    /// Returns None if chunk is exhausted.
    /// This handles all slots including slot 0 (no special case needed).
    ///
    /// # Safety
    ///
    /// `this` must point to a live chunk, with provenance for the whole chunk.
    unsafe fn try_alloc_slot(
        this: *const Self,
        storage: &ArcArenaStorage,
    ) -> Option<NonNull<ArcSlotHeader>> {
        let chunk = &*this;
        let idx = chunk.allocated_count.fetch_add(1, Relaxed);
        if idx >= chunk.capacity {
            return None; // Chunk exhausted
        }

        // We won the race, initialize this slot
        let header = unsafe {
            Self::init_slot_at_index(
                this,
                idx,
                storage.slots_offset,
                storage.slot_layout.size(),
                ArcSlotHeader {
                    refcount: AtomicUsize::new(REFCOUNT_ARENA_FREE),
                    link_ptr: AtomicPtr::new(storage.this as *mut ()),
                },
            )
        };

        // Do a CAS loop on self.initialized_count, **not** on allocated_count
        // We want to ensure that self.initialized_count makes
        while chunk
            .initialized_count
            .compare_exchange_weak(idx, idx + 1, Release, Relaxed)
            .is_err()
        {
            // Loop
        }

        Some(header)
    }
}

/// Type-erased storage header for an ArcArena.
/// Contains all the non-generic state, allowing most methods to be non-generic.
///
/// The storage refcount tracks:
/// - 1 for the ArcArena itself
/// - +1 for each slot owned by user code (Arc, UniqueArc, or UniqueMaybeUninitArc)
///
/// Slots in the free list or never-initialized slots don't hold a storage reference.
pub struct ArcArenaStorage {
    refcount: AtomicUsize,
    head_chunk: AtomicPtr<ArcArenaChunkHeader>,
    free_list_head: AtomicPtr<ArcSlotHeader>,
    /// Serializes pops from the free list. Pushes stay lock-free.
    ///
    /// A Treiber stack with several concurrent poppers suffers from ABA:
    /// a popper can read head X and next Y, and while it is preempted, other
    /// threads pop X and Y and push X back. Its CAS then succeeds and installs
    /// Y as the head even though Y is in use. With a single popper at a time,
    /// X can't leave and re-enter the list between the load and the CAS.
    free_list_pop_lock: Mutex<()>,
    /// Layout of ArcSlot<T> for the originally allocated type.
    /// Used for chunk operations and deallocation.
    slot_layout: Layout,
    /// Offset from ArcArenaChunkHeader to the first slot.
    /// Precomputed to avoid recalculating on every chunk access.
    slots_offset: usize,
    /// The pointer returned by `Box::into_raw` for this storage. Slots store
    /// this pointer rather than one derived from `&self`, because releasing
    /// the last storage reference through it drops and frees the storage,
    /// which a pointer derived from a shared reference may not do.
    this: *mut ArcArenaStorage,
}

impl ArcArenaStorage {
    /// Creates new arena storage.
    fn new<T>() -> NonNull<Self> {
        let slot_layout = Layout::new::<ArcSlot<T>>();
        let chunk_layout = Layout::new::<ArcArenaChunkHeader>();
        let slots_offset = chunk_layout.extend(slot_layout).unwrap().1;

        let storage = Box::new(ArcArenaStorage {
            refcount: AtomicUsize::new(1),
            head_chunk: AtomicPtr::new(ptr::null_mut()),
            free_list_head: AtomicPtr::new(ptr::null_mut()),
            free_list_pop_lock: Mutex::new(()),
            slot_layout,
            slots_offset,
            this: ptr::null_mut(),
        });
        let this = Box::into_raw(storage);
        unsafe {
            ptr::addr_of_mut!((*this).this).write(this);
            NonNull::new_unchecked(this)
        }
    }

    /// Allocates a new slot, returning a pointer to its value field.
    ///
    /// The returned slot is in state BUILDING and has its storage field pointing
    /// to this ArcArenaStorage.
    fn alloc_slot<T>(&self) -> (&ArcSlotHeader, NonNull<T>) {
        let header_ptr = self.alloc_slot_header();
        let value_ptr = unsafe { ArcSlotHeader::value_from_header_ptr::<T>(header_ptr) };
        // Only used to read and write the header fields. Pointers to the value
        // must come from header_ptr, which has provenance for the whole slot.
        let header = unsafe { header_ptr.as_ref() };
        (header, value_ptr)
    }

    /// Allocates a slot header using the three-tier strategy.
    ///
    ///
    /// The returned header is in state BUILDING and has its storage field pointing
    /// to this ArcArenaStorage.
    fn alloc_slot_header(&self) -> NonNull<ArcSlotHeader> {
        loop {
            // 1. Get a non-null chunk.
            let head_chunk = self.head_chunk.load(Acquire);
            if head_chunk.is_null() {
                self.try_allocate_fresh_chunk();
                continue;
            }

            // 2. Try to allocate into the head chunk.
            if let Some(header) = unsafe { ArcArenaChunkHeader::try_alloc_slot(head_chunk, self) } {
                return header;
            }

            // 3. Try to acquire from the free list.
            if let Some(header) = self.claim_free_slot() {
                return header;
            }

            // 4. Try to allocate another chunk, and retry.
            self.try_allocate_fresh_chunk();
        }
    }

    /// Like `alloc_slot_header`, but reuses free slots through `local`
    /// before growing the arena.
    fn alloc_slot_header_local(&self, local: &LocalFreeList) -> NonNull<ArcSlotHeader> {
        if let Some(header) = self.claim_local_free_slot(local) {
            return header;
        }
        loop {
            let head_chunk = self.head_chunk.load(Acquire);
            if !head_chunk.is_null() {
                if let Some(header) =
                    unsafe { ArcArenaChunkHeader::try_alloc_slot(head_chunk, self) }
                {
                    return header;
                }
            }
            self.try_allocate_fresh_chunk();
        }
    }

    /// Pops a slot from `local`, refilling it with up to
    /// `LOCAL_FREE_LIST_BATCH` slots from the shared free list if it is
    /// empty.
    fn claim_local_free_slot(&self, local: &LocalFreeList) -> Option<NonNull<ArcSlotHeader>> {
        debug_assert!(local.storage.get().is_null() || local.storage.get() == self.this);
        let mut head = local.head.get();
        if head.is_null() {
            head = self.claim_free_batch()?;
            local.storage.set(self.this);
        }
        let header = unsafe { &*head };
        local
            .head
            .set(header.link_ptr.load(Relaxed) as *mut ArcSlotHeader);
        debug_assert_eq!(header.refcount.load(Relaxed), REFCOUNT_ARENA_FREE);
        header.link_ptr.store(self.this as *mut (), Release);
        Some(unsafe { NonNull::new_unchecked(head) })
    }

    /// Removes up to `LOCAL_FREE_LIST_BATCH` slots from the shared free list
    /// and returns them as a null-terminated list.
    ///
    /// Taking a bounded batch rather than the whole list keeps one thread
    /// from hoarding every free slot while other threads grow the arena.
    /// Like `claim_free_slot`, this holds `free_list_pop_lock`, so the
    /// nodes below the head can't be popped while the batch is walked, and
    /// concurrent pushes only make the final CAS fail.
    fn claim_free_batch(&self) -> Option<*mut ArcSlotHeader> {
        if self.free_list_head.load(Relaxed).is_null() {
            return None;
        }
        let _guard = self
            .free_list_pop_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        loop {
            let head = self.free_list_head.load(Acquire);
            if head.is_null() {
                return None;
            }
            let mut last = head;
            for _ in 1..LOCAL_FREE_LIST_BATCH {
                let next = unsafe { &*last }.link_ptr.load(Acquire) as *mut ArcSlotHeader;
                if next.is_null() {
                    break;
                }
                last = next;
            }
            let rest = unsafe { &*last }.link_ptr.load(Acquire) as *mut ArcSlotHeader;
            if self
                .free_list_head
                .compare_exchange(head, rest, Acquire, Relaxed)
                .is_ok()
            {
                unsafe { &*last }.link_ptr.store(ptr::null_mut(), Relaxed);
                return Some(head);
            }
        }
    }

    /// Allocates a fresh chunk and tries to install it as the new head.
    /// Returns without allocating a slot - caller should retry the allocation loop.
    fn try_allocate_fresh_chunk(&self) {
        // 1. Get the old head
        let old_head = self.head_chunk.load(Acquire);

        // Determine capacity for new chunk
        let capacity = if old_head.is_null() {
            4
        } else {
            unsafe { &*old_head }.capacity * 2
        };

        // 2. Allocate the new chunk, with old_head as its next chunk.
        let layout = ArcArenaChunkHeader::layout_for_capacity(capacity, self.slot_layout);
        let chunk = ArcArenaChunkHeader::new(capacity, layout, old_head);

        // 3. Do a CAS and only install if it matches old_head
        if self
            .head_chunk
            .compare_exchange(old_head, chunk.as_ptr(), Release, Acquire)
            .is_err()
        {
            // CAS failed - another thread installed a chunk. Deallocate ours and return.
            // The caller's loop will retry with the new chunk.
            unsafe { dealloc(chunk.as_ptr() as *mut u8, layout) };
        }
        // If CAS succeeded, chunk is installed. Caller will retry and allocate from it.
    }

    /// Acquires a storage reference when giving a slot to user code.
    ///
    /// Called when returning Arc, UniqueArc, or UniqueMaybeUninitArc to the caller.
    /// The slot remains owned by user code until it's dropped or freed.
    fn acquire_storage_ref(&self) {
        self.refcount.fetch_add(1, Relaxed);
    }

    /// Frees a slot with type-erased storage header pointer (works with ?Sized types).
    ///
    /// # Safety
    ///
    /// - `slot_header` must point to a slot managed by this ArcArenaStorage
    /// - The value must already be dropped
    /// - Slot must have REFCOUNT_FREE
    /// - `slot_header_ptr` must have provenance for the whole slot, because a
    ///   later allocation reuses it for the value
    pub unsafe fn free_slot(&self, slot_header_ptr: NonNull<ArcSlotHeader>) {
        let slot_header = slot_header_ptr.as_ref();
        debug_assert_eq!(slot_header.refcount.load(Relaxed), REFCOUNT_ARENA_FREE);

        let slot_header_ptr = slot_header_ptr.as_ptr();
        loop {
            let current_head = self.free_list_head.load(Acquire);
            slot_header.link_ptr.store(current_head as *mut (), Release);

            if self
                .free_list_head
                .compare_exchange(current_head, slot_header_ptr, Release, Acquire)
                .is_ok()
            {
                // Successfully added to free list
                break;
            }
            // Retry free list CAS (state is already FREE)
        }
    }

    pub fn claim_free_slot(&self) -> Option<NonNull<ArcSlotHeader>> {
        if self.free_list_head.load(Relaxed).is_null() {
            return None;
        }
        let _guard = self
            .free_list_pop_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let header_ptr = loop {
            let head = self.free_list_head.load(Acquire);
            if head.is_null() {
                return None;
            }

            // Try to pop from the free list
            let next = unsafe { &*head }.link_ptr.load(Relaxed) as *const ArcSlotHeader;

            if self
                .free_list_head
                .compare_exchange(head, next as *mut ArcSlotHeader, Release, Acquire)
                .is_ok()
            {
                break unsafe { NonNull::new_unchecked(head) };
            }
            // CAS failed, try again
        };

        let header = unsafe { header_ptr.as_ref() };
        debug_assert_eq!(header.refcount.load(Relaxed), REFCOUNT_ARENA_FREE);

        header.link_ptr.store(self.this as *mut (), Release);
        Some(header_ptr)
    }

    /// Releases a storage reference and deallocates if this was the last reference.
    ///
    /// Called when:
    /// - The ArcArena is dropped (releases the arena's storage reference)
    /// - A slot is freed (releases the slot's storage reference)
    ///
    /// # Safety
    ///
    /// The storage pointer must be valid and point to a live ArcArenaStorage.
    pub unsafe fn release_storage_ref(storage: *const ArcArenaStorage) {
        if (*storage).refcount.fetch_sub(1, Release) == 1 {
            // This was the last reference
            ptr::drop_in_place(storage as *mut ArcArenaStorage);
            let layout = Layout::new::<ArcArenaStorage>();
            dealloc(storage as *mut u8, layout);
        }
    }
}

impl Drop for ArcArenaStorage {
    fn drop(&mut self) {
        unsafe {
            // Walk through all chunks and deallocate them
            let mut current_chunk = self.head_chunk.load(Acquire);
            while !current_chunk.is_null() {
                let chunk = &*current_chunk;
                let next = chunk.next_chunk as *mut ArcArenaChunkHeader;
                let layout =
                    ArcArenaChunkHeader::layout_for_capacity(chunk.capacity, self.slot_layout);
                dealloc(current_chunk as *mut u8, layout);
                current_chunk = next;
            }
        }
    }
}

/// The number of free slots that a `LocalFreeList` takes from the shared
/// free list at a time.
const LOCAL_FREE_LIST_BATCH: usize = 128;

/// One thread's private list of free slots of an `ArcArena`.
///
/// `ArcArena::alloc_uninit_local` takes the arena's free slots in batches
/// and keeps them here, so that threads don't contend on the shared
/// free list for every allocation. Dropping the list returns its slots to
/// the arena.
///
/// A list must only be used with one arena, and must not outlive it.
pub struct LocalFreeList {
    head: Cell<*mut ArcSlotHeader>,
    storage: Cell<*mut ArcArenaStorage>,
}

impl LocalFreeList {
    pub const fn new() -> Self {
        LocalFreeList {
            head: Cell::new(ptr::null_mut()),
            storage: Cell::new(ptr::null_mut()),
        }
    }
}

impl Default for LocalFreeList {
    fn default() -> Self {
        Self::new()
    }
}

impl Drop for LocalFreeList {
    fn drop(&mut self) {
        let storage = self.storage.get();
        let mut head = self.head.get();
        while !head.is_null() {
            unsafe {
                let next = (*head).link_ptr.load(Relaxed) as *mut ArcSlotHeader;
                (*storage).free_slot(NonNull::new_unchecked(head));
                head = next;
            }
        }
    }
}

/// An arena allocator for reference-counted values.
pub struct ArcArena<T> {
    storage: NonNull<ArcArenaStorage>,
    _phantom: PhantomData<T>,
}

unsafe impl<T: Send + Sync> Send for ArcArena<T> {}
unsafe impl<T: Send + Sync> Sync for ArcArena<T> {}

impl<T> ArcArena<T> {
    /// Creates a new arena.
    pub fn new() -> Self {
        ArcArena {
            storage: ArcArenaStorage::new::<T>(),
            _phantom: PhantomData,
        }
    }

    /// Allocates a new value in the arena and returns an Arc to it.
    pub fn alloc(&self, value: T) -> Arc<T> {
        let storage = self.storage();
        storage.acquire_storage_ref();
        let (header, ptr) = storage.alloc_slot::<T>();
        unsafe { ptr::write(ptr.as_ptr(), value) };

        // Transition from FREE to ACTIVE with refcount=1
        debug_assert_eq!(header.refcount.load(Relaxed), REFCOUNT_ARENA_FREE);
        header
            .refcount
            .store(REFCOUNT_BIT_ARENA_ACTIVE | 1, Release);
        Arc(ptr)
    }

    /// Allocates a new value in the arena and returns a UniqueArc to it.
    pub fn alloc_unique(&self, value: T) -> UniqueArc<T> {
        let storage = self.storage();
        storage.acquire_storage_ref();
        let (header, ptr) = storage.alloc_slot::<T>();
        unsafe { ptr::write(ptr.as_ptr(), value) };

        // Transition from FREE to REFCOUNT_ARENA_UNIQUE.
        // This allows UniqueArc::into_shared to transition it into ARENA_ACTIVE|1 later.
        debug_assert_eq!(header.refcount.load(Relaxed), REFCOUNT_ARENA_FREE);
        header.refcount.store(REFCOUNT_ARENA_UNIQUE, Release);
        UniqueArc(ptr)
    }

    /// Allocates an uninitialized value in the arena.
    pub fn alloc_uninit(&self) -> UniqueMaybeUninitArc<T> {
        let storage = self.storage();
        storage.acquire_storage_ref();
        let (header, ptr) = storage.alloc_slot::<T>();

        // Don't initialize *ptr, we're making a MaybeUninit.

        // Transition from FREE to REFCOUNT_ARENA_UNIQUE.
        // This allows UniqueArc::into_shared to transition it into ARENA_ACTIVE|1 later.
        debug_assert_eq!(header.refcount.load(Relaxed), REFCOUNT_ARENA_FREE);
        header.refcount.store(REFCOUNT_ARENA_UNIQUE, Release);
        UniqueMaybeUninitArc(ptr.cast())
    }

    /// Like `alloc_uninit`, but takes free slots from `local`, which the
    /// calling thread owns.
    ///
    /// # Safety
    ///
    /// `local` must only ever be used with this arena, and the arena must
    /// outlive it.
    pub unsafe fn alloc_uninit_local(&self, local: &LocalFreeList) -> UniqueMaybeUninitArc<T> {
        let storage = self.storage();
        storage.acquire_storage_ref();
        let header_ptr = storage.alloc_slot_header_local(local);
        let header = unsafe { header_ptr.as_ref() };
        let ptr = unsafe { ArcSlotHeader::value_from_header_ptr::<T>(header_ptr) };
        debug_assert_eq!(header.refcount.load(Relaxed), REFCOUNT_ARENA_FREE);
        header.refcount.store(REFCOUNT_ARENA_UNIQUE, Release);
        UniqueMaybeUninitArc(ptr.cast())
    }

    /// Returns an iterator over all live Arcs in the arena.
    ///
    /// The iterator only yields slots in STATE_ACTIVE. It atomically increments
    /// the refcount for each Arc it yields.
    ///
    /// Note: Static references (created via Arc::new_leaked/new_static) are always
    /// detached, never arena-allocated, so the iterator will never encounter them.
    pub fn iter(&self) -> ArcArenaIter<'_, T> {
        let storage = self.storage();
        ArcArenaIter::<T> {
            current_chunk: storage.head_chunk.load(Acquire),
            current_index: 0,
            slots_offset: storage.slots_offset,
            slot_size: storage.slot_layout.size(),
            _phantom: PhantomData,
        }
    }

    /// Calls `f` with a pointer to every value that has a nonzero refcount,
    /// without touching the refcounts. This avoids the atomic increment and
    /// decrement per value that `iter` does.
    ///
    /// # Safety
    ///
    /// No other thread may allocate a value in this arena or drop a value's
    /// last reference while this runs. `f` must not do either.
    pub unsafe fn for_each_live_unsynchronized(&self, mut f: impl FnMut(NonNull<T>)) {
        let storage = self.storage();
        let slots_offset = storage.slots_offset;
        let slot_size = storage.slot_layout.size();
        let mut chunk_ptr: *const ArcArenaChunkHeader = storage.head_chunk.load(Acquire);
        while !chunk_ptr.is_null() {
            let chunk = &*chunk_ptr;
            let initialized_count = chunk.initialized_count.load(Acquire);
            for index in 0..initialized_count {
                let header =
                    ArcArenaChunkHeader::slot_at_index(chunk_ptr, index, slots_offset, slot_size);
                let combined = header.as_ref().refcount.load(Relaxed);
                if is_active_arena_slot(combined) && get_refcount(combined) != 0 {
                    f(ArcSlotHeader::value_from_header_ptr::<T>(header));
                }
            }
            chunk_ptr = chunk.next_chunk;
        }
    }

    /// Returns the number of slots owned by user code.
    ///
    /// This includes:
    /// - Slots in STATE_ACTIVE (shared Arc with refcount >= 1)
    /// - Slots in STATE_BUILDING (UniqueArc/UniqueMaybeUninitArc not yet shared)
    ///
    /// If the arena has been dropped, returns the number of outstanding slots.
    /// If the arena is still alive, returns storage_refcount - 1 (subtracting the arena's ref).
    ///
    /// Note: This may be off by one depending on whether the ArcArena is still alive,
    /// but provides a useful approximation of active slots.
    pub fn num_live(&self) -> usize {
        let refcount = self.storage().refcount.load(Relaxed);
        // Subtract 1 for the arena itself (if still alive)
        // If arena is dropped, this still gives us the number of outstanding slots
        refcount.saturating_sub(1)
    }

    fn storage(&self) -> &ArcArenaStorage {
        unsafe { self.storage.as_ref() }
    }

    /// Returns the size of all chunks in bytes, including free and unused
    /// slots.
    pub fn allocated_bytes(&self) -> usize {
        let storage = self.storage();
        let mut bytes = 0;
        let mut chunk = storage.head_chunk.load(Acquire) as *const ArcArenaChunkHeader;
        while !chunk.is_null() {
            let header = unsafe { &*chunk };
            bytes += ArcArenaChunkHeader::layout_for_capacity(header.capacity, storage.slot_layout)
                .size();
            chunk = header.next_chunk;
        }
        bytes
    }

    /// Returns the total capacity, i.e. the total number of slots which fit into the allocated space.
    pub fn capacity(&self) -> usize {
        let head_chunk = self.storage().head_chunk.load(Relaxed);
        if head_chunk.is_null() {
            0
        } else {
            let head_chunk_capacity = unsafe { &*head_chunk }.capacity;
            head_chunk_capacity * 2 - 4
        }
    }
}

impl<T> Default for ArcArena<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> Drop for ArcArena<T> {
    fn drop(&mut self) {
        unsafe {
            ArcArenaStorage::release_storage_ref(self.storage.as_ptr());
        }
    }
}

/// Iterator over all live Arcs in an arena.
pub struct ArcArenaIter<'a, T> {
    current_chunk: *const ArcArenaChunkHeader,
    current_index: usize,
    slots_offset: usize, // Offset from chunk header to first slot
    slot_size: usize,    // Size of ArcSlot<T> for indexing
    _phantom: PhantomData<&'a T>,
}

impl<'a, T> Iterator for ArcArenaIter<'a, T> {
    type Item = Arc<T>;

    fn next(&mut self) -> Option<Self::Item> {
        loop {
            if self.current_chunk.is_null() {
                return None;
            }

            let chunk = unsafe { &*self.current_chunk };

            // Only iterate over initialized slots
            let initialized_count = chunk.initialized_count.load(Acquire);
            if self.current_index >= initialized_count {
                // Move to next chunk
                self.current_chunk = chunk.next_chunk;
                self.current_index = 0;
                continue;
            }

            let header = unsafe {
                ArcArenaChunkHeader::slot_at_index(
                    self.current_chunk,
                    self.current_index,
                    self.slots_offset,
                    self.slot_size,
                )
            };
            self.current_index += 1;

            if let Some(arc) = unsafe { Self::try_clone_slot(header) } {
                return Some(arc);
            }
        }
    }
}

impl<'a, T> ArcArenaIter<'a, T> {
    /// Attempts to clone a live Arc from the given slot header.
    /// Returns None if the slot is not ARENA_ACTIVE with a nonzero refcount.
    ///
    /// # Safety
    ///
    /// `header` must point to the header of a valid, initialized ArcSlot<T>.
    unsafe fn try_clone_slot(header_ptr: NonNull<ArcSlotHeader>) -> Option<Arc<T>> {
        let header = header_ptr.as_ref();
        let mut combined = header.refcount.load(Acquire);

        loop {
            // Skip non-ARENA_ACTIVE slots, and slots whose last Arc is being
            // dropped. Never increment from zero: the thread that took the
            // count to zero owns the slot and is about to free it.
            if !is_active_arena_slot(combined) || get_refcount(combined) == 0 {
                return None;
            }

            // Try to increment refcount while preserving state
            let new_combined = REFCOUNT_BIT_ARENA_ACTIVE | (get_refcount(combined) + 1);
            match header
                .refcount
                .compare_exchange_weak(combined, new_combined, Acquire, Acquire)
            {
                Ok(_) => {
                    // Successfully incremented, yield Arc
                    // Compute value pointer from header (value is right after header)
                    let value_ptr = ArcSlotHeader::value_from_header_ptr::<T>(header_ptr);
                    return Some(Arc(value_ptr));
                },
                Err(new_val) => {
                    combined = new_val;
                    // CAS failed, retry
                },
            }
        }
    }
}

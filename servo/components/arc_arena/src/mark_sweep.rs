/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

//! A typed heap with a non-moving mark-sweep collector.
//!
//! `Heap<T>` stores values of type `T` in chunks of `CHUNK_BYTES` bytes. Each
//! chunk is aligned to its size, so the chunk of an element is found by
//! masking the element's address. A chunk starts with a header, an
//! allocation bitmap and a mark bitmap, followed by the elements. Elements
//! have no header and no refcount, and they never move.
//!
//! Threads allocate through a `LocalAllocator<T>`. It owns one chunk at a
//! time and hands out the slots whose allocation bit is clear.
//!
//! A collection works in three steps. Every `LocalAllocator` of the heap
//! calls `retire`. The caller passes every reachable element to `Heap::mark`.
//! Then `Heap::sweep` drops the allocated elements that are not marked, and
//! their slots become free for later allocations.

use std::alloc::{Layout, alloc, dealloc, handle_alloc_error};
use std::cell::Cell;
use std::marker::PhantomData;
use std::mem;
use std::ptr::{self, NonNull};
use std::sync::{Mutex, MutexGuard};

/// The size and alignment of every chunk.
pub const CHUNK_BYTES: usize = 16 * 1024;

/// Empty chunks that new chunks can reuse, so that they don't go back to the
/// system allocator. Reused memory is already mapped, which avoids page
/// faults, and it is not poisoned on free.
struct ChunkPool {
    free: Vec<NonNull<u8>>,
    limit: usize,
}

// SAFETY: The pool only holds unused allocations.
unsafe impl Send for ChunkPool {}

static CHUNK_POOL: Mutex<ChunkPool> = Mutex::new(ChunkPool {
    free: Vec::new(),
    limit: 0,
});

fn chunk_layout() -> Layout {
    Layout::from_size_align(CHUNK_BYTES, CHUNK_BYTES).unwrap()
}

fn pool_lock() -> MutexGuard<'static, ChunkPool> {
    CHUNK_POOL.lock().unwrap_or_else(|e| e.into_inner())
}

/// Sets how many bytes of empty chunks the process-wide chunk pool may keep
/// for reuse, and frees any excess. The limit starts at zero.
pub fn set_chunk_pool_limit(limit: usize) {
    let excess = {
        let mut pool = pool_lock();
        pool.limit = limit;
        let keep = (limit / CHUNK_BYTES).min(pool.free.len());
        pool.free.split_off(keep)
    };
    for p in excess {
        unsafe { dealloc(p.as_ptr(), chunk_layout()) };
    }
}

/// Returns the number of bytes in the chunk pool.
pub fn chunk_pool_bytes() -> usize {
    pool_lock().free.len() * CHUNK_BYTES
}

fn alloc_chunk_memory() -> NonNull<u8> {
    if let Some(p) = pool_lock().free.pop() {
        return p;
    }
    let layout = chunk_layout();
    let Some(p) = NonNull::new(unsafe { alloc(layout) }) else {
        handle_alloc_error(layout);
    };
    p
}

unsafe fn free_chunk_memory(p: NonNull<u8>) {
    {
        let mut pool = pool_lock();
        if (pool.free.len() + 1) * CHUNK_BYTES <= pool.limit {
            pool.free.push(p);
            return;
        }
    }
    dealloc(p.as_ptr(), chunk_layout());
}

#[repr(C)]
struct ChunkHeader {
    /// Whether a `LocalAllocator` allocates from this chunk.
    owned: bool,
}

/// The layout of a chunk of `T`s.
struct Geometry<T>(PhantomData<T>);

impl<T> Geometry<T> {
    const SIZE: usize = mem::size_of::<T>();
    const BITMAP_WORDS: usize =
        ((CHUNK_BYTES - mem::size_of::<ChunkHeader>()) / Self::SIZE).div_ceil(64);
    const ALLOC_BITS_OFFSET: usize = mem::size_of::<ChunkHeader>().next_multiple_of(8);
    const MARK_BITS_OFFSET: usize = Self::ALLOC_BITS_OFFSET + Self::BITMAP_WORDS * 8;
    const ELEMENTS_OFFSET: usize =
        (Self::MARK_BITS_OFFSET + Self::BITMAP_WORDS * 8).next_multiple_of(mem::align_of::<T>());
    const CAPACITY: usize = (CHUNK_BYTES - Self::ELEMENTS_OFFSET) / Self::SIZE;

    const CHECK: () = assert!(
        Self::SIZE > 0 && mem::align_of::<T>() <= 64 && Self::CAPACITY > 0,
        "unsupported element type"
    );

    /// The bits of bitmap word `word` that correspond to element slots.
    #[inline]
    fn valid_bits(word: usize) -> u64 {
        let n = Self::CAPACITY.saturating_sub(word * 64);
        if n >= 64 { !0 } else { (1u64 << n) - 1 }
    }
}

struct Chunk<T>(NonNull<u8>, PhantomData<T>);

impl<T> Clone for Chunk<T> {
    fn clone(&self) -> Self {
        *self
    }
}

impl<T> Copy for Chunk<T> {}

impl<T> PartialEq for Chunk<T> {
    fn eq(&self, other: &Self) -> bool {
        self.0 == other.0
    }
}

impl<T> Chunk<T> {
    fn new() -> Self {
        let () = Geometry::<T>::CHECK;
        let p = alloc_chunk_memory();
        unsafe {
            p.cast::<ChunkHeader>()
                .as_ptr()
                .write(ChunkHeader { owned: false });
            ptr::write_bytes(
                p.as_ptr().add(Geometry::<T>::ALLOC_BITS_OFFSET),
                0,
                2 * Geometry::<T>::BITMAP_WORDS * 8,
            );
        }
        Chunk(p, PhantomData)
    }

    /// Returns the chunk that contains the element `p` points to.
    #[inline]
    fn containing(p: *const T) -> Self {
        let chunk = p.cast::<u8>().map_addr(|a| a & !(CHUNK_BYTES - 1));
        Chunk(
            unsafe { NonNull::new_unchecked(chunk.cast_mut()) },
            PhantomData,
        )
    }

    #[inline]
    fn header(self) -> *mut ChunkHeader {
        self.0.as_ptr().cast()
    }

    #[inline]
    unsafe fn alloc_word(self, word: usize) -> *mut u64 {
        self.0
            .as_ptr()
            .add(Geometry::<T>::ALLOC_BITS_OFFSET)
            .cast::<u64>()
            .add(word)
    }

    #[inline]
    unsafe fn mark_word(self, word: usize) -> *mut u64 {
        self.0
            .as_ptr()
            .add(Geometry::<T>::MARK_BITS_OFFSET)
            .cast::<u64>()
            .add(word)
    }

    #[inline]
    unsafe fn element(self, index: usize) -> *mut T {
        self.0
            .as_ptr()
            .add(Geometry::<T>::ELEMENTS_OFFSET)
            .cast::<T>()
            .add(index)
    }

    /// Returns the slot index of the element `p` points to in this chunk.
    #[inline]
    fn index_of(self, p: *const T) -> usize {
        let offset = p as usize - self.0.as_ptr() as usize - Geometry::<T>::ELEMENTS_OFFSET;
        debug_assert_eq!(offset % Geometry::<T>::SIZE, 0);
        offset / Geometry::<T>::SIZE
    }

    unsafe fn allocated_count(self) -> usize {
        (0..Geometry::<T>::BITMAP_WORDS)
            .map(|w| (*self.alloc_word(w)).count_ones() as usize)
            .sum()
    }
}

struct HeapState<T> {
    /// Every chunk except the permanent ones.
    chunks: Vec<Chunk<T>>,
    /// Chunks with free slots that no `LocalAllocator` owns.
    available: Vec<Chunk<T>>,
    /// The chunk that `alloc_permanent` fills, and its next free slot.
    permanent: Option<(Chunk<T>, usize)>,
    permanent_chunks: usize,
    permanent_count: usize,
}

// SAFETY: The chunks are owned by the heap.
unsafe impl<T: Send> Send for HeapState<T> {}

/// What `Heap::sweep` did.
#[derive(Clone, Copy, Debug, Default)]
pub struct SweepStats {
    /// The number of elements that survived.
    pub live: usize,
    /// The number of elements that were dropped.
    pub dropped: usize,
    /// The number of chunks that became empty and were freed.
    pub freed_chunks: usize,
}

/// A heap of `T`s with stable addresses, freed by a mark-sweep collection.
pub struct Heap<T> {
    state: Mutex<HeapState<T>>,
}

impl<T> Default for Heap<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> Heap<T> {
    pub const fn new() -> Self {
        Heap {
            state: Mutex::new(HeapState {
                chunks: Vec::new(),
                available: Vec::new(),
                permanent: None,
                permanent_chunks: 0,
                permanent_count: 0,
            }),
        }
    }

    fn lock(&self) -> MutexGuard<'_, HeapState<T>> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Returns a chunk with free slots, owned by the caller.
    fn take_chunk(&self) -> Chunk<T> {
        let mut state = self.lock();
        let chunk = match state.available.pop() {
            Some(chunk) => chunk,
            None => {
                let chunk = Chunk::new();
                state.chunks.push(chunk);
                chunk
            },
        };
        unsafe { (*chunk.header()).owned = true };
        chunk
    }

    /// Allocates an element that is never dropped and never freed, and lets
    /// `init` construct it in place. Marking it is allowed and has no effect.
    ///
    /// # Safety
    ///
    /// `init` must fully initialize the value it is given, and must not
    /// allocate from this heap.
    pub unsafe fn alloc_permanent(&self, init: impl FnOnce(*mut T)) -> NonNull<T> {
        let mut state = self.lock();
        let (chunk, index) = match state.permanent {
            Some((chunk, index)) if index < Geometry::<T>::CAPACITY => (chunk, index),
            _ => {
                state.permanent_chunks += 1;
                (Chunk::new(), 0)
            },
        };
        *chunk.alloc_word(index / 64) |= 1 << (index % 64);
        let p = chunk.element(index);
        init(p);
        state.permanent = Some((chunk, index + 1));
        state.permanent_count += 1;
        NonNull::new_unchecked(p)
    }

    /// Marks the element `p` points to as reachable.
    ///
    /// # Safety
    ///
    /// `p` must point to an element of this heap, or to an element allocated
    /// with `alloc_permanent`. No `sweep` may run concurrently.
    #[inline]
    pub unsafe fn mark(&self, p: *const T) {
        let chunk = Chunk::containing(p);
        let index = chunk.index_of(p);
        let bit = 1u64 << (index % 64);
        debug_assert!(
            *chunk.alloc_word(index / 64) & bit != 0,
            "marking a free slot"
        );
        *chunk.mark_word(index / 64) |= bit;
    }

    /// Drops every allocated element that was not marked since the last
    /// sweep, clears the marks and frees the chunks that became empty.
    ///
    /// # Safety
    ///
    /// Every `LocalAllocator` of this heap must have called `retire` and not
    /// allocated since. Every element that is still in use must have been
    /// marked. Element destructors must not use this heap.
    pub unsafe fn sweep(&self) -> SweepStats {
        let mut stats = SweepStats::default();
        let mut freed = Vec::new();
        {
            let mut state = self.lock();
            let HeapState {
                ref mut chunks,
                ref mut available,
                ..
            } = *state;
            available.clear();
            chunks.retain(|&chunk| {
                debug_assert!(!(*chunk.header()).owned, "sweeping an owned chunk");
                let mut live = 0;
                for w in 0..Geometry::<T>::BITMAP_WORDS {
                    let alloc_word = chunk.alloc_word(w);
                    let mark_word = chunk.mark_word(w);
                    let marked = *mark_word;
                    debug_assert_eq!(marked & !*alloc_word, 0);
                    let mut dead = *alloc_word & !marked;
                    while dead != 0 {
                        let p = chunk.element(w * 64 + dead.trailing_zeros() as usize);
                        dead &= dead - 1;
                        ptr::drop_in_place(p);
                        if cfg!(debug_assertions) {
                            ptr::write_bytes(p.cast::<u8>(), 0xE5, Geometry::<T>::SIZE);
                        }
                        stats.dropped += 1;
                    }
                    *alloc_word = marked;
                    *mark_word = 0;
                    live += marked.count_ones() as usize;
                }
                stats.live += live;
                if live == 0 {
                    freed.push(chunk);
                    return false;
                }
                if live < Geometry::<T>::CAPACITY {
                    available.push(chunk);
                }
                true
            });
        }
        stats.freed_chunks = freed.len();
        for chunk in freed {
            free_chunk_memory(chunk.0);
        }
        stats
    }

    /// Returns the number of chunks, including permanent ones.
    pub fn chunk_count(&self) -> usize {
        let state = self.lock();
        state.chunks.len() + state.permanent_chunks
    }

    /// Returns the number of allocated elements, reachable or not, including
    /// permanent ones.
    ///
    /// # Safety
    ///
    /// Every `LocalAllocator` of this heap must have called `retire` and not
    /// allocated since.
    pub unsafe fn allocated_count(&self) -> usize {
        let state = self.lock();
        state.permanent_count
            + state
                .chunks
                .iter()
                .map(|c| c.allocated_count())
                .sum::<usize>()
    }

    /// Returns the number of element slots per chunk.
    pub const fn chunk_capacity() -> usize {
        Geometry::<T>::CAPACITY
    }
}

/// A single thread's allocator for a `Heap<T>`.
///
/// It owns one chunk at a time. To avoid touching the allocation bitmap on
/// every allocation, it claims all free slots of one bitmap word at once and
/// hands them out one by one. `retire` gives the unused ones back.
pub struct LocalAllocator<T: 'static> {
    heap: &'static Heap<T>,
    chunk: Cell<Option<Chunk<T>>>,
    /// The bitmap word that `free` belongs to.
    word: Cell<usize>,
    /// The next bitmap word to look at for free slots.
    next_word: Cell<usize>,
    /// Slots of `word` that this allocator claimed and hasn't handed out.
    free: Cell<u64>,
    /// The number of elements handed out since `take_allocated_count`.
    allocated: Cell<usize>,
}

// SAFETY: The owned chunk is only accessed through this allocator.
unsafe impl<T: Send> Send for LocalAllocator<T> {}

impl<T> LocalAllocator<T> {
    pub const fn new(heap: &'static Heap<T>) -> Self {
        LocalAllocator {
            heap,
            chunk: Cell::new(None),
            word: Cell::new(0),
            next_word: Cell::new(0),
            free: Cell::new(0),
            allocated: Cell::new(0),
        }
    }

    /// Moves `value` into the heap and returns a pointer to it. The pointer
    /// stays valid until a sweep that follows a mark phase that didn't mark
    /// it.
    #[inline]
    pub fn alloc_ptr(&self, value: T) -> NonNull<T> {
        unsafe { self.alloc_with(|p| ptr::write(p, value)) }
    }

    /// Reserves a slot, lets `init` construct a value in place, and returns a
    /// pointer to it. If `init` panics, the slot stays free.
    ///
    /// # Safety
    ///
    /// `init` must fully initialize the value it is given, and must not
    /// allocate from this allocator.
    #[inline]
    pub unsafe fn alloc_with(&self, init: impl FnOnce(*mut T)) -> NonNull<T> {
        let mut free = self.free.get();
        if free == 0 {
            free = self.refill();
        }
        let chunk = self.chunk.get().unwrap_unchecked();
        let p = chunk.element(self.word.get() * 64 + free.trailing_zeros() as usize);
        init(p);
        self.free.set(free & (free - 1));
        self.allocated.set(self.allocated.get() + 1);
        NonNull::new_unchecked(p)
    }

    /// Claims the free slots of the next bitmap word that has any, taking a
    /// new chunk from the heap if needed.
    #[cold]
    fn refill(&self) -> u64 {
        loop {
            if let Some(chunk) = self.chunk.get() {
                let mut w = self.next_word.get();
                while w < Geometry::<T>::BITMAP_WORDS {
                    let alloc_word = unsafe { chunk.alloc_word(w) };
                    let free = unsafe { !*alloc_word } & Geometry::<T>::valid_bits(w);
                    w += 1;
                    if free != 0 {
                        unsafe { *alloc_word |= free };
                        self.word.set(w - 1);
                        self.next_word.set(w);
                        return free;
                    }
                }
                unsafe { (*chunk.header()).owned = false };
            }
            self.chunk.set(Some(self.heap.take_chunk()));
            self.word.set(0);
            self.next_word.set(0);
        }
    }

    /// Gives the claimed but unused slots and the current chunk back to the
    /// heap. The allocator stays usable.
    pub fn retire(&self) {
        if let Some(chunk) = self.chunk.take() {
            unsafe {
                *chunk.alloc_word(self.word.get()) &= !self.free.get();
                (*chunk.header()).owned = false;
            }
            self.free.set(0);
        }
    }

    /// Returns the number of elements handed out since the last call of
    /// `take_allocated_count`.
    pub fn allocated_count(&self) -> usize {
        self.allocated.get()
    }

    /// Returns `allocated_count` and resets it to zero.
    pub fn take_allocated_count(&self) -> usize {
        self.allocated.replace(0)
    }
}

impl<T> Drop for LocalAllocator<T> {
    fn drop(&mut self) {
        self.retire();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::rc::Rc;
    use std::sync::Arc;
    use std::sync::atomic::{AtomicUsize, Ordering};

    struct DropCounter(Rc<AtomicUsize>, u32);

    impl Drop for DropCounter {
        fn drop(&mut self) {
            self.0.fetch_add(1, Ordering::Relaxed);
        }
    }

    /// The pool test holds this for writing, so that no other test takes its
    /// chunk out of the pool. The other tests hold it for reading.
    static POOL_TEST_LOCK: std::sync::RwLock<()> = std::sync::RwLock::new(());

    fn leaked_heap<T>() -> &'static Heap<T> {
        Box::leak(Box::new(Heap::new()))
    }

    #[test]
    fn alloc_and_read() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        let heap = leaked_heap();
        let local = LocalAllocator::new(heap);
        let a = local.alloc_ptr(1u64);
        let b = local.alloc_ptr(2u64);
        unsafe {
            *a.as_ptr() += 10;
            assert_eq!((*a.as_ptr(), *b.as_ptr()), (11, 2));
        }
        assert_eq!(local.allocated_count(), 2);
        local.retire();
        assert_eq!(unsafe { heap.allocated_count() }, 2);
    }

    #[test]
    fn alloc_with_panic_leaves_slot_free() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        let heap = leaked_heap();
        let local = LocalAllocator::new(heap);
        let p = unsafe { local.alloc_with(|p: *mut u64| p.write(7)) };
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
            local.alloc_with(|_: *mut u64| panic!("init failed"));
        }));
        assert!(result.is_err());
        let q = local.alloc_ptr(8u64);
        assert_eq!(unsafe { (*p.as_ptr(), *q.as_ptr()) }, (7, 8));
        local.retire();
        assert_eq!(unsafe { heap.allocated_count() }, 2);
    }

    #[test]
    fn addresses_are_stable_across_chunks() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        let heap = leaked_heap();
        let local = LocalAllocator::new(heap);
        let ptrs: Vec<_> = (0..10_000u64).map(|i| local.alloc_ptr(i)).collect();
        for (i, p) in ptrs.iter().enumerate() {
            assert_eq!(unsafe { *p.as_ptr() }, i as u64);
        }
        assert!(heap.chunk_count() >= 10_000 / Heap::<u64>::chunk_capacity());
    }

    #[test]
    fn sweep_drops_unmarked_and_keeps_marked() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        let drops = Rc::new(AtomicUsize::new(0));
        let heap = leaked_heap();
        let local = LocalAllocator::new(heap);
        let keep: Vec<_> = (0..10)
            .map(|i| local.alloc_ptr(DropCounter(drops.clone(), i)))
            .collect();
        for i in 0..100 {
            local.alloc_ptr(DropCounter(drops.clone(), 100 + i));
        }
        local.retire();
        unsafe {
            for p in &keep {
                heap.mark(p.as_ptr());
                // Marking twice is fine.
                heap.mark(p.as_ptr());
            }
            let stats = heap.sweep();
            assert_eq!((stats.live, stats.dropped), (10, 100));
            assert_eq!(drops.load(Ordering::Relaxed), 100);
            for (i, p) in keep.iter().enumerate() {
                assert_eq!(p.as_ref().1, i as u32);
            }
            // Nothing marked now, so everything goes.
            let stats = heap.sweep();
            assert_eq!((stats.live, stats.dropped, stats.freed_chunks), (0, 10, 1));
            assert_eq!(drops.load(Ordering::Relaxed), 110);
            assert_eq!(heap.chunk_count(), 0);
        }
    }

    #[test]
    fn freed_slots_are_reused() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        let heap = leaked_heap();
        let local = LocalAllocator::new(heap);
        let n = Heap::<[u64; 4]>::chunk_capacity();
        let ptrs: Vec<_> = (0..n).map(|_| local.alloc_ptr([0u64; 4])).collect();
        local.retire();
        assert_eq!(heap.chunk_count(), 1);
        unsafe {
            for p in ptrs.iter().step_by(2) {
                heap.mark(p.as_ptr());
            }
            heap.sweep();
        }
        let reused: Vec<_> = (0..n / 2).map(|_| local.alloc_ptr([1u64; 4])).collect();
        assert_eq!(heap.chunk_count(), 1);
        for p in reused {
            assert!(ptrs.contains(&p));
        }
    }

    #[test]
    fn retire_returns_claimed_slots() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        let heap = leaked_heap();
        let a = LocalAllocator::new(heap);
        a.alloc_ptr(1u32);
        a.retire();
        unsafe {
            assert_eq!(heap.allocated_count(), 1);
            let stats = heap.sweep();
            assert_eq!(stats.dropped, 1);
        }
    }

    #[test]
    fn permanent_elements_survive_sweeps() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        let drops = Rc::new(AtomicUsize::new(0));
        let heap = leaked_heap();
        let p = unsafe {
            heap.alloc_permanent(|p: *mut DropCounter| p.write(DropCounter(drops.clone(), 9)))
        };
        let local = LocalAllocator::new(heap);
        local.alloc_ptr(DropCounter(drops.clone(), 1));
        local.retire();
        unsafe {
            heap.mark(p.as_ptr());
            heap.sweep();
            heap.sweep();
            assert_eq!(p.as_ref().1, 9);
        }
        assert_eq!(drops.load(Ordering::Relaxed), 1);
        assert_eq!(heap.chunk_count(), 1);
    }

    #[test]
    fn chunk_pool_recycles_chunks() {
        let _guard = POOL_TEST_LOCK.write().unwrap_or_else(|e| e.into_inner());
        set_chunk_pool_limit(usize::MAX);
        let heap = leaked_heap();
        let local = LocalAllocator::new(heap);
        let first = local.alloc_ptr([0u64; 8]).as_ptr() as usize & !(CHUNK_BYTES - 1);
        local.retire();
        unsafe { heap.sweep() };
        let reused = (0..64).any(|_| {
            let heap = leaked_heap();
            let local = LocalAllocator::new(heap);
            let p = local.alloc_ptr([0u64; 8]).as_ptr() as usize & !(CHUNK_BYTES - 1);
            std::mem::forget(local);
            p == first
        });
        assert!(reused);
        set_chunk_pool_limit(0);
        assert_eq!(chunk_pool_bytes(), 0);
    }

    #[test]
    fn threads_allocate_concurrently() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        struct SendPtr(NonNull<Arc<u32>>);
        unsafe impl Send for SendPtr {}
        let heap: &'static Heap<Arc<u32>> = leaked_heap();
        let value = Arc::new(5);
        let ptrs: Vec<Vec<SendPtr>> = (0..4)
            .map(|_| {
                let value = value.clone();
                std::thread::spawn(move || {
                    let local = LocalAllocator::new(heap);
                    (0..2000)
                        .map(|_| SendPtr(local.alloc_ptr(value.clone())))
                        .collect()
                })
            })
            .collect::<Vec<_>>()
            .into_iter()
            .map(|t| t.join().unwrap())
            .collect();
        let mut all: Vec<usize> = ptrs
            .iter()
            .flatten()
            .map(|p| p.0.as_ptr() as usize)
            .collect();
        all.sort_unstable();
        all.dedup();
        assert_eq!(all.len(), 8000);
        assert_eq!(Arc::strong_count(&value), 8001);
        unsafe {
            for p in ptrs[0].iter().step_by(5) {
                heap.mark(p.0.as_ptr());
            }
            let stats = heap.sweep();
            assert_eq!(stats.live, 400);
        }
        assert_eq!(Arc::strong_count(&value), 401);
    }

    #[test]
    fn repeated_collections() {
        let _guard = POOL_TEST_LOCK.read().unwrap_or_else(|e| e.into_inner());
        let heap = leaked_heap();
        let local = LocalAllocator::new(heap);
        let mut live: Vec<NonNull<String>> = Vec::new();
        for round in 0..20 {
            for i in 0..50 {
                let p = local.alloc_ptr(format!("{round}-{i}"));
                if i % 5 == 0 {
                    live.push(p);
                }
            }
            live.retain(|p| unsafe { !p.as_ref().ends_with("-0") } || round % 2 == 0);
            local.retire();
            unsafe {
                for p in &live {
                    heap.mark(p.as_ptr());
                }
                assert_eq!(heap.sweep().live, live.len());
            }
        }
        for p in &live {
            assert!(unsafe { p.as_ref() }.contains('-'));
        }
    }
}

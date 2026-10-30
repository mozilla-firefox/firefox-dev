/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

//! A typed bump arena with stable addresses, and a copying collector for it.
//!
//! `TypedArena<T>` never moves or frees an element until the whole arena is
//! dropped, so pointers to its elements stay valid for the arena's lifetime.
//! Elements have no header and no refcount.
//!
//! `CopyCollector<T>` reclaims memory: the caller hands it every pointer that
//! is still reachable, and it moves the reachable elements into a fresh arena
//! and rewrites the pointers. The old arena becomes `Garbage<T>`, which drops
//! the unreachable elements when it is dropped, possibly on another thread.

use std::alloc::{Layout, alloc, dealloc, handle_alloc_error};
use std::cell::UnsafeCell;
use std::marker::PhantomData;
use std::mem::{self, ManuallyDrop};
use std::ptr::{self, NonNull};
use std::sync::Mutex;

const FIRST_CHUNK_BYTES: usize = 4096;
const MAX_CHUNK_BYTES: usize = 256 * 1024;
/// Chunks of a power-of-two size between `FIRST_CHUNK_BYTES` and
/// `MAX_CHUNK_BYTES` can be recycled through the chunk pool.
const POOL_SIZE_CLASSES: usize =
    (MAX_CHUNK_BYTES.trailing_zeros() - FIRST_CHUNK_BYTES.trailing_zeros() + 1) as usize;
/// The alignment of every chunk, so that pooled chunks fit any element type
/// with at most this alignment.
const CHUNK_ALIGN: usize = 64;

/// Freed chunks that new chunks of the same size can reuse, so that they
/// don't go back to the system allocator. Reused memory is already mapped,
/// which avoids page faults, and it is not poisoned on free.
struct ChunkPool {
    free: [Vec<NonNull<u8>>; POOL_SIZE_CLASSES],
    bytes: usize,
    limit: usize,
}

// SAFETY: The pool only holds unused allocations.
unsafe impl Send for ChunkPool {}

static CHUNK_POOL: Mutex<ChunkPool> = Mutex::new(ChunkPool {
    free: [const { Vec::new() }; POOL_SIZE_CLASSES],
    bytes: 0,
    limit: 0,
});

fn pool_size_class(bytes: usize) -> Option<usize> {
    if bytes.is_power_of_two() && (FIRST_CHUNK_BYTES..=MAX_CHUNK_BYTES).contains(&bytes) {
        Some((bytes.trailing_zeros() - FIRST_CHUNK_BYTES.trailing_zeros()) as usize)
    } else {
        None
    }
}

fn chunk_layout(bytes: usize) -> Layout {
    Layout::from_size_align(bytes, CHUNK_ALIGN).unwrap()
}

fn pool_lock() -> std::sync::MutexGuard<'static, ChunkPool> {
    CHUNK_POOL.lock().unwrap_or_else(|e| e.into_inner())
}

/// Sets how many bytes of freed chunks the process-wide chunk pool may keep
/// for reuse, and frees any excess. The limit starts at zero.
pub fn set_chunk_pool_limit(limit: usize) {
    let mut excess = Vec::new();
    {
        let mut pool = pool_lock();
        pool.limit = limit;
        let mut class = POOL_SIZE_CLASSES;
        while pool.bytes > pool.limit && class > 0 {
            class -= 1;
            while pool.bytes > pool.limit {
                let Some(p) = pool.free[class].pop() else {
                    break;
                };
                pool.bytes -= FIRST_CHUNK_BYTES << class;
                excess.push((p, FIRST_CHUNK_BYTES << class));
            }
        }
    }
    for (p, bytes) in excess {
        unsafe { dealloc(p.as_ptr(), chunk_layout(bytes)) };
    }
}

/// Returns the number of bytes in the chunk pool.
pub fn chunk_pool_bytes() -> usize {
    pool_lock().bytes
}

fn alloc_chunk(bytes: usize) -> NonNull<u8> {
    if let Some(class) = pool_size_class(bytes) {
        let mut pool = pool_lock();
        if let Some(p) = pool.free[class].pop() {
            pool.bytes -= bytes;
            return p;
        }
    }
    let layout = chunk_layout(bytes);
    let Some(p) = NonNull::new(unsafe { alloc(layout) }) else {
        handle_alloc_error(layout);
    };
    p
}

unsafe fn free_chunk(p: NonNull<u8>, bytes: usize) {
    if let Some(class) = pool_size_class(bytes) {
        let mut pool = pool_lock();
        if pool.bytes + bytes <= pool.limit {
            pool.free[class].push(p);
            pool.bytes += bytes;
            return;
        }
    }
    dealloc(p.as_ptr(), chunk_layout(bytes));
}

struct Chunk<T> {
    ptr: NonNull<T>,
    /// The allocation size.
    bytes: usize,
    capacity: usize,
    /// The first `len` elements are initialized.
    len: usize,
}

impl<T> Chunk<T> {
    fn new(bytes: usize) -> Self {
        let capacity = bytes / mem::size_of::<T>();
        debug_assert!(capacity > 0);
        Chunk {
            ptr: alloc_chunk(bytes).cast(),
            bytes,
            capacity,
            len: 0,
        }
    }

    fn contains(&self, p: *const T) -> bool {
        let start = self.ptr.as_ptr() as usize;
        let end = start + self.len * mem::size_of::<T>();
        let p = p as usize;
        p >= start && p < end && (p - start).is_multiple_of(mem::size_of::<T>())
    }

    /// Deallocates the chunk without dropping any elements.
    unsafe fn dealloc(&mut self) {
        free_chunk(self.ptr.cast(), self.bytes);
    }
}

/// A single-owner bump arena for values of type `T`.
///
/// Allocation takes `&self` and returns `&mut T`, like the `typed-arena`
/// crate. The arena is `Send` but not `Sync`: one thread allocates at a time.
pub struct TypedArena<T> {
    chunks: UnsafeCell<Vec<Chunk<T>>>,
    _marker: PhantomData<T>,
}

unsafe impl<T: Send> Send for TypedArena<T> {}

impl<T> Default for TypedArena<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> TypedArena<T> {
    pub fn new() -> Self {
        assert!(mem::size_of::<T>() != 0, "TypedArena doesn't support ZSTs");
        assert!(mem::align_of::<T>() <= CHUNK_ALIGN);
        TypedArena {
            chunks: UnsafeCell::new(Vec::new()),
            _marker: PhantomData,
        }
    }

    #[allow(clippy::mut_from_ref)]
    fn chunks_mut(&self) -> &mut Vec<Chunk<T>> {
        // SAFETY: The arena is not Sync, and no method hands out a reference
        // to the Vec or lets user code run while this borrow is alive.
        // Element references point into the chunk allocations, not into the
        // Vec, so they don't alias this borrow.
        unsafe { &mut *self.chunks.get() }
    }

    fn chunks(&self) -> &[Chunk<T>] {
        unsafe { &*self.chunks.get() }
    }

    /// Moves `value` into the arena and returns a reference to it.
    #[allow(clippy::mut_from_ref)]
    pub fn alloc(&self, value: T) -> &mut T {
        unsafe { &mut *self.alloc_ptr(value).as_ptr() }
    }

    /// Moves `value` into the arena and returns a pointer to it. The pointer
    /// stays valid until the arena is dropped or handed to a `CopyCollector`.
    pub fn alloc_ptr(&self, value: T) -> NonNull<T> {
        unsafe { self.alloc_with(|p| ptr::write(p, value)) }
    }

    /// Reserves a slot, lets `init` construct a value in place, and returns a
    /// pointer to it. If `init` panics, the slot stays unused.
    ///
    /// # Safety
    ///
    /// `init` must fully initialize the value it is given, and must not
    /// allocate from this arena.
    pub unsafe fn alloc_with(&self, init: impl FnOnce(*mut T)) -> NonNull<T> {
        let chunks = self.chunks_mut();
        let chunk = match chunks.last_mut() {
            Some(chunk) if chunk.len < chunk.capacity => chunk,
            _ => Self::grow(chunks),
        };
        let p = chunk.ptr.as_ptr().add(chunk.len);
        init(p);
        chunk.len += 1;
        NonNull::new_unchecked(p)
    }

    #[cold]
    fn grow(chunks: &mut Vec<Chunk<T>>) -> &mut Chunk<T> {
        let bytes = match chunks.last() {
            None => FIRST_CHUNK_BYTES,
            Some(last) => (last.bytes * 2).min(MAX_CHUNK_BYTES),
        };
        let bytes = bytes.max(mem::size_of::<T>().next_power_of_two());
        chunks.push(Chunk::new(bytes));
        chunks.last_mut().unwrap()
    }

    /// Returns the number of elements in the arena.
    pub fn len(&self) -> usize {
        self.chunks().iter().map(|c| c.len).sum()
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// Returns the size of all chunks in bytes, including unused space.
    pub fn allocated_bytes(&self) -> usize {
        self.chunks().iter().map(|c| c.bytes).sum()
    }

    /// Returns whether `p` points to an element of this arena.
    /// This takes time linear in the number of chunks.
    pub fn contains(&self, p: *const T) -> bool {
        self.chunks().iter().any(|c| c.contains(p))
    }

    /// Moves all of `other`'s elements into this arena without copying them.
    /// Pointers to `other`'s elements stay valid and now belong to `self`.
    ///
    /// New allocations go into `other`'s last chunk until it is full.
    pub fn append(&self, other: TypedArena<T>) {
        let mut other = ManuallyDrop::new(other);
        let other_chunks = mem::take(other.chunks.get_mut());
        self.chunks_mut().extend(other_chunks);
    }

    pub fn iter_mut(&mut self) -> impl Iterator<Item = &mut T> {
        self.chunks
            .get_mut()
            .iter_mut()
            .flat_map(|c| unsafe { std::slice::from_raw_parts_mut(c.ptr.as_ptr(), c.len) })
    }

    /// Drops every element for which `is_moved_out` returns false, and frees
    /// the chunks. Elements for which it returns true are treated as moved out
    /// and are not dropped.
    fn drop_except(&mut self, is_moved_out: impl Fn(*const T) -> bool) {
        for mut chunk in mem::take(self.chunks.get_mut()) {
            for i in 0..chunk.len {
                unsafe {
                    let p = chunk.ptr.as_ptr().add(i);
                    if !is_moved_out(p) {
                        ptr::drop_in_place(p);
                    }
                }
            }
            unsafe { chunk.dealloc() };
        }
    }
}

impl<T> Drop for TypedArena<T> {
    fn drop(&mut self) {
        self.drop_except(|_| false);
    }
}

/// A chunk of the arena being collected, with one bit per element that is
/// set once the element has moved.
struct FromChunk {
    start: usize,
    end: usize,
    chunk_index: usize,
    moved: Box<[u64]>,
}

/// Moves the reachable elements of an arena into a fresh arena.
///
/// Call `relocate` once for every pointer that is still reachable. Pointers
/// to the same element are rewritten to the same new address, so sharing is
/// preserved. Then call `finish`.
///
/// A moved element's old memory holds the address of its new location, and
/// a bitmap per old chunk records which elements moved. Finding the chunk of
/// a pointer is a binary search over the old chunks.
pub struct CopyCollector<T> {
    old: TypedArena<T>,
    new: TypedArena<T>,
    /// The old chunks, sorted by address.
    from_chunks: Vec<FromChunk>,
    /// The index in `from_chunks` of the last chunk `relocate` found.
    last_hit: usize,
    moved_count: usize,
}

impl<T> CopyCollector<T> {
    pub fn new(old: TypedArena<T>) -> Self {
        assert!(
            mem::size_of::<T>() >= mem::size_of::<NonNull<T>>(),
            "CopyCollector stores a forwarding pointer in each moved element"
        );
        let size = mem::size_of::<T>();
        let mut from_chunks: Vec<FromChunk> = old
            .chunks()
            .iter()
            .enumerate()
            .filter(|(_, c)| c.len > 0)
            .map(|(chunk_index, c)| {
                let start = c.ptr.as_ptr() as usize;
                FromChunk {
                    start,
                    end: start + c.len * size,
                    chunk_index,
                    moved: vec![0u64; c.len.div_ceil(64)].into_boxed_slice(),
                }
            })
            .collect();
        from_chunks.sort_unstable_by_key(|c| c.start);
        CopyCollector {
            old,
            new: TypedArena::new(),
            from_chunks,
            last_hit: 0,
            moved_count: 0,
        }
    }

    /// Moves the element `*slot` points to into the new arena, unless it was
    /// moved already, and makes `*slot` point to the new location. Leaves
    /// `*slot` unchanged if it doesn't point into the old arena.
    ///
    /// # Safety
    ///
    /// - If `*slot` points into the old arena, it must point to an element.
    /// - Nothing may read or write the old arena's elements through any other
    ///   pointer until `finish` has been called and every remaining pointer
    ///   into the old arena has been relocated.
    #[inline]
    pub unsafe fn relocate(&mut self, slot: &mut NonNull<T>) {
        let old = slot.as_ptr();
        let addr = old as usize;
        let last = &self.from_chunks.get(self.last_hit);
        let i = if last.is_some_and(|c| c.start <= addr && addr < c.end) {
            self.last_hit
        } else {
            let i = self.from_chunks.partition_point(|c| c.start <= addr);
            if i == 0 || addr >= self.from_chunks[i - 1].end {
                return;
            }
            self.last_hit = i - 1;
            i - 1
        };
        let chunk = &mut self.from_chunks[i];
        let index = (addr - chunk.start) / mem::size_of::<T>();
        debug_assert_eq!((addr - chunk.start) % mem::size_of::<T>(), 0);
        let (word, bit) = (index / 64, 1u64 << (index % 64));
        let forwarding = old as *mut NonNull<T>;
        if chunk.moved[word] & bit != 0 {
            *slot = ptr::read_unaligned(forwarding);
            return;
        }
        chunk.moved[word] |= bit;
        let new = self.new.alloc_with(|p| ptr::copy_nonoverlapping(old, p, 1));
        ptr::write_unaligned(forwarding, new);
        self.moved_count += 1;
        *slot = new;
    }

    /// Returns the number of elements moved so far.
    pub fn moved_count(&self) -> usize {
        self.moved_count
    }

    /// Returns the new arena and the garbage left in the old one.
    pub fn finish(self) -> (TypedArena<T>, Garbage<T>) {
        (
            self.new,
            Garbage {
                old: ManuallyDrop::new(self.old),
                from_chunks: self.from_chunks,
                moved_count: self.moved_count,
            },
        )
    }
}

/// The old arena after a collection. Dropping it drops the elements that were
/// not moved out and frees the old chunks.
pub struct Garbage<T> {
    old: ManuallyDrop<TypedArena<T>>,
    from_chunks: Vec<FromChunk>,
    moved_count: usize,
}

unsafe impl<T: Send> Send for Garbage<T> {}

impl<T> Garbage<T> {
    /// Returns the number of unreachable elements that dropping will destroy.
    pub fn len(&self) -> usize {
        self.old.len() - self.moved_count
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

impl<T> Drop for Garbage<T> {
    fn drop(&mut self) {
        let mut chunks = mem::take(self.old.chunks.get_mut());
        for from in &self.from_chunks {
            let chunk = &chunks[from.chunk_index];
            for i in 0..chunk.len {
                if from.moved[i / 64] & (1u64 << (i % 64)) == 0 {
                    unsafe { ptr::drop_in_place(chunk.ptr.as_ptr().add(i)) };
                }
            }
        }
        for chunk in &mut chunks {
            unsafe { chunk.dealloc() };
        }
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

    #[test]
    fn alloc_and_read() {
        let arena = TypedArena::new();
        let a = arena.alloc(1u64);
        let b = arena.alloc(2u64);
        *a += 10;
        assert_eq!((*a, *b), (11, 2));
        assert_eq!(arena.len(), 2);
    }

    #[test]
    fn alloc_with_constructs_in_place() {
        let arena = TypedArena::new();
        let p = unsafe { arena.alloc_with(|p: *mut u64| p.write(7)) };
        assert_eq!(unsafe { *p.as_ref() }, 7);
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
            arena.alloc_with(|_: *mut u64| panic!("init failed"));
        }));
        assert!(result.is_err());
        assert_eq!(arena.len(), 1);
    }

    #[test]
    fn addresses_are_stable_across_growth() {
        let arena = TypedArena::new();
        let ptrs: Vec<_> = (0..10_000u64).map(|i| arena.alloc_ptr(i)).collect();
        for (i, p) in ptrs.iter().enumerate() {
            assert_eq!(unsafe { *p.as_ref() }, i as u64);
            assert!(arena.contains(p.as_ptr()));
        }
        assert!(!arena.contains(&0u64));
    }

    #[test]
    fn contains_rejects_misaligned_pointers() {
        let arena = TypedArena::new();
        let p = arena.alloc_ptr([0u8; 16]).as_ptr() as *const u8;
        assert!(!arena.contains(unsafe { p.add(8) } as *const [u8; 16]));
    }

    #[test]
    fn drop_runs_destructors() {
        let drops = Rc::new(AtomicUsize::new(0));
        {
            let arena = TypedArena::new();
            for i in 0..1000 {
                arena.alloc(DropCounter(drops.clone(), i));
            }
        }
        assert_eq!(drops.load(Ordering::Relaxed), 1000);
    }

    #[test]
    fn append_keeps_pointers_valid() {
        let a = TypedArena::new();
        let b = TypedArena::new();
        let pa = a.alloc_ptr(String::from("a"));
        let pb = b.alloc_ptr(String::from("b"));
        a.append(b);
        let pc = a.alloc_ptr(String::from("c"));
        assert_eq!(a.len(), 3);
        assert!(a.contains(pb.as_ptr()));
        unsafe {
            assert_eq!(
                (
                    pa.as_ref().as_str(),
                    pb.as_ref().as_str(),
                    pc.as_ref().as_str()
                ),
                ("a", "b", "c")
            );
        }
    }

    #[test]
    fn collect_preserves_sharing_and_drops_garbage() {
        let drops = Rc::new(AtomicUsize::new(0));
        let arena = TypedArena::new();
        let shared = arena.alloc_ptr(DropCounter(drops.clone(), 1));
        let single = arena.alloc_ptr(DropCounter(drops.clone(), 2));
        for i in 0..100 {
            arena.alloc(DropCounter(drops.clone(), 100 + i));
        }

        // Three "owners": two share one element.
        let mut slots = [shared, shared, single];
        let mut collector = CopyCollector::new(arena);
        for slot in &mut slots {
            unsafe { collector.relocate(slot) };
        }
        assert_eq!(collector.moved_count(), 2);
        let (new_arena, garbage) = collector.finish();

        assert_eq!(slots[0], slots[1]);
        assert_ne!(slots[0], shared);
        assert!(new_arena.contains(slots[0].as_ptr()));
        assert_eq!(new_arena.len(), 2);
        assert_eq!(garbage.len(), 100);
        assert_eq!(drops.load(Ordering::Relaxed), 0);

        drop(garbage);
        assert_eq!(drops.load(Ordering::Relaxed), 100);
        unsafe {
            assert_eq!(slots[0].as_ref().1, 1);
            assert_eq!(slots[2].as_ref().1, 2);
        }
        drop(new_arena);
        assert_eq!(drops.load(Ordering::Relaxed), 102);
    }

    #[test]
    fn collect_leaves_foreign_pointers_alone() {
        let arena = TypedArena::new();
        let mut inside = arena.alloc_ptr(1u64);
        let outside = Box::leak(Box::new(2u64));
        let mut foreign = NonNull::from(&mut *outside);
        let mut collector = CopyCollector::new(arena);
        unsafe {
            collector.relocate(&mut foreign);
            collector.relocate(&mut inside);
        }
        assert_eq!(foreign, NonNull::from(&mut *outside));
        assert_eq!(collector.moved_count(), 1);
        let (new_arena, _garbage) = collector.finish();
        assert!(new_arena.contains(inside.as_ptr()));
        assert_eq!(unsafe { *inside.as_ref() }, 1);
        drop(unsafe { Box::from_raw(outside) });
    }

    #[test]
    fn chunk_pool_recycles_chunks() {
        // Other tests may use the pool concurrently, so only check that this
        // test's chunks come back.
        set_chunk_pool_limit(usize::MAX);
        let arena = TypedArena::new();
        let first = arena.alloc_ptr([0u64; 8]).as_ptr() as usize;
        drop(arena);
        let reused = (0..64).any(|_| {
            let arena = TypedArena::new();
            let p = arena.alloc_ptr([0u64; 8]).as_ptr() as usize;
            std::mem::forget(arena);
            p == first
        });
        assert!(reused);
        set_chunk_pool_limit(0);
        assert_eq!(chunk_pool_bytes(), 0);
    }

    #[test]
    fn garbage_can_be_dropped_on_another_thread() {
        let arena = TypedArena::new();
        let mut keep = arena.alloc_ptr(Arc::new(5));
        let dropped = Arc::new(6);
        arena.alloc(dropped.clone());

        let mut collector = CopyCollector::new(arena);
        unsafe { collector.relocate(&mut keep) };
        let (new_arena, garbage) = collector.finish();
        std::thread::spawn(move || drop(garbage)).join().unwrap();

        assert_eq!(Arc::strong_count(&dropped), 1);
        assert_eq!(unsafe { **keep.as_ref() }, 5);
        drop(new_arena);
    }

    #[test]
    fn repeated_collections() {
        let mut arena = TypedArena::new();
        let mut live: Vec<NonNull<String>> = Vec::new();
        for round in 0..20 {
            for i in 0..50 {
                let p = arena.alloc_ptr(format!("{round}-{i}"));
                if i % 5 == 0 {
                    live.push(p);
                }
            }
            live.retain(|p| unsafe { !p.as_ref().ends_with("-0") } || round % 2 == 0);
            let mut collector = CopyCollector::new(arena);
            for p in &mut live {
                unsafe { collector.relocate(p) };
            }
            let (new_arena, _garbage) = collector.finish();
            arena = new_arena;
            assert_eq!(arena.len(), live.len());
        }
        for p in &live {
            assert!(unsafe { p.as_ref() }.contains('-'));
        }
    }
}

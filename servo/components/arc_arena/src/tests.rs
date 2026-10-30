/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

use super::*;
use std::sync::atomic::{AtomicUsize, Ordering};

#[test]
fn test_basic_alloc() {
    let arena = ArcArena::new();
    let arc = arena.alloc(42);
    assert_eq!(*arc, 42);
}

#[test]
fn test_clone() {
    let arena = ArcArena::new();
    let arc1 = arena.alloc(100);
    let arc2 = arc1.clone();
    assert_eq!(*arc1, 100);
    assert_eq!(*arc2, 100);
}

#[test]
fn test_unique_arc() {
    let arena = ArcArena::new();
    let mut unique = arena.alloc_unique(50);
    *unique = 75;
    assert_eq!(*unique, 75);

    let shared = unique.into_shared();
    assert_eq!(*shared, 75);
}

#[test]
fn test_uninit() {
    let arena = ArcArena::new();
    let uninit = arena.alloc_uninit();
    let unique = uninit.write(123);
    assert_eq!(*unique, 123);
}

#[test]
fn test_multiple_allocs() {
    let arena = ArcArena::new();
    let arcs: Vec<_> = (0..10).map(|i| arena.alloc(i)).collect();

    for (i, arc) in arcs.iter().enumerate() {
        assert_eq!(**arc, i);
    }
}

#[test]
fn test_buffer_growth() {
    let arena = ArcArena::new();
    // First buffer: 4 cells
    // Second buffer: 8 cells
    // Total: 12 cells
    let arcs: Vec<_> = (0..12).map(|i| arena.alloc(i)).collect();

    for (i, arc) in arcs.iter().enumerate() {
        assert_eq!(**arc, i);
    }
}

#[test]
fn test_free_and_reuse() {
    let arena = ArcArena::new();

    // Allocate and drop
    let arc1 = arena.alloc(1);
    drop(arc1);

    // Allocate again, should reuse the freed cell
    let arc2 = arena.alloc(2);
    assert_eq!(*arc2, 2);
}

#[test]
fn test_iterator_empty() {
    let arena: ArcArena<i32> = ArcArena::new();
    let count = arena.iter().count();
    assert_eq!(count, 0);
}

#[test]
fn test_iterator_single() {
    let arena = ArcArena::new();
    let _arc = arena.alloc(42);

    let items: Vec<_> = arena.iter().collect();
    assert_eq!(items.len(), 1);
    assert_eq!(*items[0], 42);
}

#[test]
fn test_for_each_live_unsynchronized() {
    let arena = ArcArena::new();
    let _arc1 = arena.alloc(1);
    let arc2 = arena.alloc(2);
    let _arc3 = arena.alloc(3);
    drop(arc2);
    let mut values = Vec::new();
    unsafe { arena.for_each_live_unsynchronized(|p| values.push(*p.as_ref())) };
    values.sort();
    assert_eq!(values, vec![1, 3]);
}

#[test]
fn test_iterator_multiple() {
    let arena = ArcArena::new();
    let _arc1 = arena.alloc(1);
    let _arc2 = arena.alloc(2);
    let _arc3 = arena.alloc(3);

    let items: Vec<_> = arena.iter().collect();
    assert_eq!(items.len(), 3);

    let mut values: Vec<_> = items.iter().map(|arc| **arc).collect();
    values.sort();
    assert_eq!(values, vec![1, 2, 3]);
}

#[test]
fn test_iterator_with_dropped() {
    let arena = ArcArena::new();
    let arc1 = arena.alloc(1);
    let _arc2 = arena.alloc(2);
    drop(arc1);

    let items: Vec<_> = arena.iter().collect();
    assert_eq!(items.len(), 1);
    assert_eq!(*items[0], 2);
}

#[test]
fn test_iterator_doesnt_include_unique() {
    let arena = ArcArena::new();
    let _unique = arena.alloc_unique(100);
    let _arc = arena.alloc(200);

    let items: Vec<_> = arena.iter().collect();
    dbg!(&items);
    assert_eq!(items.len(), 1);
    assert_eq!(*items[0], 200);
}

#[test]
fn test_drop_order() {
    use std::sync::Arc as StdArc;
    use std::sync::atomic::{AtomicUsize, Ordering};

    let counter = StdArc::new(AtomicUsize::new(0));

    struct DropCounter {
        counter: StdArc<AtomicUsize>,
    }

    impl Drop for DropCounter {
        fn drop(&mut self) {
            self.counter.fetch_add(1, Ordering::SeqCst);
        }
    }

    let arena = ArcArena::new();
    let arc1 = arena.alloc(DropCounter {
        counter: counter.clone(),
    });
    let arc2 = arc1.clone();

    drop(arc1);
    assert_eq!(
        counter.load(Ordering::SeqCst),
        0,
        "arc2 still has a referecne to the same object"
    );

    drop(arc2);
    assert_eq!(
        counter.load(Ordering::SeqCst),
        1,
        "both refs dropped, object freed"
    );
}

#[test]
fn test_send_sync() {
    fn assert_send<T: Send>() {}
    fn assert_sync<T: Sync>() {}

    assert_send::<ArcArena<i32>>();
    assert_sync::<ArcArena<i32>>();
    assert_send::<Arc<i32>>();
    assert_sync::<Arc<i32>>();
    assert_send::<UniqueArc<i32>>();
    assert_sync::<UniqueArc<i32>>();
}

#[test]
fn test_from_into_raw() {
    let arena = ArcArena::new();
    let arc1 = arena.alloc(999);
    let ptr = arc1.into_raw();
    let arc2 = unsafe { Arc::from_raw(ptr) };
    assert_eq!(*arc2, 999);
}

#[test]
fn test_arena_outlived_by_arc() {
    let arc = {
        let arena = ArcArena::new();
        arena.alloc(42)
    };
    // Arena is dropped, but Arc should still be valid
    assert_eq!(*arc, 42);
}

#[test]
fn test_concurrent_alloc() {
    use std::sync::Arc as StdArc;
    use std::thread;

    let arena = StdArc::new(ArcArena::new());
    let handles: Vec<_> = (0..4)
        .map(|i| {
            let arena = arena.clone();
            thread::spawn(move || {
                let arcs: Vec<_> = (0..100).map(|j| arena.alloc(i * 100 + j)).collect();
                arcs
            })
        })
        .collect();

    for handle in handles {
        let arcs = handle.join().unwrap();
        assert_eq!(arcs.len(), 100);
    }
}

#[test]
fn test_concurrent_alloc_repeated() {
    use std::sync::Arc as StdArc;
    use std::thread;

    for iteration in 0..100 {
        let arena = StdArc::new(ArcArena::new());
        let handles: Vec<_> = (0..4)
            .map(|i| {
                let arena = arena.clone();
                thread::spawn(move || {
                    let arcs: Vec<_> = (0..100).map(|j| arena.alloc(i * 100 + j)).collect();
                    arcs
                })
            })
            .collect();

        for handle in handles {
            let arcs = handle.join().unwrap();
            assert_eq!(arcs.len(), 100, "Failed on iteration {}", iteration);
        }
    }
}

#[test]
fn test_concurrent_iter() {
    use std::sync::Arc as StdArc;
    use std::thread;

    let arena = StdArc::new(ArcArena::new());

    // Allocate some values
    let _arcs: Vec<_> = (0..50).map(|i| arena.alloc(i)).collect();

    let handles: Vec<_> = (0..4)
        .map(|_| {
            let arena = arena.clone();
            thread::spawn(move || {
                let items: Vec<_> = arena.iter().collect();
                items.len()
            })
        })
        .collect();

    for handle in handles {
        let count = handle.join().unwrap();
        assert_eq!(count, 50);
    }
}

#[test]
fn test_detached_arc() {
    let arc = Arc::new(42);
    assert_eq!(*arc, 42);
    assert!(!arc.is_arena_allocated());

    let arc2 = arc.clone();
    assert_eq!(*arc2, 42);

    drop(arc);
    assert_eq!(*arc2, 42);
}

#[test]
fn test_detached_unique() {
    let mut unique = UniqueArc::new(100);
    *unique = 200;
    assert_eq!(*unique, 200);

    let arc = unique.into_shared();
    assert_eq!(*arc, 200);
    assert!(!arc.is_arena_allocated());
}

#[test]
fn test_mixed_arena_and_detached() {
    let arena = ArcArena::new();
    let arena_arc = arena.alloc(1);
    let detached_arc = Arc::new(2);

    assert!(arena_arc.is_arena_allocated());
    assert!(!detached_arc.is_arena_allocated());

    assert_eq!(*arena_arc, 1);
    assert_eq!(*detached_arc, 2);
}

#[test]
fn test_detached_uninit() {
    let uninit = UniqueMaybeUninitArc::<i32>::new();
    let unique = uninit.write(42);
    assert_eq!(*unique, 42);

    let arc = unique.into_shared();
    assert_eq!(*arc, 42);
    assert!(!arc.is_arena_allocated());
}

#[test]
fn test_concurrent_drop_count() {
    use std::sync::Arc as StdArc;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::thread;

    let drop_counter = StdArc::new(AtomicUsize::new(0));

    struct DropCounter {
        counter: StdArc<AtomicUsize>,
        _id: usize,
    }

    impl Drop for DropCounter {
        fn drop(&mut self) {
            self.counter.fetch_add(1, Ordering::SeqCst);
        }
    }

    let arena = StdArc::new(ArcArena::new());

    // Allocate values that will be dropped concurrently
    let arcs: Vec<_> = (0..100)
        .map(|i| {
            arena.alloc(DropCounter {
                counter: drop_counter.clone(),
                _id: i,
            })
        })
        .collect();

    // Spawn threads that will drop the arcs and iterate concurrently
    let handles: Vec<_> = arcs
        .into_iter()
        .enumerate()
        .map(|(i, arc)| {
            let arena = arena.clone();
            thread::spawn(move || {
                // Some threads iterate before dropping
                if i % 2 == 0 {
                    let _: Vec<_> = arena.iter().collect();
                }
                drop(arc);
            })
        })
        .collect();

    for handle in handles {
        handle.join().unwrap();
    }

    // Each value should be dropped exactly once
    assert_eq!(drop_counter.load(Ordering::SeqCst), 100);
}

#[test]
fn test_arc_slice() {
    let arc: Arc<[i32]> = Arc::from_slice(&[1, 2, 3, 4, 5]);
    assert_eq!(arc.len(), 5);
    assert_eq!(arc[0], 1);
    assert_eq!(arc[2], 3);
    assert_eq!(arc[4], 5);

    let arc2 = arc.clone();
    assert_eq!(arc2.len(), 5);
    assert_eq!(arc2[2], 3);

    assert!(!arc.is_arena_allocated());
}

#[test]
fn test_arc_slice_from_iter() {
    let arc: Arc<[i32]> = Arc::from_iter(vec![10, 20, 30]);
    assert_eq!(arc.len(), 3);
    assert_eq!(arc[0], 10);
    assert_eq!(arc[1], 20);
    assert_eq!(arc[2], 30);
}

#[test]
fn test_arc_str() {
    let arc: Arc<str> = Arc::from_str("hello world").unwrap();
    assert_eq!(&*arc, "hello world");
    assert_eq!(arc.len(), 11);

    let arc2 = arc.clone();
    assert_eq!(&*arc2, "hello world");

    assert!(!arc.is_arena_allocated());
}

#[test]
fn test_arc_empty_slice() {
    let arc: Arc<[i32]> = Arc::from_slice(&[]);
    assert_eq!(arc.len(), 0);
}

#[test]
fn test_arc_empty_str() {
    let arc: Arc<str> = Arc::from_str("").unwrap();
    assert_eq!(&*arc, "");
    assert_eq!(arc.len(), 0);
}

#[test]
fn test_arc_trait_object() {
    trait MyTrait {
        fn value(&self) -> i32;
    }

    struct MyStruct(i32);
    impl MyTrait for MyStruct {
        fn value(&self) -> i32 {
            self.0
        }
    }

    // Create trait object using unsize_unchecked()
    let concrete: Arc<MyStruct> = Arc::new(MyStruct(42));
    let trait_obj: Arc<dyn MyTrait> =
        unsafe { Arc::unsize_unchecked(concrete, |x| x as *mut dyn MyTrait) };
    assert_eq!(trait_obj.value(), 42);

    let trait_obj2 = trait_obj.clone();
    assert_eq!(trait_obj2.value(), 42);

    assert!(!trait_obj.is_arena_allocated());
}

#[test]
fn test_arc_trait_object_from_arena() {
    trait MyTrait {
        fn get(&self) -> i32;
    }

    struct MyStruct(i32);
    impl MyTrait for MyStruct {
        fn get(&self) -> i32 {
            self.0
        }
    }

    let arena = ArcArena::new();
    let concrete = arena.alloc(MyStruct(100));
    let trait_obj: Arc<dyn MyTrait> =
        unsafe { Arc::unsize_unchecked(concrete, |x| x as *mut dyn MyTrait) };
    assert_eq!(trait_obj.get(), 100);

    // Should still be arena-allocated
    assert!(trait_obj.is_arena_allocated());

    let trait_obj2 = trait_obj.clone();
    assert_eq!(trait_obj2.get(), 100);
}

#[test]
fn test_mixed_sized_and_dst() {
    let arena = ArcArena::new();
    let arena_arc = arena.alloc(42); // Sized, arena-allocated
    let dst_arc: Arc<[i32]> = Arc::from_slice(&[1, 2, 3]); // DST, detached

    assert!(arena_arc.is_arena_allocated());
    assert!(!dst_arc.is_arena_allocated());

    assert_eq!(*arena_arc, 42);
    assert_eq!(dst_arc.len(), 3);
    assert_eq!(dst_arc[1], 2);
}

#[test]
fn test_ptr_eq() {
    let arc1 = Arc::new(5);
    let arc2 = arc1.clone();
    let arc3 = Arc::new(5);

    // Same allocation
    assert!(Arc::ptr_eq(&arc1, &arc2));
    assert!(Arc::ptr_eq(&arc2, &arc1));

    // Different allocations
    assert!(!Arc::ptr_eq(&arc1, &arc3));
    assert!(!Arc::ptr_eq(&arc2, &arc3));

    // Test with arena-allocated
    let arena = ArcArena::new();
    let arena_arc1 = arena.alloc(10);
    let arena_arc2 = arena_arc1.clone();
    let arena_arc3 = arena.alloc(10);

    assert!(Arc::ptr_eq(&arena_arc1, &arena_arc2));
    assert!(!Arc::ptr_eq(&arena_arc1, &arena_arc3));
}

#[test]
fn test_is_unique() {
    // Detached arc
    let arc = Arc::new(42);
    assert!(arc.is_unique());

    let arc2 = arc.clone();
    assert!(!arc.is_unique());
    assert!(!arc2.is_unique());

    drop(arc2);
    assert!(arc.is_unique());

    // Arena-allocated arc
    let arena = ArcArena::new();
    let arena_arc = arena.alloc(100);
    assert!(arena_arc.is_unique());

    let arena_arc2 = arena_arc.clone();
    assert!(!arena_arc.is_unique());
    assert!(!arena_arc2.is_unique());

    drop(arena_arc2);
    assert!(arena_arc.is_unique());
}

#[test]
fn test_raw_ptr_and_heap_ptr() {
    let arc = Arc::new(42);

    // raw_ptr should point to the value
    let raw = arc.raw_ptr();
    assert_eq!(unsafe { *raw.as_ptr() }, 42);

    // heap_ptr should point to the header (before the value)
    let heap = arc.heap_ptr();
    assert!(!heap.is_null());

    // The heap pointer should be before the raw pointer
    assert!(heap < raw.as_ptr() as *const std::ffi::c_void);

    // Test with arena-allocated
    let arena = ArcArena::new();
    let arena_arc = arena.alloc(100);
    let arena_raw = arena_arc.raw_ptr();
    let arena_heap = arena_arc.heap_ptr();

    assert_eq!(unsafe { *arena_raw.as_ptr() }, 100);
    assert!(!arena_heap.is_null());
    assert!(arena_heap < arena_raw.as_ptr() as *const std::ffi::c_void);
}

#[test]
fn test_get_mut() {
    // When unique
    let mut arc = Arc::new(42);
    assert!(Arc::get_mut(&mut arc).is_some());
    *Arc::get_mut(&mut arc).unwrap() = 100;
    assert_eq!(*arc, 100);

    // When not unique
    let arc2 = arc.clone();
    assert!(Arc::get_mut(&mut arc).is_none());
    drop(arc2);

    // Unique again
    assert!(Arc::get_mut(&mut arc).is_some());
    *Arc::get_mut(&mut arc).unwrap() = 200;
    assert_eq!(*arc, 200);

    // Test with arena-allocated
    let arena = ArcArena::new();
    let mut arena_arc = arena.alloc(50);
    *Arc::get_mut(&mut arena_arc).unwrap() = 75;
    assert_eq!(*arena_arc, 75);
}

#[test]
fn test_make_mut() {
    // When unique - no clone
    let mut arc1 = Arc::new(String::from("hello"));
    Arc::make_mut(&mut arc1).push_str(" world");
    assert_eq!(*arc1, "hello world");

    // When shared - will clone
    let arc2 = arc1.clone();
    assert_eq!(*arc1, "hello world");
    assert_eq!(*arc2, "hello world");

    // Modify arc1 - should clone
    Arc::make_mut(&mut arc1).push('!');
    assert_eq!(*arc1, "hello world!");
    assert_eq!(*arc2, "hello world"); // arc2 unchanged

    // arc1 is now unique again
    Arc::make_mut(&mut arc1).push_str("!!");
    assert_eq!(*arc1, "hello world!!!");

    // Test with arena-allocated
    let arena = ArcArena::new();
    let mut arena_arc = arena.alloc(vec![1, 2, 3]);
    let arena_arc2 = arena_arc.clone();

    Arc::make_mut(&mut arena_arc).push(4);
    assert_eq!(*arena_arc, vec![1, 2, 3, 4]);
    assert_eq!(*arena_arc2, vec![1, 2, 3]); // Unchanged
}

#[test]
fn test_arc_borrow() {
    let arc = Arc::new(42);
    let borrow = arc.borrow_arc();

    // Can dereference
    assert_eq!(*borrow, 42);

    // Is Copy
    let borrow2 = borrow;
    assert_eq!(*borrow2, 42);

    // Can clone into Arc
    let arc2 = borrow.clone_arc();
    assert_eq!(*arc2, 42);

    // ptr_eq works
    let borrow3 = arc2.borrow_arc();
    assert!(ArcBorrow::ptr_eq(&borrow, &borrow3));

    // Test with arena-allocated
    let arena = ArcArena::new();
    let arena_arc = arena.alloc(100);
    let arena_borrow = arena_arc.borrow_arc();
    assert_eq!(*arena_borrow, 100);
}

#[test]
fn test_arc_borrow_with_arc() {
    fn takes_arc_ref(arc: &Arc<i32>) -> i32 {
        **arc * 2
    }

    let arc = Arc::new(21);
    let borrow = arc.borrow_arc();

    let result = borrow.with_arc(takes_arc_ref);
    assert_eq!(result, 42);

    // Can clone inside with_arc
    let result2 = borrow.with_arc(|arc_ref| {
        let cloned = arc_ref.clone();
        *cloned * 3
    });
    assert_eq!(result2, 63);
}

#[test]
#[cfg_attr(miri, ignore)] // from_ref is not Stacked Borrows compatible; see its docs.
fn test_arc_borrow_from_ref() {
    let arc = Arc::new(String::from("hello"));
    let reference: &String = &arc;

    // SAFETY: We know this reference comes from an Arc
    let borrow = unsafe { ArcBorrow::from_ref(reference) };
    assert_eq!(&**borrow, "hello");

    let arc2 = borrow.clone_arc();
    assert_eq!(*arc2, "hello");
}

#[test]
fn test_arc_borrow_no_refcount_change() {
    let arc = Arc::new(42);
    assert!(arc.is_unique());

    // Create borrow - should not affect refcount
    let borrow = arc.borrow_arc();
    assert!(arc.is_unique());

    // Copy borrow - still no refcount change
    let _borrow2 = borrow;
    assert!(arc.is_unique());

    // Only clone_arc increments refcount
    let arc2 = borrow.clone_arc();
    assert!(!arc.is_unique());
    drop(arc2);
    assert!(arc.is_unique());
}

#[test]
fn test_dst_drop() {
    use std::sync::Arc as StdArc;

    let counter = StdArc::new(AtomicUsize::new(0));

    struct DropCounter {
        counter: StdArc<AtomicUsize>,
    }

    impl Drop for DropCounter {
        fn drop(&mut self) {
            self.counter.fetch_add(1, Ordering::SeqCst);
        }
    }

    let items = vec![
        DropCounter {
            counter: counter.clone(),
        },
        DropCounter {
            counter: counter.clone(),
        },
        DropCounter {
            counter: counter.clone(),
        },
    ];

    let arc: Arc<[DropCounter]> = Arc::from_iter(items);
    assert_eq!(arc.len(), 3);
    assert_eq!(counter.load(Ordering::SeqCst), 0);

    let arc2 = arc.clone();
    drop(arc);
    assert_eq!(counter.load(Ordering::SeqCst), 0);

    drop(arc2);
    assert_eq!(counter.load(Ordering::SeqCst), 3);
}

#[test]
fn test_new_leaked() {
    let leaked = Arc::new_leaked(42);
    assert_eq!(*leaked, 42);
    assert!(leaked.is_static());

    // Clone should not modify refcount
    let leaked2 = leaked.clone();
    assert_eq!(*leaked2, 42);
    assert!(leaked2.is_static());

    // heap_ptr should return null for static refs
    assert!(leaked.heap_ptr().is_null());

    // Dropping should not deallocate
    drop(leaked);
    drop(leaked2);
    // If we had deallocated, this would crash or cause UB
}

#[test]
fn test_new_static() {
    use std::alloc::alloc;

    let arc = unsafe { Arc::new_static(|layout| alloc(layout), String::from("static string")) };

    assert_eq!(&*arc, "static string");
    assert!(arc.is_static());
    assert!(arc.heap_ptr().is_null());

    let arc2 = arc.clone();
    assert_eq!(&*arc2, "static string");
    assert!(arc2.is_static());
}

#[test]
fn test_from_raw_addrefed() {
    let arc1 = Arc::new(100);
    let raw = Arc::into_raw(arc1.clone());

    // arc1 has refcount 2 (arc1 itself + the raw pointer)
    assert!(!arc1.is_unique());

    // Create new Arc without consuming the raw pointer's reference
    // This should increment refcount to 3
    let arc2 = unsafe { Arc::from_raw_addrefed(raw) };
    assert_eq!(*arc2, 100);

    // Both arc1 and arc2 are valid, refcount is 3 (arc1 + raw + arc2)
    assert_eq!(*arc1, 100);
    assert!(!arc1.is_unique());

    drop(arc2);
    // Refcount is now 2 (arc1 + raw)
    assert!(!arc1.is_unique());

    // Clean up the raw pointer
    let arc3 = unsafe { Arc::from_raw(raw) };
    // Refcount still 2 (arc1 + arc3)
    assert!(!arc1.is_unique());

    drop(arc3);
    // Finally back to 1
    assert!(arc1.is_unique());
}

#[test]
fn test_is_static() {
    let normal = Arc::new(42);
    assert!(!normal.is_static());

    let leaked = Arc::new_leaked(42);
    assert!(leaked.is_static());

    let arena = ArcArena::new();
    let arena_arc = arena.alloc(42);
    assert!(!arena_arc.is_static());
}

#[test]
fn test_static_no_drop() {
    use std::sync::Arc as StdArc;

    let counter = StdArc::new(AtomicUsize::new(0));

    struct DropCounter {
        counter: StdArc<AtomicUsize>,
    }

    impl Drop for DropCounter {
        fn drop(&mut self) {
            self.counter.fetch_add(1, Ordering::SeqCst);
        }
    }

    let leaked = Arc::new_leaked(DropCounter {
        counter: counter.clone(),
    });

    // Clone and drop multiple times
    let leaked2 = leaked.clone();
    let leaked3 = leaked.clone();
    drop(leaked);
    drop(leaked2);
    drop(leaked3);

    // Drop counter should still be 0 since static refs never drop their value
    assert_eq!(counter.load(Ordering::SeqCst), 0);
}

#[test]
fn test_static_heap_ptr() {
    let normal = Arc::new(42);
    let leaked = Arc::new_leaked(42);

    // Normal arc should have non-null heap_ptr
    assert!(!normal.heap_ptr().is_null());

    // Static arc should have null heap_ptr (matches servo_arc behavior)
    assert!(leaked.heap_ptr().is_null());
}

#[test]
fn test_concurrent_alloc_drop_iterate() {
    use std::sync::Arc as StdArc;
    use std::sync::atomic::AtomicBool;

    struct Tracked {
        alive: AtomicBool,
        drops: StdArc<AtomicUsize>,
    }
    impl Drop for Tracked {
        fn drop(&mut self) {
            assert!(self.alive.swap(false, Ordering::Relaxed), "double drop");
            self.drops.fetch_add(1, Ordering::Relaxed);
        }
    }

    const THREADS: usize = 4;
    const ROUNDS: usize = 2000;

    let arena = ArcArena::new();
    let drops = StdArc::new(AtomicUsize::new(0));
    let stop = AtomicBool::new(false);

    std::thread::scope(|s| {
        for _ in 0..THREADS {
            s.spawn(|| {
                let mut held = Vec::new();
                for i in 0..ROUNDS {
                    held.push(arena.alloc(Tracked {
                        alive: AtomicBool::new(true),
                        drops: drops.clone(),
                    }));
                    if i % 3 == 0 {
                        held.swap_remove(i % held.len());
                    }
                    if held.len() > 64 {
                        held.clear();
                    }
                }
            });
        }
        s.spawn(|| {
            while !stop.load(Ordering::Relaxed) {
                for arc in arena.iter() {
                    assert!(
                        arc.alive.load(Ordering::Relaxed),
                        "iterator yielded a dead value"
                    );
                }
            }
        });
        // Let the iterator run until the allocating threads are done.
        while arena.num_live() > 0 || drops.load(Ordering::Relaxed) < THREADS * ROUNDS {
            std::thread::yield_now();
        }
        stop.store(true, Ordering::Relaxed);
    });

    assert_eq!(drops.load(Ordering::Relaxed), THREADS * ROUNDS);
    assert_eq!(arena.num_live(), 0);
}

#[test]
fn test_arc_borrow_from_ptr() {
    let arena = ArcArena::new();
    let arc = arena.alloc(7);
    let raw = Arc::into_raw(arc);
    let borrow = unsafe { ArcBorrow::from_ptr(NonNull::new_unchecked(raw as *mut i32)) };
    let arc2 = borrow.clone_arc();
    assert_eq!(*arc2, 7);
    drop(arc2);
    drop(unsafe { Arc::from_raw(raw) });
    assert_eq!(arena.num_live(), 0);
}

#[test]
fn test_local_free_list_reuses_slots() {
    let arena = ArcArena::new();
    let first: Vec<_> = (0..100u64).map(|i| arena.alloc(i)).collect();
    let addrs: std::collections::HashSet<_> = first.iter().map(|a| a.raw_ptr()).collect();
    drop(first);
    let capacity = arena.capacity();
    let local = LocalFreeList::new();
    let second: Vec<_> = (0..100u64)
        .map(|i| {
            unsafe { arena.alloc_uninit_local(&local) }
                .write(i)
                .into_shared()
        })
        .collect();
    assert_eq!(arena.capacity(), capacity);
    assert!(second.iter().all(|a| addrs.contains(&a.raw_ptr())));
    assert_eq!(arena.iter().count(), 100);
    drop(second);
    drop(local);
    assert_eq!(arena.num_live(), 0);
}

#[test]
fn test_local_free_list_returns_slots_on_drop() {
    let arena = ArcArena::new();
    let first: Vec<_> = (0..10u64).map(|i| arena.alloc(i)).collect();
    drop(first);
    let local = LocalFreeList::new();
    let one = unsafe { arena.alloc_uninit_local(&local) }
        .write(0)
        .into_shared();
    drop(local);
    let capacity = arena.capacity();
    let rest: Vec<_> = (0..9u64).map(|i| arena.alloc(i)).collect();
    assert_eq!(arena.capacity(), capacity);
    drop((one, rest));
}

#[test]
fn test_local_free_lists_share_free_slots() {
    let arena = ArcArena::new();
    let first: Vec<_> = (0..1000u64).map(|i| arena.alloc(i)).collect();
    drop(first);
    let allocated = arena.allocated_bytes();
    let locals = [LocalFreeList::new(), LocalFreeList::new()];
    let second: Vec<_> = (0..1000u64)
        .map(|i| {
            unsafe { arena.alloc_uninit_local(&locals[i as usize % 2]) }
                .write(i)
                .into_shared()
        })
        .collect();
    assert_eq!(arena.allocated_bytes(), allocated);
    drop(second);
    drop(locals);
    assert_eq!(arena.num_live(), 0);
}

#[test]
fn test_local_free_lists_concurrently() {
    let arena = std::sync::Arc::new(ArcArena::new());
    let threads: Vec<_> = (0..4)
        .map(|t| {
            let arena = arena.clone();
            std::thread::spawn(move || {
                let local = LocalFreeList::new();
                for round in 0..200 {
                    let arcs: Vec<_> = (0..50usize)
                        .map(|i| {
                            unsafe { arena.alloc_uninit_local(&local) }
                                .write(t * 1_000_000 + round * 100 + i)
                                .into_shared()
                        })
                        .collect();
                    for (i, a) in arcs.iter().enumerate() {
                        assert_eq!(**a, t * 1_000_000 + round * 100 + i);
                    }
                }
            })
        })
        .collect();
    for t in threads {
        t.join().unwrap();
    }
    assert_eq!(arena.num_live(), 0);
}

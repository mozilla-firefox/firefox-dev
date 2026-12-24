/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

use crate::*;

fn fill(p: *mut u8, n: usize, v: u8) {
    unsafe { core::ptr::write_bytes(p, v, n) }
}

fn check(p: *const u8, n: usize, v: u8) {
    for i in 0..n {
        assert_eq!(unsafe { *p.add(i) }, v, "byte {i} of {n}");
    }
}

#[test]
fn sizes_roundtrip() {
    let mut v = Vec::new();
    for &n in &[
        0usize,
        1,
        15,
        16,
        17,
        100,
        256,
        257,
        1000,
        1024,
        1025,
        4096,
        4097,
        20000,
        32768,
        32769,
        100_000,
        1 << 20,
        4 << 20,
        (4 << 20) + 1,
        9 << 20,
    ] {
        let p = malloc(n);
        assert!(!p.is_null());
        assert_eq!(p.addr() % 16, 0);
        assert!(usable_size(p) >= n, "n={n}");
        assert!(good_size(n) >= usable_size(p), "n={n}");
        if !crate::user::SECURE || n > 32768 - 8 {
            assert_eq!(usable_size(p), good_size(n), "n={n}");
        } else {
            assert_eq!(usable_size(p), n.max(1), "n={n}");
        }
        fill(p, n, 0xab);
        v.push((p, n));
    }
    for (p, n) in v {
        check(p, n, 0xab);
        free(p);
    }
}

#[test]
fn realloc_keeps_contents() {
    let mut p = malloc(10);
    fill(p, 10, 7);
    let mut n = 10;
    for m in [
        20,
        300,
        5000,
        40000,
        300_000,
        3 << 20,
        6 << 20,
        20 << 20,
        100,
        0,
    ] {
        let q = realloc(p, m);
        assert!(!q.is_null());
        check(q, n.min(m), 7);
        fill(q, m, 7);
        p = q;
        n = m;
    }
    free(p);
}

#[test]
fn huge_grows_in_place() {
    let p = malloc(5 << 20);
    let q = realloc(p, 6 << 20);
    let r = realloc(q, 7 << 20);
    assert_eq!(q, r);
    free(r);
}

#[test]
fn memalign_alignments() {
    for shift in 3..24 {
        let a = 1usize << shift;
        for &n in &[1usize, 100, 5000, 70000] {
            let p = memalign(a, n);
            assert!(!p.is_null());
            assert_eq!(p.addr() % a, 0, "align {a} size {n}");
            assert!(usable_size(p) >= n);
            fill(p, n, 1);
            free(p);
        }
    }
    assert!(memalign(3 << 4, 10).is_null());
}

#[test]
fn calloc_zeroes() {
    for _ in 0..3 {
        let p = malloc(1000);
        fill(p, 1000, 0xff);
        free(p);
        let q = calloc(10, 100);
        check(q, 1000, 0);
        free(q);
    }
    assert!(calloc(usize::MAX / 2, 3).is_null());
    assert!(malloc(usize::MAX).is_null());
    assert!(malloc(isize::MAX as usize + 1).is_null());
}

#[test]
#[should_panic(expected = "double free")]
fn double_free_small() {
    let p = malloc(64);
    free(p);
    free(p);
}

#[test]
#[should_panic(expected = "double free")]
fn double_free_large() {
    let p = malloc(100_000);
    free(p);
    free(p);
}

#[test]
#[should_panic(expected = "invalid free")]
fn interior_free() {
    let p = malloc(64);
    free(p.wrapping_add(16));
}

#[test]
#[should_panic(expected = "invalid free")]
fn huge_interior_free() {
    let p = malloc(8 << 20);
    free(p.wrapping_add(4096));
}

#[test]
fn arenas() {
    let id = arena_create(&ArenaParams {
        max_dirty: 0,
        inc_override: 0,
        dec_override: 0,
        flags: 0,
        is_js_malloc: 0,
    });
    assert_ne!(id, 0);
    let a = arena_from_id(id);
    let p = alloc_in(Some(a), 100);
    let q = alloc_in(Some(a), 100_000);
    let p2 = realloc_in(Some(a), p, 200);
    free_checked(p2, Some(a.idx()));
    free(q);
    arena_dispose(id);
}

#[test]
#[should_panic(expected = "arena mismatch")]
fn arena_mismatch() {
    let id = arena_create(&ArenaParams {
        max_dirty: 0,
        inc_override: 0,
        dec_override: 0,
        flags: 0,
        is_js_malloc: 0,
    });
    let a = arena_from_id(id);
    let p = malloc(100);
    free_checked(p, Some(a.idx()));
}

#[test]
fn threads() {
    let hs: Vec<_> = (0..8)
        .map(|t| {
            std::thread::spawn(move || {
                let mut v: Vec<(usize, usize)> = Vec::new();
                let mut x = 12345u64 + t;
                for i in 0..200_000 {
                    x ^= x << 13;
                    x ^= x >> 7;
                    x ^= x << 17;
                    if v.len() > 500 || (x & 1 == 0 && !v.is_empty()) {
                        let (p, n) = v.swap_remove((x as usize >> 3) % v.len());
                        check(p as *const u8, n.min(8), (n & 0xff) as u8);
                        free(p as *mut u8);
                    } else {
                        let n = if i % 100 == 0 {
                            (x as usize >> 8) % 200_000
                        } else {
                            (x as usize >> 8) % 600
                        };
                        let p = malloc(n);
                        fill(p, n.min(8), (n & 0xff) as u8);
                        v.push((p as usize, n));
                    }
                }
                v
            })
        })
        .collect();
    // Free everything on the main thread: cross-thread frees.
    for h in hs {
        for (p, _) in h.join().unwrap() {
            free(p as *mut u8);
        }
    }
    let mut s = AimStats::default();
    stats(&mut s, None);
    assert!(s.mapped >= s.allocated + s.bin_unused + s.pages_dirty + s.pages_fresh + s.bookkeeping);
}

#[test]
fn purge_and_stats() {
    let ps: Vec<_> = (0..2000).map(|_| malloc(3000)).collect();
    for p in ps {
        free(p);
    }
    purge_all();
    let mut s = AimStats::default();
    let mut bins = vec![AimBinStats::default(); NUM_BINS];
    stats(&mut s, Some(&mut bins));
    assert!(s.pages_madvised > 0);
    assert!(stats_lite() > 0 || s.allocated == 0);
    let info = ptr_info(malloc(100));
    assert_eq!(info.tag, 1);
    assert_eq!(info.size, 112);
}

#[test]
fn ptr_info_interior() {
    let p = malloc(100_000);
    let info = ptr_info(p.wrapping_add(50_000));
    assert_eq!(info.tag, 1);
    assert_eq!(info.addr, p.addr());
    let q = malloc(1000);
    let info = ptr_info(q.wrapping_add(999));
    assert_eq!(info.tag, 1);
    assert_eq!(info.addr, q.addr());
    free(p);
    free(q);
}

#[cfg(feature = "secure")]
mod secure {
    use super::*;

    #[test]
    #[should_panic(expected = "heap overflow")]
    fn overflow_one_byte() {
        let p = malloc(64);
        unsafe { *p.add(64) = 0 };
        free(p);
    }

    #[test]
    #[should_panic(expected = "heap overflow")]
    fn overflow_into_canary() {
        let p = malloc(100);
        unsafe { core::ptr::write_bytes(p.add(100), 0, 12) };
        free(p);
    }

    #[test]
    fn poison_and_quarantine() {
        let p = malloc(48);
        fill(p, 48, 1);
        free(p);
        check(p, 48, 0xe5);
        let v: Vec<_> = (0..100).map(|_| malloc(48)).collect();
        assert!(!v.contains(&p));
        for q in v {
            free(q);
        }
    }

    #[test]
    fn zero_size_is_usable() {
        let p = malloc(0);
        assert_eq!(usable_size(p), 1);
        free(p);
    }

    #[test]
    fn realloc_shrink_reseals() {
        let p = malloc(100);
        fill(p, 100, 3);
        let q = realloc(p, 90);
        assert_eq!(p, q);
        assert_eq!(usable_size(q), 90);
        check(q, 90, 3);
        free(q);
    }

    #[test]
    #[should_panic(expected = "invalid free")]
    fn large_slot_base_free() {
        let p = malloc(100_000);
        free(p.wrapping_sub(16));
    }
}

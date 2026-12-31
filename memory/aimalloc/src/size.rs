/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Size classes. Slab classes live in spans; large classes each get a
//! mapping of their own; anything above LARGE_MAX is huge.

#![forbid(unsafe_code)]

pub const PAGE_SHIFT: u32 = 14;
pub const PAGE: usize = 1 << PAGE_SHIFT;
pub const SPAN_SHIFT: u32 = 18;
pub const SPAN: usize = 1 << SPAN_SHIFT;
pub const SPAN_PAGES: usize = SPAN / PAGE;
pub const SPAN_DATA_PAGES: usize = SPAN_PAGES - 1;
pub const SPAN_DATA: usize = SPAN_DATA_PAGES * PAGE;

pub const NSLAB: usize = 52;
pub const NLARGE: usize = 26;
pub const NCLASSES: usize = NSLAB + NLARGE;
pub const SLAB_MAX: usize = 32 * 1024;
pub const LARGE_MAX: usize = 4 * 1024 * 1024;
/// Classes up to this size are kept in thread caches.
pub const CACHE_MAX: usize = 4096;
pub const RECIP_SHIFT: u32 = 40;

const fn build_sizes() -> [usize; 256] {
    let mut t = [0usize; 256];
    let mut i = 0;
    while i < 16 {
        t[i] = (i + 1) * 16;
        i += 1;
    }
    // 8 per doubling from 256 to 1024.
    let mut base = 256;
    while base < 1024 {
        let mut k = 1;
        while k <= 8 {
            t[i] = base + k * (base / 8);
            i += 1;
            k += 1;
        }
        base *= 2;
    }
    // 4 per doubling from 1 KiB to 32 KiB.
    while base < SLAB_MAX {
        let mut k = 1;
        while k <= 4 {
            t[i] = base + k * (base / 4);
            i += 1;
            k += 1;
        }
        base *= 2;
    }
    // Large: page-rounded, 48K and 64K, then 4 per doubling.
    t[i] = 48 * 1024;
    t[i + 1] = 64 * 1024;
    i += 2;
    base = 64 * 1024;
    while base < LARGE_MAX {
        let mut k = 1;
        while k <= 4 {
            t[i] = base + k * (base / 4);
            i += 1;
            k += 1;
        }
        base *= 2;
    }
    assert!(i == NCLASSES);
    t
}

pub static SIZES: [usize; 256] = build_sizes();

const fn build_nslots() -> [u32; 256] {
    let mut t = [0u32; 256];
    let mut i = 0;
    while i < NSLAB {
        t[i] = (SPAN_DATA / SIZES[i]) as u32;
        i += 1;
    }
    t
}

pub static NSLOTS: [u32; 256] = build_nslots();

const fn build_recip() -> [u64; 256] {
    let mut t = [0u64; 256];
    let mut i = 0;
    while i < NSLAB {
        t[i] = (1u64 << RECIP_SHIFT).div_ceil(SIZES[i] as u64);
        i += 1;
    }
    t
}

pub static RECIP: [u64; 256] = build_recip();

/// Largest power of two dividing the slot addresses of a class.
const fn build_align() -> [usize; 256] {
    let mut t = [0usize; 256];
    let mut i = 0;
    while i < NCLASSES {
        let s = SIZES[i];
        t[i] = if i < NSLAB {
            1 << s.trailing_zeros()
        } else {
            let p = 1usize << (usize::BITS - 1 - s.leading_zeros());
            if p > LARGE_MAX {
                LARGE_MAX
            } else {
                p
            }
        };
        i += 1;
    }
    t
}

pub static ALIGN: [usize; 256] = build_align();

const fn build_small_lookup() -> [u8; 65] {
    let mut t = [0u8; 65];
    let mut i = 0;
    let mut c = 0;
    while i <= 64 {
        let n = if i == 0 { 1 } else { i * 16 };
        while SIZES[c] < n {
            c += 1;
        }
        t[i] = c as u8;
        i += 1;
    }
    t
}

static SMALL_LOOKUP: [u8; 65] = build_small_lookup();

const fn build_cache_cap() -> [u16; 256] {
    let mut t = [0u16; 256];
    let mut i = 0;
    while i < NSLAB && SIZES[i] <= CACHE_MAX {
        let mut c = 4 * CACHE_MAX / SIZES[i];
        if c > 256 {
            c = 256;
        }
        if c < 2 {
            c = 2;
        }
        t[i] = c as u16;
        i += 1;
    }
    t
}

/// Most slots a magazine of each class may hold; 0 for uncached classes.
pub static CACHE_CAP: [u16; 256] = build_cache_cap();

const fn count_cached() -> usize {
    let mut i = 0;
    while SIZES[i] <= CACHE_MAX {
        i += 1;
    }
    i
}

pub const NCACHED: usize = count_cached();

const fn total_cache_cap() -> usize {
    let mut i = 0;
    let mut s = 0;
    while i < NCACHED {
        s += CACHE_CAP[i] as usize;
        i += 1;
    }
    s
}

pub const CACHE_SLOTS: usize = total_cache_cap();

const fn build_mag_start() -> [u16; NCACHED] {
    let mut t = [0u16; NCACHED];
    let mut i = 1;
    while i < NCACHED {
        t[i] = t[i - 1] + CACHE_CAP[i - 1];
        i += 1;
    }
    t
}

/// Where each class's magazine starts in a cache's entry array.
pub static MAG_START: [u16; NCACHED] = build_mag_start();

const _: () = {
    let mut i = 1;
    while i < NCLASSES {
        assert!(SIZES[i] > SIZES[i - 1]);
        assert!(SIZES[i] % 16 == 0);
        if i >= NSLAB {
            assert!(SIZES[i] % PAGE == 0);
        }
        i += 1;
    }
    assert!(SIZES[NSLAB - 1] == SLAB_MAX);
    assert!(SIZES[NCLASSES - 1] == LARGE_MAX);
    assert!(NCLASSES < 256);
};

/// Size class of a non-zero request of at most LARGE_MAX bytes.
#[inline(always)]
pub fn class_of(n: usize) -> usize {
    if n <= 1024 {
        return SMALL_LOOKUP[(n + 15) >> 4] as usize;
    }
    class_of_above_1k(n)
}

#[inline(always)]
fn class_of_above_1k(n: usize) -> usize {
    let m = n - 1;
    let lg = (usize::BITS - 1 - m.leading_zeros()) as usize;
    let within = (m >> (lg - 2)) & 3;
    if lg < 15 {
        32 + 4 * (lg - 10) + within
    } else if lg == 15 {
        if n <= 48 * 1024 {
            NSLAB
        } else {
            NSLAB + 1
        }
    } else {
        NSLAB + 2 + 4 * (lg - 16) + within
    }
}

/// Class with size >= n whose slots are aligned to `align`, or None if only
/// a huge allocation can do it.
pub fn class_for_aligned(n: usize, align: usize) -> Option<usize> {
    if n > LARGE_MAX {
        return None;
    }
    let mut c = class_of(n.max(1));
    while c < NCLASSES {
        if ALIGN[c] >= align {
            return Some(c);
        }
        c += 1;
    }
    None
}

#[inline(always)]
pub fn is_slab(c: usize) -> bool {
    c < NSLAB
}

pub fn page_round(n: usize) -> Option<usize> {
    n.checked_add(PAGE - 1).map(|v| v & !(PAGE - 1))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lookup_matches_linear_search() {
        for n in 1..=LARGE_MAX {
            let mut c = 0;
            while SIZES[c] < n {
                c += 1;
            }
            assert_eq!(class_of(n), c, "n={n}");
        }
    }

    #[test]
    fn reciprocal_is_exact() {
        for c in 0..NSLAB {
            let size = SIZES[c] as u64;
            for so in 0..(SPAN as u64) {
                let idx = (so * RECIP[c]) >> RECIP_SHIFT;
                assert_eq!(idx, so / size, "class {c} offset {so}");
            }
        }
    }

    #[test]
    fn aligned_classes() {
        assert_eq!(SIZES[class_for_aligned(100, 4096).unwrap()], 4096);
        assert_eq!(SIZES[class_for_aligned(16, 64).unwrap()], 64);
        assert_eq!(SIZES[class_for_aligned(10, 65536).unwrap()], 64 * 1024);
        assert_eq!(SIZES[class_for_aligned(3 << 20, 2 << 20).unwrap()], 3 << 20);
        assert!(class_for_aligned(5 << 20, 16).is_none());
        assert_eq!(SIZES[class_for_aligned(100, 1 << 22).unwrap()], LARGE_MAX);
    }
}

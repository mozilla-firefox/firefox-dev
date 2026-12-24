/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! The address-space layout and every mmap/madvise call.
//!
//! One PROT_NONE reservation holds, in order: a gap, the metadata range
//! (mapped read-write once), a gap, then the heap: the small range (spans),
//! the large range (one mapping per large slot) and the huge range. Every
//! span, large slot, guard and huge block is a fresh MAP_FIXED mapping, so
//! that each map entry has its own VM object.

use crate::size::{LARGE_MAX, PAGE};
use crate::sys;
use core::ffi::c_void;
use core::sync::atomic::{AtomicPtr, AtomicUsize, Ordering};

pub const GIB: usize = 1 << 30;
pub const SMALL_SIZE: usize = 64 * GIB;
pub const LARGE_SIZE: usize = 64 * GIB;
pub const HUGE_SIZE: usize = 128 * GIB;
pub const HEAP_SIZE: usize = SMALL_SIZE + LARGE_SIZE + HUGE_SIZE;
pub const LARGE_OFFSET: usize = SMALL_SIZE;
pub const HUGE_OFFSET: usize = SMALL_SIZE + LARGE_SIZE;
pub const META_SIZE: usize = 8 * GIB;
const GAP: usize = 64 << 20;
const TOTAL: usize = GAP + META_SIZE + GAP + HEAP_SIZE + LARGE_MAX;

/// Until init, a base that no pointer is above, so the range checks fail.
const NO_BASE: usize = usize::MAX - HEAP_SIZE + 1;

static HEAP_BASE: AtomicUsize = AtomicUsize::new(NO_BASE);
static HEAP_PTR: AtomicPtr<u8> = AtomicPtr::new(core::ptr::null_mut());
static META_PTR: AtomicPtr<u8> = AtomicPtr::new(core::ptr::null_mut());

#[inline(always)]
pub fn heap_base() -> usize {
    HEAP_BASE.load(Ordering::Relaxed)
}

/// A pointer into the heap with the reservation's provenance.
#[inline(always)]
pub fn heap_ptr(addr: usize) -> *mut u8 {
    HEAP_PTR.load(Ordering::Relaxed).with_addr(addr)
}

#[inline(always)]
pub fn meta_ptr() -> *mut u8 {
    META_PTR.load(Ordering::Relaxed)
}

fn random_hint() -> usize {
    let mut r = 0u64;
    // SAFETY: writes 8 bytes into r.
    unsafe { sys::getentropy((&raw mut r).cast(), 8) };
    // Somewhere in [1 TiB, 33 TiB), 4 MiB aligned.
    ((1usize << 40) + (r as usize % (32usize << 40))) & !(LARGE_MAX - 1)
}

/// Reserves everything. Returns false if the address space isn't available.
pub fn init() -> bool {
    // SAFETY: no arguments.
    let ps = unsafe { sys::sysconf(sys::SC_PAGESIZE) };
    crate::crash::release_assert(ps as usize == PAGE, c"aimalloc: unexpected page size");
    let hint = random_hint();
    // SAFETY: a fresh anonymous PROT_NONE reservation.
    let mut p = unsafe {
        sys::mmap(
            core::ptr::with_exposed_provenance_mut(hint),
            TOTAL,
            sys::PROT_NONE,
            sys::MAP_PRIVATE | sys::MAP_ANON,
            -1,
            0,
        )
    };
    if sys::map_failed(p) {
        // SAFETY: as above, anywhere.
        p = unsafe {
            sys::mmap(
                core::ptr::null_mut(),
                TOTAL,
                sys::PROT_NONE,
                sys::MAP_PRIVATE | sys::MAP_ANON,
                -1,
                0,
            )
        };
        if sys::map_failed(p) {
            return false;
        }
    }
    let p = p.cast::<u8>();
    let meta = p.wrapping_add(GAP);
    if !map_fixed(meta.cast(), META_SIZE, true) {
        return false;
    }
    let heap_addr = (meta.addr() + META_SIZE + GAP + LARGE_MAX - 1) & !(LARGE_MAX - 1);
    META_PTR.store(meta, Ordering::Relaxed);
    HEAP_PTR.store(p.with_addr(heap_addr), Ordering::Relaxed);
    HEAP_BASE.store(heap_addr, Ordering::Relaxed);
    true
}

fn map_fixed(p: *mut c_void, len: usize, rw: bool) -> bool {
    let prot = if rw {
        sys::PROT_READ | sys::PROT_WRITE
    } else {
        sys::PROT_NONE
    };
    // SAFETY: p..p+len is inside our reservation, owned by the caller.
    let r = unsafe {
        sys::mmap(
            p,
            len,
            prot,
            sys::MAP_PRIVATE | sys::MAP_ANON | sys::MAP_FIXED,
            -1,
            0,
        )
    };
    !sys::map_failed(r)
}

/// Fresh read-write pages at a heap address.
pub fn map_rw(addr: usize, len: usize) -> bool {
    map_fixed(heap_ptr(addr).cast(), len, true)
}

/// Fresh inaccessible pages at a heap address: guards and released blocks.
pub fn map_none(addr: usize, len: usize) -> bool {
    map_fixed(heap_ptr(addr).cast(), len, false)
}

/// Gives pages back: they leave phys_footprint at once.
pub fn purge(addr: usize, len: usize) {
    // SAFETY: the caller owns these heap pages and no one uses them.
    unsafe { sys::madvise(heap_ptr(addr).cast(), len, sys::MADV_FREE_REUSABLE) };
}

/// Takes purged pages back before reuse.
pub fn reuse(addr: usize, len: usize) {
    // SAFETY: the caller owns these heap pages.
    unsafe { sys::madvise(heap_ptr(addr).cast(), len, sys::MADV_FREE_REUSE) };
}

pub fn protect(addr: usize, len: usize, rw: bool) {
    let prot = if rw {
        sys::PROT_READ | sys::PROT_WRITE
    } else {
        sys::PROT_NONE
    };
    // SAFETY: the caller owns this whole map entry.
    unsafe { sys::mprotect(heap_ptr(addr).cast(), len, prot) };
}

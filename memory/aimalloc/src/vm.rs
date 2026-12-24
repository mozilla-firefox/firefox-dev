/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! The address-space layout and every call that maps or purges memory.
//!
//! One inaccessible reservation holds, in order: a gap, the metadata range,
//! a gap, then the heap: the small range (spans), the large range (one
//! mapping per large slot) and the huge range. Every span, large slot, guard
//! and huge block is mapped (committed) on its own; on macOS that gives each
//! map entry its own VM object.

use crate::size::{LARGE_MAX, PAGE};
use crate::sys;
use core::sync::atomic::{AtomicPtr, AtomicUsize, Ordering};

pub const GIB: usize = 1 << 30;
#[cfg(not(target_os = "android"))]
const SCALE: usize = 4;
// Some Android kernels give processes 39 bits of address space.
#[cfg(target_os = "android")]
const SCALE: usize = 1;
pub const SMALL_SIZE: usize = 16 * GIB * SCALE;
pub const LARGE_SIZE: usize = 16 * GIB * SCALE;
pub const HUGE_SIZE: usize = 32 * GIB * SCALE;
pub const HEAP_SIZE: usize = SMALL_SIZE + LARGE_SIZE + HUGE_SIZE;
pub const LARGE_OFFSET: usize = SMALL_SIZE;
pub const HUGE_OFFSET: usize = SMALL_SIZE + LARGE_SIZE;
pub const META_SIZE: usize = 2 * GIB * SCALE;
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
    sys::random((&raw mut r).cast(), 8);
    // Somewhere in [1 TiB, 33 TiB), 4 MiB aligned. The OS ignores a hint
    // outside the process's address space.
    ((1usize << 40) + (r as usize % (32usize << 40))) & !(LARGE_MAX - 1)
}

/// Reserves everything and makes the fixed metadata usable. Returns false if
/// the address space isn't available.
pub fn init() -> bool {
    let ps = sys::page_size();
    crate::crash::release_assert(
        ps.is_power_of_two() && ps <= PAGE,
        c"aimalloc: system page size above 16 KiB",
    );
    let mut p = sys::reserve(random_hint(), TOTAL);
    if p.is_null() {
        p = sys::reserve(0, TOTAL);
        if p.is_null() {
            return false;
        }
    }
    let meta = p.wrapping_add(GAP);
    // SAFETY: inside the fresh reservation.
    if !unsafe { sys::map_meta(meta, META_SIZE) } {
        return false;
    }
    let heap_addr = (meta.addr() + META_SIZE + GAP + LARGE_MAX - 1) & !(LARGE_MAX - 1);
    META_PTR.store(meta, Ordering::Relaxed);
    HEAP_PTR.store(p.with_addr(heap_addr), Ordering::Relaxed);
    HEAP_BASE.store(heap_addr, Ordering::Relaxed);
    meta_commit(0, crate::meta::FIXED_EAGER)
}

/// Makes metadata bytes [off, off + len) usable (only Windows commits
/// metadata lazily). Idempotent.
pub fn meta_commit(off: usize, len: usize) -> bool {
    const CHUNK: usize = 64 * 1024;
    let start = off & !(CHUNK - 1);
    let end = (off + len).next_multiple_of(CHUNK).min(META_SIZE);
    sys::meta_commit(meta_ptr().wrapping_add(start), end - start)
}

/// Fresh read-write pages at a heap address.
pub fn map_rw(addr: usize, len: usize) -> bool {
    // SAFETY: the callers own these heap pages.
    unsafe { sys::commit(heap_ptr(addr), len) }
}

/// Fresh inaccessible pages at a heap address: guards and released blocks.
pub fn map_none(addr: usize, len: usize) -> bool {
    // SAFETY: the callers own these heap pages.
    unsafe { sys::decommit(heap_ptr(addr), len) }
}

/// Gives free pages back to the OS.
pub fn purge(addr: usize, len: usize) {
    // SAFETY: the caller owns these heap pages and no one uses them.
    unsafe { sys::purge(heap_ptr(addr), len) }
}

/// Takes purged pages back before reuse.
pub fn reuse(addr: usize, len: usize) {
    // SAFETY: the caller owns these heap pages.
    unsafe { sys::reuse(heap_ptr(addr), len) }
}

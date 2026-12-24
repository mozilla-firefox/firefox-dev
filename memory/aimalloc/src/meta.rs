/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Immortal metadata. The metadata range is mapped read-write and zeroed at
//! init and never unmapped, so records handed out here are `&'static` and
//! start as all-zero bytes. Only types for which all-zero bytes are a valid
//! value (`Zeroable`) may be placed here.

use crate::sync::Lock;
use crate::vm;
use core::sync::atomic::{AtomicUsize, Ordering};

/// # Safety
/// All-zero bytes must be a valid value of the type.
pub unsafe trait Zeroable {}

// SAFETY: integers, atomics and locks of zeroable data are zeroable.
unsafe impl Zeroable for u8 {}
// SAFETY: as above.
unsafe impl Zeroable for u64 {}
// SAFETY: as above.
unsafe impl<T: Zeroable> Zeroable for Lock<T> {}
// SAFETY: as above.
unsafe impl<T: Zeroable, const N: usize> Zeroable for [T; N] {}

/// The fixed part of the metadata range.
pub fn fixed() -> &'static crate::Fixed {
    // SAFETY: init mapped the metadata range before any caller can get here,
    // and Fixed is Zeroable.
    unsafe { &*vm::meta_ptr().cast::<crate::Fixed>() }
}

/// Bytes of Fixed usable from init.
pub const FIXED_EAGER: usize = core::mem::offset_of!(crate::Fixed, large_pages);
const BUMP_START: usize = size_of::<crate::Fixed>().next_multiple_of(1 << 20);
const _: () = assert!(BUMP_START < vm::META_SIZE / 2);

static BUMP: Lock<usize> = Lock::new(0);
static USED: AtomicUsize = AtomicUsize::new(0);

/// A zeroed, never freed record of `size` bytes, 64-byte aligned.
pub fn alloc_raw(size: usize) -> *mut u8 {
    let mut b = BUMP.lock();
    let off = BUMP_START + *b;
    let size = size.next_multiple_of(64);
    crate::crash::release_assert(
        off + size <= vm::META_SIZE && vm::meta_commit(off, size),
        c"aimalloc: metadata exhausted",
    );
    *b += size;
    USED.fetch_add(size, Ordering::Relaxed);
    vm::meta_ptr().wrapping_add(off)
}

pub fn alloc<T: Zeroable>() -> &'static T {
    const { assert!(align_of::<T>() <= 64) };
    // SAFETY: fresh zeroed immortal memory, and T is Zeroable.
    unsafe { &*alloc_raw(size_of::<T>()).cast::<T>() }
}

/// Bytes handed out by the bump allocator.
pub fn used() -> usize {
    USED.load(Ordering::Relaxed)
}

pub fn lock_for_fork() {
    BUMP.force_lock();
}

pub fn unlock_after_fork(child: bool) {
    if child {
        BUMP.reinit_in_child();
    } else {
        BUMP.force_unlock();
    }
}

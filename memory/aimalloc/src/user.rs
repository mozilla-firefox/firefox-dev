/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! The secure profile's writes into user memory: poison, and the trailing
//! canary. A slab slot of size S holding n bytes is laid out as
//! [n user bytes][S - 8 - n pad bytes][8-byte canary]. The canary is a keyed
//! hash of the slot address with the pad length in bits 48..63; its top bit
//! is set, so it never looks like a heap pointer.

use core::sync::atomic::{AtomicU64, Ordering::Relaxed};

pub const SECURE: bool = cfg!(feature = "secure");
/// Bytes a slab slot reserves after the user's bytes.
pub const CANARY: usize = if SECURE { 8 } else { 0 };
const POISON: u8 = 0xe5;
const PAD: u8 = 0xcb;
const SLACK_BITS: u32 = 15;

static KEY: AtomicU64 = AtomicU64::new(0);

pub fn init() {
    let mut k = 0u64;
    // SAFETY: writes 8 bytes into k.
    unsafe { crate::sys::getentropy((&raw mut k).cast(), 8) };
    KEY.store(k | 1, Relaxed);
}

#[inline(always)]
fn hash(addr: usize) -> u64 {
    let mut h = (addr as u64 ^ KEY.load(Relaxed)).wrapping_mul(0x9e37_79b9_7f4a_7c15);
    h ^= h >> 29;
    h = h.wrapping_mul(0xbf58_476d_1ce4_e5b9);
    h ^= h >> 32;
    (h & ((1 << 48) - 1)) | (1 << 63)
}

/// Fills a freed block with the poison byte.
///
/// # Safety
/// `p` must be a block of at least `len` bytes that nothing else uses.
#[inline(always)]
pub unsafe fn poison(p: *mut u8, len: usize) {
    // SAFETY: per the caller.
    unsafe { core::ptr::write_bytes(p, POISON, len) }
}

/// Writes the pad and canary of a slot of size `size` holding `n` bytes.
///
/// # Safety
/// `p` must be a slot of `size` bytes owned by the caller, `n + CANARY <= size`.
#[inline(always)]
pub unsafe fn seal(p: *mut u8, size: usize, n: usize) {
    let end = size - CANARY;
    let slack = end - n;
    // SAFETY: per the caller, [p, p + size) is ours.
    unsafe {
        core::ptr::write_bytes(p.add(n), PAD, slack);
        p.add(end)
            .cast::<u64>()
            .write_unaligned(hash(p.addr()) ^ ((slack as u64) << 48));
    }
}

/// The byte count a sealed slot holds, or None if its pad or canary was
/// overwritten.
///
/// # Safety
/// `p` must be a sealed slot of `size` bytes.
#[inline(always)]
pub unsafe fn sealed_len(p: *const u8, size: usize) -> Option<usize> {
    let end = size - CANARY;
    // SAFETY: per the caller.
    let c = unsafe { p.add(end).cast::<u64>().read_unaligned() };
    let x = c ^ hash(p.addr());
    let slack = (x >> 48) as usize;
    if x & ((1 << 48) - 1) != 0 || slack >> SLACK_BITS != 0 || slack > end {
        return None;
    }
    let n = end - slack;
    // The canary sits at an 8-aligned offset (slots are 16-aligned and their
    // sizes multiples of 16), so the pad ends 8-aligned.
    let head = (n.next_multiple_of(8) - n).min(slack);
    // SAFETY: per the caller; [n, end) is inside the slot.
    unsafe {
        for i in n..n + head {
            if *p.add(i) != PAD {
                return None;
            }
        }
        let words = p.add(n + head).cast::<u64>();
        for i in 0..(slack - head) / 8 {
            if words.add(i).read() != u64::from_ne_bytes([PAD; 8]) {
                return None;
            }
        }
    }
    Some(n)
}

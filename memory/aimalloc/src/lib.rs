/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! aimalloc: a size-class slab allocator for Firefox's mozglue, built with
//! --enable-alt-allocator=aimalloc. Slab classes live in 256 KiB spans bound
//! to one (arena, class) with out-of-line metadata; larger blocks get
//! mappings of their own. no_std, no alloc: it never calls back into a Rust
//! allocator.

#![cfg_attr(not(test), no_std)]
#![allow(clippy::missing_safety_doc)]
#![cfg_attr(test, allow(dead_code))]

mod alloc;
mod arena;
mod crash;
#[cfg(feature = "gecko")]
mod exports;
mod huge;
mod large;
mod meta;
mod size;
mod span;
mod stats;
mod sync;
mod sys;
mod tcache;
mod user;
mod vm;

pub use alloc::*;
pub use stats::*;

use core::sync::atomic::{AtomicPtr, AtomicU32, AtomicU64};

/// The fixed part of the metadata range, at its start. Everything before
/// `large_pages` is usable from init; the large page table and records are
/// committed as the large range grows (see vm::meta_commit).
#[repr(C)]
pub struct Fixed {
    span_table: [AtomicU64; span::NSPANS],
    next_span: sync::Lock<usize>,
    large_range: sync::Lock<large::LargeRange>,
    huge: sync::Lock<huge::HugeState>,
    caches: [AtomicPtr<tcache::Cache>; tcache::MAX_CACHES],
    large_pages: [AtomicU32; large::NPAGES],
    large_records: [large::Record; large::MAX_LARGE],
}

fn random_u32() -> u32 {
    let mut r = 0u32;
    sys::random((&raw mut r).cast(), 4);
    r
}

#[cfg(test)]
mod tests;

#[cfg(feature = "gecko")]
unsafe extern "C" {
    fn aim_foreign_free(p: *mut u8);
    fn aim_foreign_realloc(p: *mut u8, n: usize, arena: u64) -> *mut u8;
}

#[cfg(feature = "gecko")]
fn foreign_free(p: *mut u8) {
    // SAFETY: the glue forwards to the zone that owns p, or crashes.
    unsafe { aim_foreign_free(p) }
}

#[cfg(feature = "gecko")]
fn foreign_realloc(p: *mut u8, n: usize, a: Option<&'static arena::Arena>) -> *mut u8 {
    let id = match a {
        Some(a) if a.idx() != 0 => {
            a.idx() as u64 | ((a.tag.load(core::sync::atomic::Ordering::Relaxed) as u64) << 16)
        }
        _ => 0,
    };
    // SAFETY: as above; the glue allocates the new block through us.
    unsafe { aim_foreign_realloc(p, n, id) }
}

#[cfg(not(feature = "gecko"))]
fn foreign_free(_: *mut u8) {
    crash::crash(c"aimalloc: foreign pointer")
}

#[cfg(not(feature = "gecko"))]
fn foreign_realloc(_: *mut u8, _: usize, _: Option<&'static arena::Arena>) -> *mut u8 {
    crash::crash(c"aimalloc: foreign pointer")
}

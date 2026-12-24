/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Spans and their out-of-line metadata.
//!
//! A span is SPAN bytes of the small range: SPAN_DATA_PAGES data pages and a
//! guard page, bound for life to one (arena, class). Its slots tile the data
//! pages from the span base. The span table maps a span index to its class,
//! arena and metadata record, which holds two bitmaps: `live` (atomic, set
//! while the user holds the slot) and `avail` (under the bin lock, set while
//! the slot sits free in the span), plus per-page counts of slots out of the
//! span.

use crate::meta;
use crate::size::*;
use crate::vm;
use core::cell::UnsafeCell;
use core::sync::atomic::{AtomicU64, Ordering};

pub const NSPANS: usize = vm::SMALL_SIZE >> SPAN_SHIFT;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
#[repr(u8)]
pub enum PageState {
    Untouched = 0,
    Active,
    Dirty,
    Purged,
}

#[derive(Clone, Copy)]
#[repr(C)]
pub struct PageRec {
    /// Slots overlapping the page that are out of the span (live or cached).
    pub count: u16,
    pub state: PageState,
}

/// Span state guarded by its bin's lock.
#[repr(C)]
pub struct SpanLocked {
    /// Neighbours in the bin's list of spans with free slots, as span
    /// index + 1, 0 for none. The list is kept in address order.
    pub prev: u32,
    pub next: u32,
    pub nfree: u32,
    /// No avail word below this one has a bit set.
    pub first_word: u32,
    pub in_list: bool,
    pub ndirty: u8,
    pub pages: [PageRec; SPAN_DATA_PAGES],
}

const HEADER: usize = size_of::<SpanLocked>().next_multiple_of(64);

#[repr(C, align(64))]
pub struct SpanMeta {
    locked: UnsafeCell<SpanLocked>,
}

// SAFETY: `locked` is only reached through `locked()` by bin lock holders;
// the bitmaps that follow are atomics or also bin-lock-protected.
unsafe impl Sync for SpanMeta {}

pub const fn words(c: usize) -> usize {
    (NSLOTS[c] as usize).div_ceil(64)
}

impl SpanMeta {
    fn alloc(c: usize) -> &'static SpanMeta {
        let w = words(c);
        let p = meta::alloc_raw(HEADER + 2 * w * 8);
        // SAFETY: fresh zeroed immortal memory; all fields are zeroable
        // (PageState 0 is Untouched).
        let m = unsafe { &*p.cast::<SpanMeta>() };
        // SAFETY: nobody else knows about this record yet.
        let l = unsafe { m.locked_unchecked() };
        l.nfree = NSLOTS[c];
        let avail = m.avail_words(c);
        let n = NSLOTS[c] as usize;
        for (i, word) in avail.iter_mut().enumerate() {
            let bits = n.saturating_sub(i * 64).min(64);
            *word = if bits == 64 { !0 } else { (1u64 << bits) - 1 };
        }
        m
    }

    /// # Safety
    /// The caller holds the bin lock of this span and no other reference to
    /// its locked state.
    #[allow(clippy::mut_from_ref)]
    pub unsafe fn locked_unchecked(&self) -> &mut SpanLocked {
        // SAFETY: per the caller.
        unsafe { &mut *self.locked.get() }
    }

    pub fn locked(&self, _: &mut crate::arena::BinToken) -> &mut SpanLocked {
        // SAFETY: the token is only available inside the bin lock, and is
        // borrowed mutably for as long as the result lives.
        unsafe { self.locked_unchecked() }
    }

    #[inline(always)]
    pub fn live(&self, w: usize) -> &AtomicU64 {
        // SAFETY: the live words follow the header; w < words(class) is
        // the caller's invariant (from a validated slot index).
        unsafe {
            &*(self as *const Self)
                .cast::<u8>()
                .add(HEADER)
                .cast::<AtomicU64>()
                .add(w)
        }
    }

    #[allow(clippy::mut_from_ref)]
    fn avail_words(&self, c: usize) -> &mut [u64] {
        let w = words(c);
        // SAFETY: the avail words follow the live words. Callers hold the bin
        // lock (or own a fresh record).
        unsafe {
            core::slice::from_raw_parts_mut(
                (self as *const Self as *mut u8)
                    .add(HEADER + w * 8)
                    .cast::<u64>(),
                w,
            )
        }
    }

    pub fn avail(&self, c: usize, _: &mut crate::arena::BinToken) -> &mut [u64] {
        self.avail_words(c)
    }

    fn offset(&self) -> u32 {
        let off = (self as *const Self).addr() - vm::meta_ptr().addr();
        (off / 64) as u32
    }

    fn from_offset(off: u32) -> &'static SpanMeta {
        // SAFETY: span table entries only hold offsets of SpanMeta records,
        // which are immortal.
        unsafe { &*vm::meta_ptr().add(off as usize * 64).cast::<SpanMeta>() }
    }
}

#[derive(Clone, Copy)]
pub struct Entry(u64);

const KIND_SLAB: u64 = 1;

impl Entry {
    #[inline(always)]
    pub fn is_slab(self) -> bool {
        (self.0 >> 56) == KIND_SLAB
    }
    #[inline(always)]
    pub fn class(self) -> usize {
        ((self.0 >> 48) & 0xff) as usize
    }
    #[inline(always)]
    pub fn arena(self) -> usize {
        ((self.0 >> 32) & 0xffff) as usize
    }
    #[inline(always)]
    pub fn meta(self) -> &'static SpanMeta {
        SpanMeta::from_offset(self.0 as u32)
    }
}

#[inline(always)]
pub fn entry(span: usize) -> Entry {
    Entry(meta::fixed().span_table[span].load(Ordering::Acquire))
}

/// A validated slot start.
#[derive(Clone, Copy)]
pub struct Slot {
    pub span: usize,
    pub idx: usize,
    pub class: usize,
    pub arena: usize,
    pub meta: &'static SpanMeta,
}

impl Slot {
    #[inline(always)]
    pub fn live_word(&self) -> &'static AtomicU64 {
        self.meta.live(self.idx >> 6)
    }
    #[inline(always)]
    pub fn bit(&self) -> u64 {
        1u64 << (self.idx & 63)
    }
    #[inline(always)]
    pub fn addr(&self) -> usize {
        vm::heap_base() + (self.span << SPAN_SHIFT) + self.idx * SIZES[self.class]
    }
}

/// The slot that starts at small-range offset `off`, or None if `off` is not
/// a slot start (guard page, span tail, interior pointer, no span).
#[inline(always)]
pub fn slot_at(off: usize) -> Option<Slot> {
    let span = off >> SPAN_SHIFT;
    let e = entry(span);
    if !e.is_slab() {
        return None;
    }
    let c = e.class();
    let so = (off & (SPAN - 1)) as u64;
    let idx = ((so * RECIP[c]) >> RECIP_SHIFT) as usize;
    if idx as u64 * SIZES[c] as u64 != so || idx >= NSLOTS[c] as usize {
        return None;
    }
    Some(Slot {
        span,
        idx,
        class: c,
        arena: e.arena(),
        meta: e.meta(),
    })
}

/// The slot containing small-range offset `off`, interior pointers included.
pub fn slot_containing(off: usize) -> Option<Slot> {
    let span = off >> SPAN_SHIFT;
    let e = entry(span);
    if !e.is_slab() {
        return None;
    }
    let c = e.class();
    let so = (off & (SPAN - 1)) as u64;
    let idx = ((so * RECIP[c]) >> RECIP_SHIFT) as usize;
    if idx >= NSLOTS[c] as usize {
        return None;
    }
    Some(Slot {
        span,
        idx,
        class: c,
        arena: e.arena(),
        meta: e.meta(),
    })
}

/// Pages of a span that slot `idx` of class `c` overlaps.
#[inline(always)]
pub fn slot_pages(c: usize, idx: usize) -> (usize, usize) {
    let s = idx * SIZES[c];
    (s >> PAGE_SHIFT, (s + SIZES[c] - 1) >> PAGE_SHIFT)
}

/// Carves a new span for (arena, class). Caller holds that bin's lock.
pub fn create(arena: usize, c: usize) -> Option<usize> {
    let f = meta::fixed();
    let span = {
        let mut next = f.next_span.lock();
        if *next >= NSPANS {
            return None;
        }
        let s = *next;
        *next += 1;
        s
    };
    let base = vm::heap_base() + (span << SPAN_SHIFT);
    if !vm::map_rw(base, SPAN_DATA) || !vm::map_none(base + SPAN_DATA, PAGE) {
        return None;
    }
    let m = SpanMeta::alloc(c);
    let e = (KIND_SLAB << 56) | ((c as u64) << 48) | ((arena as u64) << 32) | m.offset() as u64;
    f.span_table[span].store(e, Ordering::Release);
    Some(span)
}

pub fn lock_for_fork() {
    meta::fixed().next_span.force_lock();
}

pub fn unlock_after_fork(child: bool) {
    if child {
        meta::fixed().next_span.reinit_in_child();
    } else {
        meta::fixed().next_span.force_unlock();
    }
}

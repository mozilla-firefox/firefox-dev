/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Large allocations (above SLAB_MAX, up to LARGE_MAX): each slot is a
//! mapping of its class size followed by a guard page, bound for life to an
//! arena and class, and never unmapped. A page table over the large range
//! maps every page of a slot to the slot's record.

use crate::arena::{Arena, OUT_BYTES, arena};
use crate::crash::crash;
use crate::meta::{Zeroable, fixed};
use crate::size::*;
use crate::user::SECURE;
use crate::vm;
use core::sync::atomic::{AtomicU8, AtomicU32, AtomicUsize, Ordering::*};

pub const MAX_LARGE: usize = vm::LARGE_SIZE / (SLAB_MAX + PAGE);
pub const NPAGES: usize = vm::LARGE_SIZE >> PAGE_SHIFT;

/// End of the carved part of the large range, whose page table entries
/// and records are usable.
static TOP: AtomicUsize = AtomicUsize::new(0);

const LIVE: u8 = 1;
const DIRTY: u8 = 2;
const PURGED: u8 = 3;

#[repr(C)]
pub struct Record {
    /// The slot's first byte.
    pub base: AtomicUsize,
    /// The live block's first byte: `base`, or in the secure profile the
    /// block end-aligned to the guard.
    pub start: AtomicUsize,
    pub arena: AtomicU32,
    pub class: AtomicU8,
    pub state: AtomicU8,
    prev: AtomicU32,
    next: AtomicU32,
}

/// Free slots of an arena, per large class, newest at the head; record
/// index + 1, 0 for none.
#[repr(C)]
pub struct LargeLists {
    head: [u32; NLARGE],
    tail: [u32; NLARGE],
    len: [u32; NLARGE],
}

/// Secure profile: free slots a class keeps (inaccessible) before reusing
/// the oldest.
const QUARANTINE: u32 = 16;

#[repr(C)]
pub struct LargeRange {
    bump: usize,
    pub nrecords: usize,
}

// SAFETY: atomics and integers.
unsafe impl Zeroable for Record {}
// SAFETY: integers.
unsafe impl Zeroable for LargeLists {}
// SAFETY: integers.
unsafe impl Zeroable for LargeRange {}

fn rec(id: u32) -> &'static Record {
    &fixed().large_records[(id - 1) as usize]
}

fn npages(c: usize) -> usize {
    SIZES[c] / PAGE
}

fn unlink(l: &mut LargeLists, k: usize, id: u32) {
    let r = rec(id);
    l.len[k] -= 1;
    let (p, n) = (r.prev.load(Relaxed), r.next.load(Relaxed));
    if p == 0 {
        l.head[k] = n;
    } else {
        rec(p).next.store(n, Relaxed);
    }
    if n == 0 {
        l.tail[k] = p;
    } else {
        rec(n).prev.store(p, Relaxed);
    }
}

fn push_head(l: &mut LargeLists, k: usize, id: u32) {
    let r = rec(id);
    l.len[k] += 1;
    let h = l.head[k];
    r.prev.store(0, Relaxed);
    r.next.store(h, Relaxed);
    if h == 0 {
        l.tail[k] = id;
    } else {
        rec(h).prev.store(id, Relaxed);
    }
    l.head[k] = id;
}

/// A block in a slot of class `c` in arena `a`; 0 when out of address
/// space. With `end`, the block is the last `end` bytes of the slot.
pub fn alloc(a: &Arena, c: usize, end: Option<usize>) -> usize {
    alloc_inner(a, c, end, false)
}

fn alloc_inner(a: &Arena, c: usize, end: Option<usize>, out_of_space: bool) -> usize {
    let k = c - NSLAB;
    let size = SIZES[c];
    let reused = {
        let mut l = a.large.lock();
        let id = if !SECURE {
            l.head[k]
        } else if l.len[k] > QUARANTINE || out_of_space {
            l.tail[k]
        } else {
            0
        };
        if id != 0 {
            unlink(&mut l, k, id);
            let r = rec(id);
            let was = r.state.swap(LIVE, Relaxed);
            Some((r, was))
        } else {
            None
        }
    };
    let (r, base) = if let Some((r, was)) = reused {
        let base = r.base.load(Relaxed);
        if was == PURGED {
            if SECURE {
                if !vm::map_rw(base, size) {
                    crash(c"aimalloc: out of memory");
                }
            } else {
                vm::reuse(base, size);
            }
            a.npurged.fetch_sub(npages(c), Relaxed);
        } else {
            a.note_reuse(npages(c));
        }
        (r, base)
    } else {
        let f = fixed();
        let (off, id) = {
            let mut r = f.large_range.lock();
            let off = r.bump.next_multiple_of(ALIGN[c]);
            if off + size + PAGE > vm::LARGE_SIZE || r.nrecords >= MAX_LARGE {
                drop(r);
                if SECURE && !out_of_space {
                    return alloc_inner(a, c, end, true);
                }
                return 0;
            }
            let p0 = off >> PAGE_SHIFT;
            let pages = core::mem::offset_of!(crate::Fixed, large_pages) + p0 * 4;
            let record = core::mem::offset_of!(crate::Fixed, large_records)
                + r.nrecords * size_of::<Record>();
            if !vm::meta_commit(pages, npages(c) * 4)
                || !vm::meta_commit(record, size_of::<Record>())
            {
                return 0;
            }
            r.bump = off + size + PAGE;
            r.nrecords += 1;
            TOP.store(r.bump, Release);
            (off, r.nrecords as u32)
        };
        let base = vm::heap_base() + vm::LARGE_OFFSET + off;
        if !vm::map_rw(base, size) || !vm::map_none(base + size, PAGE) {
            return 0;
        }
        let r = rec(id);
        r.base.store(base, Relaxed);
        r.arena.store(a.idx() as u32, Relaxed);
        r.class.store(c as u8, Relaxed);
        r.state.store(LIVE, Relaxed);
        let p0 = off >> PAGE_SHIFT;
        for p in p0..p0 + npages(c) {
            f.large_pages[p].store(id, Release);
        }
        a.large_mapped.fetch_add(size, Relaxed);
        (r, base)
    };
    let start = match end {
        Some(n) => base + size - n,
        None => base,
    };
    r.start.store(start, Relaxed);
    a.large_live.fetch_add(size, Relaxed);
    OUT_BYTES.fetch_add(size, Relaxed);
    start
}

/// Bytes from a live block's start to its slot's end.
pub fn usable(r: &Record) -> usize {
    r.base.load(Relaxed) + SIZES[r.class.load(Relaxed) as usize] - r.start.load(Relaxed)
}

/// The record of the slot containing large-range offset `off`.
#[inline]
pub fn record_containing(off: usize) -> Option<&'static Record> {
    if off >= TOP.load(Acquire) {
        return None;
    }
    let id = fixed().large_pages[off >> PAGE_SHIFT].load(Acquire);
    if id == 0 { None } else { Some(rec(id)) }
}

/// The record of the live block starting at `addr`.
#[inline]
pub fn live_record(addr: usize) -> Option<&'static Record> {
    let off = addr - vm::heap_base() - vm::LARGE_OFFSET;
    let r = record_containing(off)?;
    if r.start.load(Relaxed) != addr || r.state.load(Relaxed) != LIVE {
        return None;
    }
    Some(r)
}

pub fn is_live(r: &Record) -> bool {
    r.state.load(Relaxed) == LIVE
}

pub fn free(addr: usize) {
    let off = addr - vm::heap_base() - vm::LARGE_OFFSET;
    let Some(r) = record_containing(off) else {
        crash(c"aimalloc: invalid free");
    };
    if r.start.load(Relaxed) != addr {
        crash(c"aimalloc: invalid free");
    }
    let a = arena(r.arena.load(Relaxed) as usize);
    let c = r.class.load(Relaxed) as usize;
    let id = (off >> PAGE_SHIFT) as usize;
    let id = fixed().large_pages[id].load(Relaxed);
    if SECURE {
        if r.state
            .compare_exchange(LIVE, PURGED, Relaxed, Relaxed)
            .is_err()
        {
            crash(c"aimalloc: double free");
        }
        let base = r.base.load(Relaxed);
        if !vm::map_none(base, SIZES[c]) {
            crash(c"aimalloc: cannot protect a freed block");
        }
        a.npurged.fetch_add(npages(c), Relaxed);
        push_head(&mut a.large.lock(), c - NSLAB, id);
        a.large_live.fetch_sub(SIZES[c], Relaxed);
        OUT_BYTES.fetch_sub(SIZES[c], Relaxed);
        return;
    }
    {
        let mut l = a.large.lock();
        if r.state.load(Relaxed) != LIVE {
            crash(c"aimalloc: double free");
        }
        r.state.store(DIRTY, Relaxed);
        push_head(&mut l, c - NSLAB, id);
    }
    a.large_live.fetch_sub(SIZES[c], Relaxed);
    OUT_BYTES.fetch_sub(SIZES[c], Relaxed);
    a.add_dirty(npages(c));
}

/// Purges free dirty slots of `a`, oldest first, down to `target` dirty
/// pages. Returns whether it purged anything.
pub fn purge(a: &Arena, target: usize) -> bool {
    let l = a.large.lock();
    let mut any = false;
    for k in (0..NLARGE).rev() {
        let mut id = l.tail[k];
        while id != 0 {
            if a.ndirty.load(Relaxed) <= target {
                return any;
            }
            let r = rec(id);
            if r.state.load(Relaxed) == DIRTY {
                let c = NSLAB + k;
                vm::purge(r.base.load(Relaxed), SIZES[c]);
                r.state.store(PURGED, Relaxed);
                a.ndirty.fetch_sub(npages(c), Relaxed);
                a.npurged.fetch_add(npages(c), Relaxed);
                any = true;
            }
            id = r.prev.load(Relaxed);
        }
    }
    any
}

pub fn lock_for_fork() {
    fixed().large_range.force_lock();
}

pub fn unlock_after_fork(child: bool) {
    if child {
        fixed().large_range.reinit_in_child();
    } else {
        fixed().large_range.force_unlock();
    }
}

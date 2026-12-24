/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Statistics, pointer info and the purge entry points: the cold API the C++
//! glue maps onto mozjemalloc_types.h. Every struct here has a twin in
//! include/aimalloc.h.

use crate::arena::{self, for_each_arena, Arena, DEFERRED, OUT_BYTES};
use crate::size::*;
use crate::span::{self, PageState};
use crate::{huge, large, meta, tcache, vm};
use core::sync::atomic::Ordering::Relaxed;

#[repr(C)]
#[derive(Default)]
pub struct AimStats {
    pub narenas: usize,
    pub mapped: usize,
    pub allocated: usize,
    pub waste: usize,
    pub pages_dirty: usize,
    pub pages_fresh: usize,
    pub pages_madvised: usize,
    pub bookkeeping: usize,
    pub bin_unused: usize,
    pub num_operations: usize,
}

#[repr(C)]
#[derive(Default, Clone, Copy)]
pub struct AimBinStats {
    pub size: usize,
    pub num_non_full_runs: usize,
    pub num_runs: usize,
    pub bytes_unused: usize,
    pub bytes_total: usize,
    pub bytes_per_run: usize,
    pub regions_per_run: usize,
}

#[repr(C)]
pub struct AimPtrInfo {
    /// 0 unknown, 1 live, 2 freed allocation, 3 freed page.
    pub tag: usize,
    pub addr: usize,
    pub size: usize,
}

const _: () = assert!(size_of::<AimStats>() == 10 * 8);
const _: () = assert!(size_of::<AimBinStats>() == 7 * 8);
const _: () = assert!(size_of::<AimPtrInfo>() == 3 * 8);

pub const NUM_BINS: usize = NSLAB;

/// Full statistics. `bins`, if given, has NUM_BINS entries.
pub fn stats(out: &mut AimStats, mut bins: Option<&mut [AimBinStats]>) {
    *out = AimStats::default();
    if !crate::is_ready() {
        return;
    }
    if let Some(b) = bins.as_deref_mut() {
        for (c, s) in b.iter_mut().enumerate() {
            *s = AimBinStats {
                size: SIZES[c],
                bytes_per_run: SPAN_DATA,
                regions_per_run: NSLOTS[c] as usize,
                ..Default::default()
            };
        }
    }
    let mut small_out = 0;
    let mut active = 0;
    let mut nspans = 0;
    let mut large_live = 0;
    let mut large_mapped = 0;
    for_each_arena(|a: &Arena| {
        out.narenas += 1;
        for c in 0..NSLAB {
            let g = a.bins[c].lock.lock();
            let used = g.nused * SIZES[c];
            let act = g.pages[PageState::Active as usize] * PAGE;
            small_out += used;
            active += act;
            nspans += g.nspans as usize;
            out.pages_fresh += g.pages[PageState::Untouched as usize] * PAGE;
            if let Some(b) = bins.as_deref_mut() {
                let s = &mut b[c];
                s.num_runs += g.nspans as usize;
                s.num_non_full_runs += g.nlist as usize;
                s.bytes_total += g.nspans as usize * SPAN_DATA;
                s.bytes_unused += act.saturating_sub(used);
            }
        }
        out.pages_dirty += a.ndirty.load(Relaxed) * PAGE;
        out.pages_madvised += a.npurged.load(Relaxed) * PAGE;
        large_live += a.large_live.load(Relaxed);
        large_mapped += a.large_mapped.load(Relaxed);
    });
    let cached = tcache::cached_bytes();
    let small_alloc = small_out.saturating_sub(cached + arena::QUARANTINED.load(Relaxed));
    let huge_mapped = huge::mapped();
    out.allocated = small_alloc + large_live + huge_mapped;
    out.bin_unused = active.saturating_sub(small_alloc);
    out.bookkeeping = meta::used()
        + (nspans * 8).next_multiple_of(PAGE)
        + (tcache::ncaches() * 8).next_multiple_of(PAGE);
    out.mapped = nspans * SPAN_DATA + large_mapped + huge_mapped + out.bookkeeping;
    // Free large slots not yet purged are counted as dirty; the rest of the
    // mapped large bytes are purged.
    let _ = large_live;
}

/// Cheap statistics: allocated bytes only.
pub fn stats_lite() -> usize {
    OUT_BYTES
        .load(Relaxed)
        .saturating_sub(tcache::cached_bytes() + arena::QUARANTINED.load(Relaxed))
}

pub fn ptr_info(p: *const u8) -> AimPtrInfo {
    let unknown = AimPtrInfo {
        tag: 0,
        addr: 0,
        size: 0,
    };
    if !crate::is_ready() {
        return unknown;
    }
    let addr = p.addr();
    let off = addr.wrapping_sub(vm::heap_base());
    if off < vm::SMALL_SIZE {
        let Some(s) = span::slot_containing(off) else {
            return unknown;
        };
        let size = SIZES[s.class];
        if s.live_word().load(Relaxed) & s.bit() != 0 {
            return AimPtrInfo {
                tag: 1,
                addr: s.addr(),
                size,
            };
        }
        let page = (off & (SPAN - 1)) >> PAGE_SHIFT;
        let state = arena::arena(s.arena).page_state(&s, page);
        if matches!(state, PageState::Purged | PageState::Untouched) {
            let page_addr = addr & !(PAGE - 1);
            return AimPtrInfo {
                tag: 3,
                addr: page_addr,
                size: PAGE,
            };
        }
        return AimPtrInfo {
            tag: 2,
            addr: s.addr(),
            size,
        };
    }
    if off < vm::HUGE_OFFSET {
        let Some(r) = large::record_containing(off - vm::LARGE_OFFSET) else {
            return unknown;
        };
        if large::is_live(r) {
            return AimPtrInfo {
                tag: 1,
                addr: r.start.load(Relaxed),
                size: large::usable(r),
            };
        }
        return AimPtrInfo {
            tag: 3,
            addr: r.base.load(Relaxed),
            size: SIZES[r.class.load(Relaxed) as usize],
        };
    }
    if off < vm::HEAP_SIZE {
        if let Some(b) = huge::containing(addr) {
            return AimPtrInfo {
                tag: 1,
                addr: huge::addr_of(&b),
                size: b.size,
            };
        }
    }
    unknown
}

/// jemalloc_free_dirty_pages: empties every thread cache it can and purges
/// every dirty page.
pub fn purge_all() {
    if !crate::is_ready() {
        return;
    }
    tcache::drain(false);
    for_each_arena(|a| {
        a.purge(0, &mut || true);
    });
}

/// jemalloc_free_excess_dirty_pages.
pub fn purge_excess() {
    if !crate::is_ready() {
        return;
    }
    for_each_arena(|a| {
        let max = a.max_dirty.load(Relaxed);
        if a.ndirty.load(Relaxed) > max {
            a.purge(max / 2, &mut || true);
        }
    });
}

pub fn set_modifier(m: i32) {
    if crate::is_ready() {
        arena::set_modifier(m);
    }
}

pub fn enable_deferred(on: bool) -> bool {
    DEFERRED.swap(on, Relaxed)
}

pub const DONE: u32 = 0;
pub const NEEDS_MORE: u32 = 1;
pub const WANTS_LATER: u32 = 2;

/// moz_may_purge_now; see malloc_decls.h.
pub fn may_purge_now(
    peek: bool,
    min_ms: u32,
    max_ms: u32,
    keep_going: &mut dyn FnMut() -> bool,
) -> u32 {
    if !crate::is_ready() {
        return DONE;
    }
    if !peek {
        tcache::drain(true);
    }
    let now = crate::sys::now_ns();
    let mut result = DONE;
    let mut stop = false;
    for_each_arena(|a| {
        if stop || !a.purge_pending.load(Relaxed) {
            return;
        }
        let max = a.max_dirty.load(Relaxed);
        let ndirty = a.ndirty.load(Relaxed);
        let target =
            if now.saturating_sub(a.last_reuse_ns.load(Relaxed)) >= min_ms as u64 * 1_000_000 {
                max / 2
            } else if max_ms != 0
                && now.saturating_sub(a.last_purge_ns.load(Relaxed)) >= max_ms as u64 * 1_000_000
            {
                (max / 2).max(ndirty - a.min_ndirty.load(Relaxed).min(ndirty))
            } else {
                if result == DONE {
                    result = WANTS_LATER;
                }
                return;
            };
        if peek {
            result = NEEDS_MORE;
            stop = true;
            return;
        }
        if !a.purge(target, keep_going) {
            result = NEEDS_MORE;
            stop = true;
            return;
        }
        if a.purge_pending.load(Relaxed) && result == DONE {
            result = WANTS_LATER;
        }
        if !keep_going() {
            result = NEEDS_MORE;
            stop = true;
        }
    });
    result
}

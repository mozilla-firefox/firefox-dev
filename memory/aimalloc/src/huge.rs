/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Huge allocations (above LARGE_MAX), mapped directly in the huge range
//! with at least one PROT_NONE page after them. A freed block is replaced at
//! once by a fresh PROT_NONE mapping and its range goes to the back of a FIFO
//! of free runs, so stale pointers fault and addresses are not reused soon.
//! Once half the range has been bumped through, allocation takes the oldest
//! run that fits instead.

use crate::arena::OUT_BYTES;
use crate::crash::crash;
use crate::meta::{Zeroable, fixed};
use crate::size::{PAGE, page_round};
use crate::vm;
use core::sync::atomic::Ordering::Relaxed;

pub const MAX_BLOCKS: usize = 1 << 16;
const MAX_RUNS: usize = 1 << 16;

#[derive(Clone, Copy)]
#[repr(C)]
pub struct Block {
    pub off: usize,
    /// Read-write bytes.
    pub size: usize,
    /// Address space owned, guard and growth room included.
    pub extent: usize,
    pub arena: usize,
}

#[derive(Clone, Copy)]
#[repr(C)]
struct Run {
    off: usize,
    len: usize,
}

#[repr(C)]
pub struct HugeState {
    bump: usize,
    n: usize,
    rhead: usize,
    rlen: usize,
    pub mapped: usize,
    blocks: [Block; MAX_BLOCKS],
    runs: [Run; MAX_RUNS],
}

// SAFETY: integers only.
unsafe impl Zeroable for HugeState {}

impl HugeState {
    fn find(&self, off: usize) -> Result<usize, usize> {
        self.blocks[..self.n].binary_search_by(|b| b.off.cmp(&off))
    }

    fn containing(&self, off: usize) -> Option<usize> {
        let i = match self.find(off) {
            Ok(i) => i,
            Err(0) => return None,
            Err(i) => i - 1,
        };
        let b = &self.blocks[i];
        (off < b.off + b.size).then_some(i)
    }

    /// Address space for a block, aligned in absolute terms.
    fn carve(&mut self, extent: usize, align: usize) -> Option<usize> {
        let b = base();
        let align_off = |off: usize| (b + off).next_multiple_of(align) - b;
        let from_bump = |s: &mut Self| {
            let off = align_off(s.bump);
            if off.checked_add(extent)? > vm::HUGE_SIZE {
                return None;
            }
            if off > s.bump {
                s.push_run(s.bump, off - s.bump);
            }
            s.bump = off + extent;
            Some(off)
        };
        if self.bump < vm::HUGE_SIZE / 2 {
            if let Some(off) = from_bump(self) {
                return Some(off);
            }
        }
        for i in 0..self.rlen {
            let r = self.runs[(self.rhead + i) % MAX_RUNS];
            let start = align_off(r.off);
            if start + extent <= r.off + r.len {
                for j in i..self.rlen - 1 {
                    self.runs[(self.rhead + j) % MAX_RUNS] =
                        self.runs[(self.rhead + j + 1) % MAX_RUNS];
                }
                self.rlen -= 1;
                if start > r.off {
                    self.push_run(r.off, start - r.off);
                }
                if start + extent < r.off + r.len {
                    self.push_run(start + extent, r.off + r.len - start - extent);
                }
                return Some(start);
            }
        }
        from_bump(self)
    }

    fn push_run(&mut self, off: usize, len: usize) {
        if self.rlen == MAX_RUNS {
            self.rhead = (self.rhead + 1) % MAX_RUNS;
            self.rlen -= 1;
        }
        self.runs[(self.rhead + self.rlen) % MAX_RUNS] = Run { off, len };
        self.rlen += 1;
    }

    fn insert(&mut self, b: Block) -> bool {
        if self.n == MAX_BLOCKS {
            return false;
        }
        let i = self.find(b.off).unwrap_err();
        self.blocks.copy_within(i..self.n, i + 1);
        self.blocks[i] = b;
        self.n += 1;
        true
    }

    fn remove(&mut self, i: usize) {
        self.blocks.copy_within(i + 1..self.n, i);
        self.n -= 1;
    }
}

fn base() -> usize {
    vm::heap_base() + vm::HUGE_OFFSET
}

/// Maps a huge block. `room` reserves as much address space again after it,
/// for in-place growth.
pub fn alloc(arena: usize, n: usize, align: usize, room: bool) -> usize {
    let Some(size) = page_round(n) else { return 0 };
    let extent = if room {
        size.checked_mul(2).and_then(|v| v.checked_add(PAGE))
    } else {
        size.checked_add(PAGE)
    };
    let Some(extent) = extent else { return 0 };
    if extent > vm::HUGE_SIZE {
        return 0;
    }
    let mut h = fixed().huge.lock();
    let Some(off) = h.carve(extent, align.max(PAGE)) else {
        return 0;
    };
    if !vm::map_rw(base() + off, size) {
        h.push_run(off, extent);
        return 0;
    }
    if !h.insert(Block {
        off,
        size,
        extent,
        arena,
    }) {
        vm::map_none(base() + off, size);
        h.push_run(off, extent);
        return 0;
    }
    h.mapped += size;
    OUT_BYTES.fetch_add(size, Relaxed);
    base() + off
}

/// The live block starting at `addr`.
pub fn lookup(addr: usize) -> Option<Block> {
    let off = addr - base();
    let h = fixed().huge.lock();
    h.find(off).ok().map(|i| h.blocks[i])
}

pub fn containing(addr: usize) -> Option<Block> {
    let off = addr - base();
    let h = fixed().huge.lock();
    h.containing(off).map(|i| h.blocks[i])
}

pub fn addr_of(b: &Block) -> usize {
    base() + b.off
}

pub fn free(addr: usize) {
    let off = addr - base();
    let mut h = fixed().huge.lock();
    let Ok(i) = h.find(off) else {
        crash(c"aimalloc: invalid free");
    };
    let b = h.blocks[i];
    vm::map_none(addr, b.size);
    h.remove(i);
    h.push_run(b.off, b.extent);
    h.mapped -= b.size;
    OUT_BYTES.fetch_sub(b.size, Relaxed);
}

/// Resizes the block at `addr` in place if it can. Returns false if the
/// caller must move it.
pub fn resize_in_place(addr: usize, n: usize) -> bool {
    let Some(new_size) = page_round(n) else {
        return false;
    };
    let off = addr - base();
    let mut h = fixed().huge.lock();
    let Ok(i) = h.find(off) else {
        crash(c"aimalloc: invalid realloc");
    };
    let b = h.blocks[i];
    if new_size <= b.size {
        if new_size < b.size {
            vm::map_none(addr + new_size, b.size - new_size);
            h.blocks[i].size = new_size;
            h.mapped -= b.size - new_size;
            OUT_BYTES.fetch_sub(b.size - new_size, Relaxed);
        }
        return true;
    }
    let Some(need) = new_size.checked_add(PAGE) else {
        return false;
    };
    if need > b.extent {
        let at_top = b.off + b.extent == h.bump;
        if !at_top || b.off + need > vm::HUGE_SIZE {
            return false;
        }
        h.bump = b.off + need;
        h.blocks[i].extent = need;
    }
    if !vm::map_rw(addr + b.size, new_size - b.size) {
        return false;
    }
    h.blocks[i].size = new_size;
    h.mapped += new_size - b.size;
    OUT_BYTES.fetch_add(new_size - b.size, Relaxed);
    true
}

pub fn mapped() -> usize {
    fixed().huge.lock().mapped
}

pub fn lock_for_fork() {
    fixed().huge.force_lock();
}

pub fn unlock_after_fork(child: bool) {
    if child {
        fixed().huge.reinit_in_child();
    } else {
        fixed().huge.force_unlock();
    }
}

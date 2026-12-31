/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Arenas, their bins (one lock per slab class) and dirty-page purging.

use crate::crash::{crash, release_assert};
use crate::large::LargeLists;
use crate::meta::{self, Zeroable};
use crate::size::*;
use crate::span::{self, PageState, Slot};
use crate::sync::Lock;
use crate::sys;
use crate::user::SECURE;
use crate::vm;
use core::sync::atomic::{
    AtomicBool, AtomicI32, AtomicPtr, AtomicU32, AtomicU64, AtomicUsize, Ordering::Acquire, Ordering::Relaxed, Ordering::Release,
};

pub const MAX_ARENAS: usize = 1 << 16;

/// Proof that a bin lock is held. Only a bin guard hands one out.
pub struct BinToken(());

#[repr(C)]
pub struct BinInner {
    tok: BinToken,
    /// Spans with free slots, in address order, as span index + 1.
    head: u32,
    tail: u32,
    pub nspans: u32,
    pub nlist: u32,
    /// Slots out of the bin: live, or in a thread cache.
    pub nused: usize,
    /// Pages of this bin's spans in each PageState.
    pub pages: [usize; 4],
    /// Secure profile: the quarantine ring (slot addresses, oldest at
    /// q_head) as a metadata address, 0 until first used.
    q: usize,
    q_head: u32,
    pub q_len: u32,
    rng: u64,
}

fn next_random(rng: &mut u64) -> u64 {
    if *rng == 0 {
        *rng = ((crate::random_u32() as u64) << 32) | crate::random_u32() as u64 | 1;
    }
    let mut x = *rng;
    x ^= x << 13;
    x ^= x >> 7;
    x ^= x << 17;
    *rng = x;
    x
}

/// Quarantine ring slots for class `c`.
pub fn quarantine_cap(c: usize) -> usize {
    (32 * 1024 / SIZES[c]).clamp(8, 256)
}

/// Picks a free slot in avail words `w` (non-empty) and `w + 1`: the first
/// one at or after a random position, cyclically. Clears it and returns
/// (word, bit index).
fn pick_random(avail: &mut [u64], w: usize, r: u64) -> (usize, u32) {
    let hi = if w + 1 < avail.len() { avail[w + 1] } else { 0 };
    let x = avail[w] as u128 | (hi as u128) << 64;
    let r = (r % 128) as u32;
    let pos = (x.rotate_right(r).trailing_zeros() + r) % 128;
    let i = w + (pos / 64) as usize;
    avail[i] &= !(1u64 << (pos % 64));
    (i, pos % 64)
}

#[repr(C, align(64))]
pub struct Bin {
    pub lock: Lock<BinInner>,
}

#[repr(C)]
pub struct Arena {
    pub bins: [Bin; NSLAB],
    pub large: Lock<LargeLists>,
    pub index: AtomicU32,
    pub tag: AtomicU32,
    pub flags: AtomicU32,
    pub in_use: AtomicBool,
    /// Dirty pages: empty but still committed, in spans or free large slots.
    pub ndirty: AtomicUsize,
    pub npurged: AtomicUsize,
    pub max_dirty_base: AtomicUsize,
    pub max_dirty: AtomicUsize,
    pub inc_override: AtomicI32,
    pub dec_override: AtomicI32,
    /// Lowest ndirty since the last purge: that many pages stayed unused.
    pub min_ndirty: AtomicUsize,
    pub last_reuse_ns: AtomicU64,
    pub last_purge_ns: AtomicU64,
    pub purge_pending: AtomicBool,
    pub large_live: AtomicUsize,
    pub large_mapped: AtomicUsize,
}

// SAFETY: every field is an atomic, a lock of zeroable data or a zero-sized
// token; all-zero is an unused arena.
unsafe impl Zeroable for Arena {}

pub static ARENAS: [AtomicPtr<Arena>; MAX_ARENAS] =
    [const { AtomicPtr::new(core::ptr::null_mut()) }; MAX_ARENAS];
static NARENAS: AtomicUsize = AtomicUsize::new(0);
/// Serialises arena creation and disposal.
static ARENA_LOCK: Lock<u64> = Lock::new(0);
static MODIFIER: AtomicI32 = AtomicI32::new(0);
pub static DEFERRED: AtomicBool = AtomicBool::new(false);
/// Bytes out of the bins (live or cached), plus live large and huge bytes.
pub static OUT_BYTES: AtomicUsize = AtomicUsize::new(0);
/// Bytes of slots in quarantine, included in OUT_BYTES.
pub static QUARANTINED: AtomicUsize = AtomicUsize::new(0);

const DIRTY_MAX_PAGES: usize = (1 << 20) / PAGE;

#[inline(always)]
pub fn arena(i: usize) -> &'static Arena {
    // SAFETY: indices come from span table entries, large records or checked
    // arena ids, which only name published, immortal arenas.
    unsafe { &*ARENAS[i].load(Acquire) }
}

pub fn narenas() -> usize {
    NARENAS.load(Acquire)
}

pub fn for_each_arena(mut f: impl FnMut(&'static Arena)) {
    for i in 0..narenas() {
        let p = ARENAS[i].load(Acquire);
        if !p.is_null() {
            // SAFETY: published arenas are immortal.
            let a = unsafe { &*p };
            if a.in_use.load(Relaxed) {
                f(a);
            }
        }
    }
}

fn now() -> u64 {
    sys::now_ns()
}

impl Arena {
    pub fn idx(&self) -> usize {
        self.index.load(Relaxed) as usize
    }

    #[inline(always)]
    fn bin_lock(&self, c: usize) -> crate::sync::Guard<'_, BinInner> {
        self.bins[c].lock.lock_if(self.flags.load(Relaxed) & 4 == 0)
    }

    /// Takes up to `want` free slots of class `c` out of the bin, calling
    /// `f(addr, slot)` for each. Returns how many it took (0 if out of
    /// address space).
    pub fn take(&self, c: usize, want: usize, mut f: impl FnMut(Slot)) -> usize {
        let mut g = self.bin_lock(c);
        let b = &mut *g;
        let mut got = 0;
        let mut reused = 0usize;
        let size = SIZES[c];
        while got < want {
            if b.head == 0 {
                let Some(s) = span::create(self.idx(), c) else {
                    break;
                };
                b.nspans += 1;
                b.pages[PageState::Untouched as usize] += SPAN_DATA_PAGES;
                list_insert(b, s);
            }
            let s = (b.head - 1) as usize;
            let m = span::entry(s).meta();
            let avail = m.avail(c, &mut b.tok);
            // SAFETY: bin lock held; `avail` is a disjoint part of the record.
            let l = unsafe { m.locked_unchecked() };
            let mut w = l.first_word as usize;
            let span_base = vm::heap_base() + (s << SPAN_SHIFT);
            while got < want && l.nfree > 0 {
                let word = avail[w];
                if word == 0 {
                    w += 1;
                    continue;
                }
                let idx = if SECURE {
                    let (i, bit) = pick_random(avail, w, next_random(&mut b.rng));
                    i * 64 + bit as usize
                } else {
                    avail[w] = word & (word - 1);
                    w * 64 + word.trailing_zeros() as usize
                };
                let (p0, p1) = span::slot_pages(c, idx);
                for p in p0..=p1 {
                    let rec = &mut l.pages[p];
                    if rec.count == 0 {
                        b.pages[rec.state as usize] -= 1;
                        b.pages[PageState::Active as usize] += 1;
                        match rec.state {
                            PageState::Dirty => {
                                l.ndirty -= 1;
                                reused += 1;
                            }
                            PageState::Purged => {
                                vm::reuse(span_base + p * PAGE, PAGE);
                                self.npurged.fetch_sub(1, Relaxed);
                            }
                            _ => {}
                        }
                        rec.state = PageState::Active;
                    }
                    rec.count += 1;
                }
                l.nfree -= 1;
                got += 1;
                f(Slot {
                    span: s,
                    idx,
                    class: c,
                    arena: self.idx(),
                    meta: m,
                });
            }
            l.first_word = w as u32;
            if l.nfree == 0 {
                list_remove(b, s);
            }
        }
        b.nused += got;
        drop(g);
        OUT_BYTES.fetch_add(got * size, Relaxed);
        if reused > 0 {
            self.note_reuse(reused);
        }
        got
    }

    /// Returns slots whose live bit the caller cleared to the bin. All must
    /// be of class `c` in this arena.
    pub fn give(&self, c: usize, slots: impl Iterator<Item = Slot>) {
        let mut g = self.bin_lock(c);
        let (n, dirtied) = self.give_locked(&mut g, c, slots);
        drop(g);
        self.after_give(c, n, dirtied);
    }

    fn after_give(&self, c: usize, n: usize, dirtied: usize) {
        OUT_BYTES.fetch_sub(n * SIZES[c], Relaxed);
        if dirtied > 0 {
            self.add_dirty(dirtied);
        }
    }

    fn give_locked(
        &self,
        b: &mut BinInner,
        c: usize,
        slots: impl Iterator<Item = Slot>,
    ) -> (usize, usize) {
        let mut n = 0;
        let mut dirtied = 0;
        for slot in slots {
            debug_assert!(slot.class == c && slot.arena == self.idx());
            let m = slot.meta;
            let avail = m.avail(c, &mut b.tok);
            let w = slot.idx >> 6;
            if avail[w] & slot.bit() != 0 {
                crash(c"aimalloc: double free");
            }
            avail[w] |= slot.bit();
            // SAFETY: bin lock held; disjoint from `avail`.
            let l = unsafe { m.locked_unchecked() };
            if (w as u32) < l.first_word {
                l.first_word = w as u32;
            }
            l.nfree += 1;
            let (p0, p1) = span::slot_pages(c, slot.idx);
            for p in p0..=p1 {
                let rec = &mut l.pages[p];
                rec.count -= 1;
                if rec.count == 0 {
                    rec.state = PageState::Dirty;
                    b.pages[PageState::Active as usize] -= 1;
                    b.pages[PageState::Dirty as usize] += 1;
                    l.ndirty += 1;
                    dirtied += 1;
                }
            }
            if !l.in_list {
                list_insert(b, slot.span);
            }
            n += 1;
        }
        b.nused -= n;
        (n, dirtied)
    }

    /// Secure profile: puts freed, poisoned slots of class `c` (live bits
    /// cleared) into the bin's quarantine. When the ring is full a random
    /// entry from its older half leaves it for each one added: to `keep` if
    /// it takes it, else back to the bin.
    pub fn quarantine(
        &self,
        c: usize,
        slots: impl Iterator<Item = Slot>,
        mut keep: impl FnMut(&Slot) -> bool,
    ) {
        let cap = quarantine_cap(c);
        let mut g = self.bin_lock(c);
        let b = &mut *g;
        if b.q == 0 {
            b.q = meta::alloc_raw(cap * size_of::<usize>()).addr();
        }
        // SAFETY: b.q is a metadata record of `cap` words owned by this bin.
        let ring = unsafe {
            core::slice::from_raw_parts_mut(vm::meta_ptr().with_addr(b.q).cast::<usize>(), cap)
        };
        let (mut added, mut left, mut given, mut dirtied) = (0, 0, 0, 0);
        for s in slots {
            added += 1;
            let head = b.q_head as usize;
            let len = b.q_len as usize;
            if len < cap {
                ring[(head + len) % cap] = s.addr();
                b.q_len += 1;
                continue;
            }
            let i = (head + (next_random(&mut b.rng) % (cap as u64 / 2)) as usize) % cap;
            let old = ring[i];
            ring[i] = ring[head];
            ring[head] = s.addr();
            b.q_head = ((head + 1) % cap) as u32;
            let Some(evicted) = span::slot_at(old - vm::heap_base()) else {
                crash(c"aimalloc: corrupted quarantine");
            };
            left += 1;
            if keep(&evicted) {
                continue;
            }
            let (n, d) = self.give_locked(b, c, core::iter::once(evicted));
            given += n;
            dirtied += d;
        }
        drop(g);
        QUARANTINED.fetch_add((added - left) * SIZES[c], Relaxed);
        if given > 0 {
            self.after_give(c, given, dirtied);
        }
    }

    pub fn page_state(&self, s: &Slot, page: usize) -> PageState {
        let mut g = self.bin_lock(s.class);
        s.meta.locked(&mut g.tok).pages[page].state
    }

    pub fn note_reuse(&self, pages: usize) {
        let left = self.ndirty.fetch_sub(pages, Relaxed) - pages;
        self.min_ndirty.fetch_min(left, Relaxed);
        self.last_reuse_ns.store(now(), Relaxed);
    }

    pub fn add_dirty(&self, pages: usize) {
        let n = self.ndirty.fetch_add(pages, Relaxed) + pages;
        if n > self.max_dirty.load(Relaxed) {
            if DEFERRED.load(Relaxed) {
                self.purge_pending.store(true, Relaxed);
            } else {
                self.purge(self.max_dirty.load(Relaxed) / 2, &mut || true);
            }
        }
    }

    /// Purges dirty pages, oldest regions first (free large slots, then the
    /// highest spans of each bin), until at most `target` are left or
    /// `keep_going` says to stop. Returns true if it reached the target.
    pub fn purge(&self, target: usize, keep_going: &mut dyn FnMut() -> bool) -> bool {
        if self.ndirty.load(Relaxed) <= target {
            self.end_purge();
            return true;
        }
        if crate::large::purge(self, target) {
            if self.ndirty.load(Relaxed) <= target {
                self.end_purge();
                return true;
            }
            if !keep_going() {
                return false;
            }
        }
        for c in (0..NSLAB).rev() {
            if self.purge_bin(c, target) {
                if self.ndirty.load(Relaxed) <= target {
                    self.end_purge();
                    return true;
                }
                if !keep_going() {
                    return false;
                }
            }
        }
        self.end_purge();
        true
    }

    fn end_purge(&self) {
        let left = self.ndirty.load(Relaxed);
        self.min_ndirty.store(left, Relaxed);
        self.last_purge_ns.store(now(), Relaxed);
        if left <= self.max_dirty.load(Relaxed) {
            self.purge_pending.store(false, Relaxed);
        }
    }

    /// Purges dirty pages of one bin, highest spans first. Returns whether it
    /// purged anything.
    fn purge_bin(&self, c: usize, target: usize) -> bool {
        let mut g = self.bin_lock(c);
        let b = &mut *g;
        if b.pages[PageState::Dirty as usize] == 0 {
            return false;
        }
        let mut s1 = b.tail;
        let mut purged = 0;
        while s1 != 0 {
            let s = (s1 - 1) as usize;
            let m = span::entry(s).meta();
            let l = m.locked(&mut b.tok);
            s1 = l.prev;
            if l.ndirty == 0 {
                continue;
            }
            let base = vm::heap_base() + (s << SPAN_SHIFT);
            let mut p = 0;
            while p < SPAN_DATA_PAGES {
                if l.pages[p].state != PageState::Dirty {
                    p += 1;
                    continue;
                }
                let start = p;
                while p < SPAN_DATA_PAGES && l.pages[p].state == PageState::Dirty {
                    l.pages[p].state = PageState::Purged;
                    p += 1;
                }
                let n = p - start;
                vm::purge(base + start * PAGE, n * PAGE);
                l.ndirty -= n as u8;
                purged += n;
            }
            self.ndirty.fetch_sub(purged, Relaxed);
            self.npurged.fetch_add(purged, Relaxed);
            b.pages[PageState::Dirty as usize] -= purged;
            b.pages[PageState::Purged as usize] += purged;
            purged = 0;
            if self.ndirty.load(Relaxed) <= target {
                break;
            }
        }
        true
    }

    pub fn update_max_dirty(&self) {
        let mut m = MODIFIER.load(Relaxed);
        if m != 0 {
            let o = if m > 0 {
                self.inc_override.load(Relaxed)
            } else {
                self.dec_override.load(Relaxed)
            };
            if o != 0 {
                m = o;
            }
        }
        let base = self.max_dirty_base.load(Relaxed);
        let v = if m >= 0 {
            base << m.min(16)
        } else {
            base >> (-m).min(63)
        };
        self.max_dirty.store(v, Relaxed);
    }
}

fn list_insert(b: &mut BinInner, s: usize) {
    let s1 = s as u32 + 1;
    let tok = &mut b.tok;
    // Find the first span above s.
    let mut prev = 0u32;
    let mut cur = b.head;
    while cur != 0 && cur < s1 {
        prev = cur;
        cur = span::entry((cur - 1) as usize).meta().locked(tok).next;
    }
    {
        let l = span::entry(s).meta().locked(tok);
        l.prev = prev;
        l.next = cur;
        l.in_list = true;
    }
    b.nlist += 1;
    if prev == 0 {
        b.head = s1;
    } else {
        span::entry((prev - 1) as usize).meta().locked(tok).next = s1;
    }
    if cur == 0 {
        b.tail = s1;
    } else {
        span::entry((cur - 1) as usize).meta().locked(tok).prev = s1;
    }
}

fn list_remove(b: &mut BinInner, s: usize) {
    let tok = &mut b.tok;
    let (prev, next) = {
        let l = span::entry(s).meta().locked(tok);
        let r = (l.prev, l.next);
        l.prev = 0;
        l.next = 0;
        l.in_list = false;
        r
    };
    b.nlist -= 1;
    if prev == 0 {
        b.head = next;
    } else {
        span::entry((prev - 1) as usize).meta().locked(tok).next = next;
    }
    if next == 0 {
        b.tail = prev;
    } else {
        span::entry((next - 1) as usize).meta().locked(tok).prev = prev;
    }
}

/// Parameters for a new arena, from arena_params_t.
#[repr(C)]
pub struct ArenaParams {
    pub max_dirty: usize,
    pub inc_override: i32,
    pub dec_override: i32,
    pub flags: u32,
    pub is_js_malloc: u32,
}

pub fn init_default() {
    let a = meta::alloc::<Arena>();
    a.max_dirty_base.store(DIRTY_MAX_PAGES, Relaxed);
    a.update_max_dirty();
    a.in_use.store(true, Relaxed);
    ARENAS[0].store((a as *const Arena).cast_mut(), Relaxed);
    NARENAS.store(1, Release);
}

/// Creates an arena, reusing a disposed one if there is one. Returns its id:
/// the index in the low 16 bits and a random tag above.
pub fn create(p: &ArenaParams) -> u64 {
    if p.is_js_malloc != 0 {
        return 0;
    }
    let _g = ARENA_LOCK.lock();
    let n = NARENAS.load(Relaxed);
    let mut idx = (1..n).find(|&i| !arena(i).in_use.load(Relaxed));
    if idx.is_none() {
        release_assert(n < MAX_ARENAS, c"aimalloc: too many arenas");
        let a = meta::alloc::<Arena>();
        a.index.store(n as u32, Relaxed);
        ARENAS[n].store((a as *const Arena).cast_mut(), Relaxed);
        NARENAS.store(n + 1, Release);
        idx = Some(n);
    }
    let i = idx.unwrap_or(0);
    let a = arena(i);
    let mut tag = 0u32;
    while tag == 0 {
        tag = crate::random_u32();
    }
    a.tag.store(tag, Relaxed);
    a.flags.store(p.flags, Relaxed);
    a.max_dirty_base.store(
        if p.max_dirty != 0 {
            p.max_dirty
        } else {
            DIRTY_MAX_PAGES / 8
        },
        Relaxed,
    );
    a.inc_override.store(p.inc_override, Relaxed);
    a.dec_override.store(p.dec_override, Relaxed);
    a.update_max_dirty();
    a.in_use.store(true, Relaxed);
    i as u64 | ((tag as u64) << 16)
}

/// The arena an id names; crashes on a stale or forged id.
#[inline]
pub fn from_id(id: u64) -> &'static Arena {
    if id == 0 {
        return arena(0);
    }
    let i = (id & 0xffff) as usize;
    if i >= narenas() {
        crash(c"aimalloc: invalid arena");
    }
    let a = arena(i);
    if !a.in_use.load(Relaxed) || a.tag.load(Relaxed) as u64 != id >> 16 {
        crash(c"aimalloc: invalid arena");
    }
    a
}

pub fn dispose(id: u64) {
    if id == 0 {
        return;
    }
    let a = from_id(id);
    let _g = ARENA_LOCK.lock();
    a.purge(0, &mut || true);
    a.tag.store(0, Relaxed);
    a.in_use.store(false, Relaxed);
}

pub fn set_modifier(m: i32) {
    let old = MODIFIER.swap(m, Relaxed);
    for_each_arena(|a| a.update_max_dirty());
    if m < old {
        for_each_arena(|a| {
            if a.ndirty.load(Relaxed) > a.max_dirty.load(Relaxed) {
                a.purge(a.max_dirty.load(Relaxed) / 2, &mut || true);
            }
        });
    }
}

pub fn lock_for_fork() {
    ARENA_LOCK.force_lock();
    for i in 0..narenas() {
        let a = arena(i);
        for b in &a.bins {
            b.lock.force_lock();
        }
        a.large.force_lock();
    }
}

pub fn unlock_after_fork(child: bool) {
    for i in (0..narenas()).rev() {
        let a = arena(i);
        if child {
            a.large.reinit_in_child();
            for b in &a.bins {
                b.lock.reinit_in_child();
            }
        } else {
            a.large.force_unlock();
            for b in a.bins.iter().rev() {
                b.lock.force_unlock();
            }
        }
    }
    if child {
        ARENA_LOCK.reinit_in_child();
    } else {
        ARENA_LOCK.force_unlock();
    }
}

const _: () = assert!(size_of::<ArenaParams>() == 24);

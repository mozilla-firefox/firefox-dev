/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Thread caches: per thread, one magazine (a stack of free slots) per
//! cached class of the default arena. Reached through a pthread key, since
//! native TLS allocates on first access on macOS. A cache is mutated only
//! under its byte lock, which its owner takes on every operation and a
//! remote drainer takes with try_lock. Caches are immortal and recycled.

use crate::arena::{self, arena};
use crate::meta::{self, Zeroable, fixed};
use crate::size::*;
use crate::span::{self, Slot};
use crate::sync::{ByteLock, Lock};
use crate::sys;
use crate::vm;
use core::cell::UnsafeCell;
use core::ffi::c_void;
use core::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, AtomicUsize, Ordering::*};

pub const MAX_CACHES: usize = 1 << 14;
const DEAD: usize = 1;
const BIT_SHIFT: u32 = 58;
const GC_EVERY: u32 = if crate::user::SECURE { 256 } else { 32 };
const SLOW_START: u16 = 4;
/// Secure profile: frees a thread buffers before moving them to the bins'
/// quarantines in one lock round trip per class.
const FREE_BUF: usize = if crate::user::SECURE { 64 } else { 0 };

/// A free slot: its address, and its live word tagged with the bit index.
#[derive(Clone, Copy)]
#[repr(C)]
struct MagEntry {
    addr: usize,
    live: *const AtomicU64,
}

#[derive(Clone, Copy)]
#[repr(C)]
struct Mag {
    count: u16,
    cap: u16,
    low: u16,
    misses: u16,
}

#[repr(C)]
struct CacheInner {
    mags: [Mag; NCACHED],
    events: u32,
    entries: [MagEntry; CACHE_SLOTS],
    free_len: usize,
    free_buf: [usize; FREE_BUF],
}

#[repr(C, align(64))]
pub struct Cache {
    lock: ByteLock,
    in_use: AtomicBool,
    epoch: AtomicU32,
    next_free: AtomicU32,
    index: AtomicU32,
    /// Bytes held in magazines; written by the lock holder only.
    pub cached_bytes: AtomicUsize,
    inner: UnsafeCell<CacheInner>,
}

// SAFETY: `inner` is only reached under the byte lock.
unsafe impl Sync for Cache {}
// SAFETY: integers, atomics, null pointers.
unsafe impl Zeroable for Cache {}

static KEY: AtomicUsize = AtomicUsize::new(0);
static NCACHES: AtomicUsize = AtomicUsize::new(0);
/// Head of the list of recycled caches, as registry index + 1.
static REGISTRY: Lock<u32> = Lock::new(0);
static EPOCH: AtomicU32 = AtomicU32::new(0);

pub fn init() -> bool {
    let mut k: sys::pthread_key_t = 0;
    // SAFETY: k is a valid out pointer; thread_exit has the right ABI.
    if unsafe { sys::pthread_key_create(&mut k, Some(thread_exit)) } != 0 {
        return false;
    }
    KEY.store(k + 1, Release);
    true
}

#[inline(always)]
fn current_raw() -> usize {
    let k = KEY.load(Relaxed);
    if k == 0 {
        return 0;
    }
    // SAFETY: k - 1 is our key.
    unsafe { sys::pthread_getspecific(k - 1) }.addr()
}

#[inline(always)]
fn current() -> Option<&'static Cache> {
    let p = current_raw();
    if p <= DEAD {
        return None;
    }
    // SAFETY: the key only holds null, DEAD or immortal caches.
    Some(unsafe { &*core::ptr::with_exposed_provenance::<Cache>(p) })
}

fn set_current(v: *const Cache) {
    // SAFETY: KEY was created at init, before any cache.
    unsafe { sys::pthread_setspecific(KEY.load(Relaxed) - 1, v.cast()) };
}

impl Cache {
    /// # Safety
    /// The byte lock must be held, and no other reference to the inner state
    /// may exist.
    #[allow(clippy::mut_from_ref)]
    #[inline(always)]
    unsafe fn inner(&self) -> &mut CacheInner {
        // SAFETY: per the caller.
        unsafe { &mut *self.inner.get() }
    }

    fn sub_cached(&self, n: usize) {
        self.cached_bytes
            .store(self.cached_bytes.load(Relaxed).wrapping_sub(n), Relaxed);
    }

    fn add_cached(&self, n: usize) {
        self.cached_bytes
            .store(self.cached_bytes.load(Relaxed).wrapping_add(n), Relaxed);
    }
}

impl MagEntry {
    fn new(s: &Slot) -> Self {
        let bit = (s.idx & 63) as usize;
        MagEntry {
            addr: s.addr(),
            live: (s.live_word() as *const AtomicU64).map_addr(|a| a | (bit << BIT_SHIFT)),
        }
    }

    #[inline(always)]
    fn mark_live(self) -> bool {
        let bit = 1u64 << (self.live.addr() >> BIT_SHIFT);
        let w = self.live.map_addr(|a| a & ((1 << BIT_SHIFT) - 1));
        // SAFETY: the untagged pointer is the slot's live word, in immortal
        // metadata.
        let old = unsafe { &*w }.fetch_or(bit, Relaxed);
        old & bit == 0
    }
}

/// malloc for sizes up to CACHE_MAX: pops a slot of class `c` from the
/// calling thread's cache, else takes the slow path. Laid out so that only
/// `c` is live across the pthread_getspecific call.
#[inline(always)]
pub fn malloc_small(c: usize) -> *mut u8 {
    let p = current_raw();
    if p <= DEAD {
        return crate::alloc::small_slow(c);
    }
    // SAFETY: the key only holds null, DEAD or immortal caches.
    let cache = unsafe { &*core::ptr::with_exposed_provenance::<Cache>(p) };
    if !cache.lock.owner_lock() {
        return crate::alloc::small_slow(c);
    }
    // SAFETY: owner lock held.
    let inner = unsafe { cache.inner() };
    // SAFETY: c < NCACHED, since its size is at most CACHE_MAX.
    let m = unsafe { inner.mags.get_unchecked_mut(c) };
    if m.count == 0 {
        cache.lock.unlock();
        return crate::alloc::small_slow(c);
    }
    m.count -= 1;
    if m.count < m.low {
        m.low = m.count;
    }
    let i = MAG_START[c] as usize + m.count as usize;
    // SAFETY: i < MAG_START[c] + CACHE_CAP[c] <= CACHE_SLOTS.
    let e = *unsafe { inner.entries.get_unchecked(i) };
    cache.sub_cached(SIZES[c]);
    cache.lock.unlock();
    if !e.mark_live() {
        crate::crash::crash(c"aimalloc: corrupted cache");
    }
    vm::heap_ptr(e.addr)
}

/// free for a pointer at small-range offset `off`: validates the slot,
/// clears its live bit and pushes it into the calling thread's cache if it
/// can. Only `off` is live across the pthread_getspecific call.
#[inline(always)]
pub fn free_small(off: usize) {
    let p = current_raw();
    let Some(s) = span::slot_at(off) else {
        crate::crash::crash(c"aimalloc: invalid free");
    };
    let old = s.live_word().fetch_and(!s.bit(), Relaxed);
    if old & s.bit() == 0 {
        crate::crash::crash(c"aimalloc: double free");
    }
    if s.arena == 0 && s.class < NCACHED && p > DEAD {
        // SAFETY: the key only holds null, DEAD or immortal caches.
        let cache = unsafe { &*core::ptr::with_exposed_provenance::<Cache>(p) };
        if cache.lock.owner_lock() {
            // SAFETY: owner lock held.
            let inner = unsafe { cache.inner() };
            // SAFETY: s.class < NCACHED.
            let m = unsafe { inner.mags.get_unchecked_mut(s.class) };
            if m.count < m.cap {
                let i = MAG_START[s.class] as usize + m.count as usize;
                m.count += 1;
                // SAFETY: count < cap <= CACHE_CAP.
                *unsafe { inner.entries.get_unchecked_mut(i) } = MagEntry::new(&s);
                cache.add_cached(SIZES[s.class]);
                cache.lock.unlock();
                return;
            }
            cache.lock.unlock();
        }
    }
    free_small_slow(off)
}

#[cold]
#[inline(never)]
fn free_small_slow(off: usize) {
    match span::slot_at(off) {
        Some(s) => free_slow(s),
        None => crate::crash::crash(c"aimalloc: invalid free"),
    }
}

/// Pushes a freed slot of the default arena (live bit already cleared) into
/// the calling thread's cache. False if it must go to the bin.
#[inline(always)]
pub fn free_fast(s: &Slot) -> bool {
    let Some(cache) = current() else {
        return false;
    };
    if !cache.lock.owner_lock() {
        return false;
    }
    // SAFETY: owner lock held.
    let inner = unsafe { cache.inner() };
    // SAFETY: s.class < NCACHED, checked by the caller.
    let m = unsafe { inner.mags.get_unchecked_mut(s.class) };
    if m.count >= m.cap {
        cache.lock.unlock();
        return false;
    }
    let i = MAG_START[s.class] as usize + m.count as usize;
    m.count += 1;
    // SAFETY: count < cap <= CACHE_CAP.
    *unsafe { inner.entries.get_unchecked_mut(i) } = MagEntry::new(&s);
    cache.add_cached(SIZES[s.class]);
    cache.lock.unlock();
    true
}

/// Pops a slot of class `c` from the calling thread's cache, marking it
/// live. None on a miss.
#[inline(always)]
pub fn alloc_fast(c: usize) -> Option<*mut u8> {
    let cache = current()?;
    if !cache.lock.owner_lock() {
        return None;
    }
    // SAFETY: owner lock held.
    let inner = unsafe { cache.inner() };
    // SAFETY: c < NCACHED, checked by the caller's size test.
    let m = unsafe { inner.mags.get_unchecked_mut(c) };
    if m.count == 0 {
        cache.lock.unlock();
        return None;
    }
    m.count -= 1;
    if m.count < m.low {
        m.low = m.count;
    }
    let i = MAG_START[c] as usize + m.count as usize;
    // SAFETY: i < MAG_START[c] + CACHE_CAP[c] <= CACHE_SLOTS.
    let e = *unsafe { inner.entries.get_unchecked(i) };
    cache.sub_cached(SIZES[c]);
    cache.lock.unlock();
    if !e.mark_live() {
        crate::crash::crash(c"aimalloc: corrupted cache");
    }
    Some(vm::heap_ptr(e.addr))
}

/// Allocation miss: refills the magazine from the bin, creating the cache
/// first if the thread has none. Returns null when out of memory.
#[cold]
#[inline(never)]
pub fn alloc_slow(c: usize) -> *mut u8 {
    let cache = match current() {
        Some(cache) => Some(cache),
        None if current_raw() == 0 && KEY.load(Relaxed) != 0 => create(),
        None => None,
    };
    if let Some(cache) = cache {
        if cache.lock.owner_lock() {
            // SAFETY: owner lock held.
            let inner = unsafe { cache.inner() };
            let p = refill(cache, inner, c);
            cache.lock.unlock();
            if let Some(p) = p {
                return p;
            }
        }
    }
    alloc_direct(arena(0), c)
}

fn refill(cache: &Cache, inner: &mut CacheInner, c: usize) -> Option<*mut u8> {
    let m = &mut inner.mags[c];
    if m.count > 0 {
        return None;
    }
    if m.cap == 0 {
        m.misses += 1;
        if m.misses < SLOW_START {
            return None;
        }
        m.cap = SLOW_START.min(CACHE_CAP[c]);
    } else {
        m.cap = (m.cap * 2).min(CACHE_CAP[c]);
    }
    let want = (m.cap as usize / 2).max(1);
    let start = MAG_START[c] as usize;
    let mut n = 0;
    let entries = &mut inner.entries[start..start + CACHE_CAP[c] as usize];
    arena(0).take(c, want, |s| {
        entries[n] = MagEntry::new(&s);
        n += 1;
    });
    if n == 0 {
        return None;
    }
    let e = entries[n - 1];
    m.count = (n - 1) as u16;
    m.low = m.count;
    cache.add_cached((n - 1) * SIZES[c]);
    if !e.mark_live() {
        crate::crash::crash(c"aimalloc: corrupted cache");
    }
    slow_event(cache, inner);
    Some(vm::heap_ptr(e.addr))
}

/// Allocation without a cache: one slot straight from the bin.
pub fn alloc_direct(a: &arena::Arena, c: usize) -> *mut u8 {
    let mut out = None;
    a.take(c, 1, |s| out = Some(s));
    match out {
        Some(s) => {
            if s.live_word().fetch_or(s.bit(), Relaxed) & s.bit() != 0 {
                crate::crash::crash(c"aimalloc: corrupted bin");
            }
            vm::heap_ptr(s.addr())
        }
        None => core::ptr::null_mut(),
    }
}

/// Free miss: the magazine is full, or there is no cache. Flushes the older
/// half of the magazine to the bin along with the slot.
#[cold]
#[inline(never)]
pub fn free_slow(s: Slot) {
    if s.arena == 0 && s.class < NCACHED {
        if let Some(cache) = current() {
            if cache.lock.owner_lock() {
                // SAFETY: owner lock held.
                let inner = unsafe { cache.inner() };
                let m = &mut inner.mags[s.class];
                if m.cap > 0 && m.count >= m.cap {
                    let half = (m.count / 2).max(1);
                    flush(cache, inner, s.class, half as usize);
                }
                let m = &mut inner.mags[s.class];
                let pushed = m.count < m.cap;
                if pushed {
                    let i = MAG_START[s.class] as usize + m.count as usize;
                    m.count += 1;
                    inner.entries[i] = MagEntry::new(&s);
                    cache.add_cached(SIZES[s.class]);
                }
                slow_event(cache, inner);
                cache.lock.unlock();
                if pushed {
                    return;
                }
            }
        }
    }
    arena(s.arena).give(s.class, core::iter::once(s));
}

/// Secure profile: quarantines a freed, poisoned slot (live bit cleared),
/// through the calling thread's free buffer if it has one.
pub fn quarantine(s: Slot) {
    if let Some(cache) = current() {
        if cache.lock.owner_lock() {
            // SAFETY: owner lock held.
            let inner = unsafe { cache.inner() };
            inner.free_buf[inner.free_len] = s.addr();
            inner.free_len += 1;
            cache.add_cached(SIZES[s.class]);
            if inner.free_len == FREE_BUF {
                flush_free_buf(cache, inner);
            }
            cache.lock.unlock();
            return;
        }
    }
    arena(s.arena).quarantine(s.class, core::iter::once(s), |_| false);
}

fn flush_free_buf(cache: &Cache, inner: &mut CacheInner) {
    let base = vm::heap_base();
    let slot = |addr: usize| match span::slot_at(addr - base) {
        Some(s) => s,
        None => crate::crash::crash(c"aimalloc: corrupted cache"),
    };
    let n = inner.free_len;
    let buf = inner.free_buf;
    let mut keys = [0u32; FREE_BUF];
    for i in 0..n {
        let s = slot(buf[i]);
        keys[i] = ((s.arena as u32) << 8) | s.class as u32;
    }
    let mut bytes = 0usize;
    let mut kept = 0usize;
    for i in 0..n {
        let k = keys[i];
        if k == u32::MAX {
            continue;
        }
        let (a, c) = ((k >> 8) as usize, (k & 0xff) as usize);
        let mut count = 0;
        let group = (i..n).filter_map(|j| {
            if keys[j] != k {
                return None;
            }
            keys[j] = u32::MAX;
            count += 1;
            Some(slot(buf[j]))
        });
        // Slots leaving the quarantine refill the magazine first.
        let to_mag = |s: &Slot| {
            if a != 0 || c >= NCACHED {
                return false;
            }
            let m = &mut inner.mags[c];
            if m.count >= m.cap {
                return false;
            }
            inner.entries[MAG_START[c] as usize + m.count as usize] = MagEntry::new(s);
            m.count += 1;
            kept += SIZES[c];
            true
        };
        arena(a).quarantine(c, group, to_mag);
        bytes += count * SIZES[c];
    }
    inner.free_len = 0;
    cache.sub_cached(bytes);
    cache.add_cached(kept);
}

/// Returns the `n` oldest slots of a magazine to the bin.
fn flush(cache: &Cache, inner: &mut CacheInner, c: usize, n: usize) {
    let m = &mut inner.mags[c];
    let n = n.min(m.count as usize);
    if n == 0 {
        return;
    }
    let start = MAG_START[c] as usize;
    let count = m.count as usize;
    let ents = &mut inner.entries[start..start + count];
    let base = vm::heap_base();
    arena(0).give(
        c,
        ents[..n].iter().map(|e| match span::slot_at(e.addr - base) {
            Some(s) => s,
            None => crate::crash::crash(c"aimalloc: corrupted cache"),
        }),
    );
    ents.copy_within(n..count, 0);
    m.count = (count - n) as u16;
    m.low = m.low.min(m.count);
    cache.sub_cached(n * SIZES[c]);
}

fn flush_all(cache: &Cache, inner: &mut CacheInner) {
    if inner.free_len > 0 {
        flush_free_buf(cache, inner);
    }
    for c in 0..NCACHED {
        flush(cache, inner, c, CACHE_CAP[c] as usize);
    }
}

fn slow_event(cache: &Cache, inner: &mut CacheInner) {
    inner.events = inner.events.wrapping_add(1);
    if inner.events % GC_EVERY != 0 {
        return;
    }
    cache.epoch.store(EPOCH.load(Relaxed), Relaxed);
    for c in 0..NCACHED {
        let m = inner.mags[c];
        if m.low > 0 {
            flush(cache, inner, c, m.low.div_ceil(2) as usize);
            let m = &mut inner.mags[c];
            m.cap = (m.cap / 2).max(2.min(CACHE_CAP[c]));
        }
        let m = &mut inner.mags[c];
        m.low = m.count;
    }
}

fn cache_at(i: usize) -> &'static Cache {
    // SAFETY: registered caches are immortal.
    unsafe { &*fixed().caches[i].load(Acquire) }
}

#[cold]
fn create() -> Option<&'static Cache> {
    let mut head = REGISTRY.lock();
    let cache = if *head != 0 {
        let c = cache_at(*head as usize - 1);
        *head = c.next_free.load(Relaxed);
        c
    } else {
        let n = NCACHES.load(Relaxed);
        if n >= MAX_CACHES {
            return None;
        }
        let c = meta::alloc::<Cache>();
        c.index.store(n as u32, Relaxed);
        fixed().caches[n].store((c as *const Cache).cast_mut(), Release);
        NCACHES.store(n + 1, Release);
        c
    };
    cache.in_use.store(true, Relaxed);
    cache.epoch.store(EPOCH.load(Relaxed), Relaxed);
    drop(head);
    (cache as *const Cache).expose_provenance();
    set_current(cache);
    Some(cache)
}

unsafe extern "C" fn thread_exit(v: *mut c_void) {
    if v.addr() <= DEAD {
        return;
    }
    // SAFETY: the key only holds null, DEAD or immortal caches.
    let cache = unsafe { &*v.cast::<Cache>() };
    set_current(core::ptr::without_provenance(DEAD));
    while !cache.lock.owner_lock() {
        core::hint::spin_loop();
    }
    // SAFETY: owner lock held.
    flush_all(cache, unsafe { cache.inner() });
    // SAFETY: as above.
    let inner = unsafe { cache.inner() };
    for m in inner.mags.iter_mut() {
        *m = Mag {
            count: 0,
            cap: 0,
            low: 0,
            misses: 0,
        };
    }
    cache.lock.unlock();
    let mut head = REGISTRY.lock();
    cache.in_use.store(false, Relaxed);
    cache.next_free.store(*head, Relaxed);
    *head = cache.index.load(Relaxed) + 1;
}

/// Flushes caches of other threads. With `idle_only`, only those that took
/// no slow path for two purge epochs.
pub fn drain(idle_only: bool) {
    let epoch = EPOCH.fetch_add(1, Relaxed).wrapping_add(1);
    let me = current_raw();
    for i in 0..NCACHES.load(Acquire) {
        let cache = cache_at(i);
        if !cache.in_use.load(Relaxed) || cache.cached_bytes.load(Relaxed) == 0 {
            continue;
        }
        let mine = (cache as *const Cache).addr() == me;
        if idle_only && !mine && epoch.wrapping_sub(cache.epoch.load(Relaxed)) < 2 {
            continue;
        }
        let locked = if mine {
            cache.lock.owner_lock()
        } else {
            cache.lock.try_lock()
        };
        if locked {
            // SAFETY: byte lock held.
            flush_all(cache, unsafe { cache.inner() });
            cache.lock.unlock();
        }
    }
}

/// Bytes held in all thread caches.
pub fn cached_bytes() -> usize {
    let mut sum = 0usize;
    for i in 0..NCACHES.load(Acquire) {
        sum = sum.wrapping_add(cache_at(i).cached_bytes.load(Relaxed));
    }
    sum
}

pub fn lock_for_fork() {
    REGISTRY.force_lock();
}

pub fn unlock_after_fork(child: bool) {
    if child {
        REGISTRY.reinit_in_child();
    } else {
        REGISTRY.force_unlock();
    }
}

pub fn ncaches() -> usize {
    NCACHES.load(Relaxed)
}

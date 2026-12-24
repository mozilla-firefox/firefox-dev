/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! The allocation API, shared by the exported C entry points and the tests.

use crate::arena::{self, Arena, arena};
use crate::crash::crash;
use crate::size::*;
use crate::span;
use crate::sync::Lock;
use crate::sys;
use crate::tcache;
use crate::user::{self, CANARY, SECURE};
use crate::{huge, large, vm};
use core::sync::atomic::{AtomicU8, AtomicUsize, Ordering::*};

static INIT: AtomicU8 = AtomicU8::new(0);
static INIT_LOCK: Lock<()> = Lock::new(());
static INIT_OWNER: AtomicUsize = AtomicUsize::new(0);

const BOOTSTRAP_SIZE: usize = 64 * 1024;
#[repr(C, align(16))]
struct Bootstrap([u8; BOOTSTRAP_SIZE]);
static mut BOOTSTRAP: Bootstrap = Bootstrap([0; BOOTSTRAP_SIZE]);
static BOOTSTRAP_USED: AtomicUsize = AtomicUsize::new(0);

#[inline(always)]
fn ready() -> bool {
    INIT.load(Acquire) == 2
}

/// Initialises the allocator. Returns false on a reentrant call from inside
/// initialisation, which must then be served from the bootstrap buffer.
#[cold]
#[inline(never)]
fn init() -> bool {
    if ready() {
        return true;
    }
    let me = sys::thread_id();
    if INIT_OWNER.load(Relaxed) == me {
        return false;
    }
    INIT_LOCK.force_lock();
    if !ready() {
        INIT_OWNER.store(me, Relaxed);
        if !vm::init() {
            crash(c"aimalloc: cannot reserve address space");
        }
        if SECURE {
            user::init();
        }
        arena::init_default();
        if !tcache::init() {
            crash(c"aimalloc: pthread_key_create failed");
        }
        INIT_OWNER.store(0, Relaxed);
        INIT.store(2, Release);
        sys::register_fork_hooks(fork_prepare, fork_done);
    }
    INIT_LOCK.force_unlock();
    true
}

fn bootstrap_alloc(n: usize) -> *mut u8 {
    let n = n.max(1).next_multiple_of(16);
    let off = BOOTSTRAP_USED.fetch_add(n, Relaxed);
    if off + n > BOOTSTRAP_SIZE {
        return core::ptr::null_mut();
    }
    (&raw mut BOOTSTRAP).cast::<u8>().wrapping_add(off)
}

fn is_bootstrap(addr: usize) -> bool {
    addr.wrapping_sub((&raw const BOOTSTRAP).addr()) < BOOTSTRAP_SIZE
}

/// The size to look up a class for: room for the canary in slab classes.
#[inline(always)]
fn need(n: usize) -> usize {
    if n + CANARY <= SLAB_MAX {
        n + CANARY
    } else {
        n.max(SLAB_MAX + 1)
    }
}

/// Secure profile: seals a fresh slab slot of class `c` holding `n` bytes.
/// A zero-byte block holds one byte, since the macOS zone takes a usable
/// size of 0 to mean the pointer isn't ours.
#[inline(always)]
fn sealed(p: *mut u8, c: usize, n: usize) -> *mut u8 {
    if SECURE && !p.is_null() {
        // SAFETY: p is a fresh slot of SIZES[c] >= max(n, 1) + CANARY bytes.
        unsafe { user::seal(p, SIZES[c], n.max(1)) };
    }
    p
}

/// Secure profile: where a large block of `n` bytes starts in its slot.
#[inline(always)]
fn large_end(n: usize) -> Option<usize> {
    if SECURE { Some(n.max(1).next_multiple_of(16)) } else { None }
}

#[inline(always)]
pub fn malloc(n: usize) -> *mut u8 {
    if n <= CACHE_MAX - CANARY {
        let c = class_of(n + CANARY);
        return sealed(tcache::malloc_small(c), c, n);
    }
    alloc_in(None, n)
}

#[cold]
#[inline(never)]
pub(crate) fn small_slow(c: usize) -> *mut u8 {
    if !ready() && !init() {
        return bootstrap_alloc(SIZES[c]);
    }
    tcache::alloc_slow(c)
}

/// Allocates `n` bytes in `a` (None for the default arena).
#[inline(never)]
pub fn alloc_in(a: Option<&'static Arena>, n: usize) -> *mut u8 {
    if !ready() && !init() {
        return bootstrap_alloc(n);
    }
    let a = a.unwrap_or_else(|| arena(0));
    if n <= LARGE_MAX {
        let c = class_of(need(n));
        if is_slab(c) {
            return sealed(slab_alloc(a, c), c, n);
        }
        return vm::heap_ptr(large::alloc(a, c, large_end(n))).with_addr_or_null();
    }
    if n > isize::MAX as usize {
        return core::ptr::null_mut();
    }
    vm::heap_ptr(huge::alloc(a.idx(), n, PAGE, false)).with_addr_or_null()
}

#[inline(always)]
fn slab_alloc(a: &'static Arena, c: usize) -> *mut u8 {
    if c < NCACHED && a.idx() == 0 {
        if let Some(p) = tcache::alloc_fast(c) {
            return p;
        }
        return tcache::alloc_slow(c);
    }
    tcache::alloc_direct(a, c)
}

trait OrNull {
    fn with_addr_or_null(self) -> Self;
}

impl OrNull for *mut u8 {
    #[inline(always)]
    fn with_addr_or_null(self) -> Self {
        if self.addr() == 0 {
            core::ptr::null_mut()
        } else {
            self
        }
    }
}

pub fn calloc_in(a: Option<&'static Arena>, num: usize, size: usize) -> *mut u8 {
    let Some(n) = num.checked_mul(size) else {
        return core::ptr::null_mut();
    };
    let p = alloc_in(a, n);
    if !p.is_null() && (n <= SLAB_MAX - CANARY || (!SECURE && n <= LARGE_MAX)) {
        // SAFETY: p is a fresh block of at least n bytes. Huge blocks, and
        // large blocks in the secure profile, are fresh mappings, already
        // zero.
        unsafe { core::ptr::write_bytes(p, 0, n) };
    }
    p
}

pub fn calloc(num: usize, size: usize) -> *mut u8 {
    calloc_in(None, num, size)
}

/// Where a pointer passed to free/realloc lives.
enum Owner {
    Slab(span::Slot),
    Large(&'static large::Record),
    Huge(huge::Block),
    Foreign,
    Bootstrap,
}

#[inline(always)]
fn owner(addr: usize) -> Owner {
    let off = addr.wrapping_sub(vm::heap_base());
    if off < vm::SMALL_SIZE {
        match span::slot_at(off) {
            Some(s) => Owner::Slab(s),
            None => crash(c"aimalloc: invalid free"),
        }
    } else if off < vm::HUGE_OFFSET {
        match large::live_record(addr) {
            Some(r) => Owner::Large(r),
            None => owner_large_bad(addr),
        }
    } else if off < vm::HEAP_SIZE {
        match huge::lookup(addr) {
            Some(b) => Owner::Huge(b),
            None => crash(c"aimalloc: invalid free"),
        }
    } else if is_bootstrap(addr) {
        Owner::Bootstrap
    } else {
        Owner::Foreign
    }
}

#[cold]
fn owner_large_bad(addr: usize) -> ! {
    let off = addr - vm::heap_base() - vm::LARGE_OFFSET;
    match large::record_containing(off) {
        Some(r) if r.start.load(Relaxed) == addr => crash(c"aimalloc: double free"),
        _ => crash(c"aimalloc: invalid free"),
    }
}

#[inline(always)]
pub fn free(p: *mut u8) {
    if SECURE {
        return free_checked(p, None);
    }
    let off = p.addr().wrapping_sub(vm::heap_base());
    if off < vm::SMALL_SIZE {
        return tcache::free_small(off);
    }
    free_not_small(p)
}

#[cold]
#[inline(never)]
fn free_not_small(p: *mut u8) {
    if !p.is_null() {
        free_other(p, None)
    }
}

/// Frees `p`; with `expect`, crashes unless it belongs to that arena.
#[inline(always)]
pub fn free_checked(p: *mut u8, expect: Option<usize>) {
    let addr = p.addr();
    let off = addr.wrapping_sub(vm::heap_base());
    if off < vm::SMALL_SIZE {
        let Some(s) = span::slot_at(off) else {
            crash(c"aimalloc: invalid free");
        };
        if let Some(a) = expect {
            if a != s.arena {
                crash(c"aimalloc: arena mismatch");
            }
        }
        let old = s.live_word().fetch_and(!s.bit(), Relaxed);
        if old & s.bit() == 0 {
            crash(c"aimalloc: double free");
        }
        if SECURE {
            return free_secure(p, s);
        }
        if s.arena == 0 && s.class < NCACHED && tcache::free_fast(&s) {
            return;
        }
        return tcache::free_slow(s);
    }
    if addr == 0 {
        return;
    }
    free_other(p, expect)
}

/// Secure profile: checks the canary of a slot whose live bit was just
/// cleared, poisons it and quarantines it.
fn free_secure(p: *mut u8, s: span::Slot) {
    let size = SIZES[s.class];
    // SAFETY: the slot was live until we cleared its bit, so it is sealed
    // and now ours.
    unsafe {
        if user::sealed_len(p, size).is_none() {
            crash(c"aimalloc: heap overflow");
        }
        user::poison(p, size);
    }
    tcache::quarantine(s);
}

#[cold]
#[inline(never)]
fn free_other(p: *mut u8, expect: Option<usize>) {
    let addr = p.addr();
    let off = addr.wrapping_sub(vm::heap_base());
    if off < vm::HUGE_OFFSET {
        if let Some(a) = expect {
            match large::record_containing(off - vm::LARGE_OFFSET) {
                Some(r) if r.arena.load(Relaxed) as usize != a => {
                    crash(c"aimalloc: arena mismatch")
                }
                _ => {}
            }
        }
        large::free(addr)
    } else if off < vm::HEAP_SIZE {
        if let Some(a) = expect {
            if huge::lookup(addr).is_some_and(|b| b.arena != a) {
                crash(c"aimalloc: arena mismatch");
            }
        }
        huge::free(addr)
    } else if !is_bootstrap(addr) {
        crate::foreign_free(p)
    }
}

/// Usable size of a live block we own; 0 for anything else.
pub fn usable_size(p: *const u8) -> usize {
    let addr = p.addr();
    let off = addr.wrapping_sub(vm::heap_base());
    if off < vm::SMALL_SIZE {
        match span::slot_at(off) {
            Some(s) if s.live_word().load(Relaxed) & s.bit() != 0 => slab_len(p, s.class),
            _ => 0,
        }
    } else if off < vm::HUGE_OFFSET {
        large::live_record(addr).map_or(0, large::usable)
    } else if off < vm::HEAP_SIZE {
        huge::lookup(addr).map_or(0, |b| b.size)
    } else {
        0
    }
}

/// Bytes the caller may use in a live slot of class `c`.
#[inline(always)]
fn slab_len(p: *const u8, c: usize) -> usize {
    if !SECURE {
        return SIZES[c];
    }
    // SAFETY: the slot is live, so sealed.
    match unsafe { user::sealed_len(p, SIZES[c]) } {
        Some(n) => n,
        None => crash(c"aimalloc: heap overflow"),
    }
}

pub fn good_size(n: usize) -> usize {
    if n <= LARGE_MAX {
        let c = class_of(need(n));
        if is_slab(c) {
            SIZES[c] - CANARY
        } else if SECURE {
            n.max(1).next_multiple_of(16)
        } else {
            SIZES[c]
        }
    } else {
        page_round(n).unwrap_or(n)
    }
}

pub fn memalign_in(a: Option<&'static Arena>, align: usize, n: usize) -> *mut u8 {
    if !align.is_power_of_two() {
        return core::ptr::null_mut();
    }
    if align <= 16 {
        return alloc_in(a, n);
    }
    if !ready() && !init() {
        return core::ptr::null_mut();
    }
    let a = a.unwrap_or_else(|| arena(0));
    match class_for_aligned(need(n.max(1)), align) {
        Some(c) if is_slab(c) => sealed(slab_alloc(a, c), c, n),
        Some(c) => vm::heap_ptr(large::alloc(a, c, None)).with_addr_or_null(),
        None => {
            if n > isize::MAX as usize {
                return core::ptr::null_mut();
            }
            vm::heap_ptr(huge::alloc(a.idx(), n.max(1), align, false)).with_addr_or_null()
        }
    }
}

pub fn memalign(align: usize, n: usize) -> *mut u8 {
    memalign_in(None, align.max(size_of::<usize>()), n)
}

fn copy_free(p: *mut u8, old: usize, q: *mut u8, n: usize, expect: Option<usize>) -> *mut u8 {
    if !q.is_null() {
        // SAFETY: p has `old` readable bytes, q has at least n; they are
        // distinct blocks.
        unsafe { core::ptr::copy_nonoverlapping(p, q, old.min(n)) };
        free_checked(p, expect);
    }
    q
}

/// realloc, keeping the block in its arena. With `expect`, crashes unless
/// the block belongs to that arena.
pub fn realloc_in(expect: Option<&'static Arena>, p: *mut u8, n: usize) -> *mut u8 {
    if p.is_null() {
        return alloc_in(expect, n);
    }
    let addr = p.addr();
    let exp_idx = expect.map(|a| a.idx());
    let check = |owner_arena: usize| {
        if let Some(e) = exp_idx {
            if e != owner_arena {
                crash(c"aimalloc: arena mismatch");
            }
        }
    };
    match owner(addr) {
        Owner::Slab(s) => {
            check(s.arena);
            if s.live_word().load(Relaxed) & s.bit() == 0 {
                crash(c"aimalloc: double free");
            }
            let c = s.class;
            let old = slab_len(p, c);
            let m = need(n);
            if n != 0 && m <= SIZES[c] && (c == 0 || m > SIZES[c - 1]) {
                return sealed(p, c, n);
            }
            let q = alloc_in(Some(arena(s.arena)), n);
            copy_free(p, old, q, n, None)
        }
        Owner::Large(r) => {
            let a = r.arena.load(Relaxed) as usize;
            check(a);
            let c = r.class.load(Relaxed) as usize;
            let old = large::usable(r);
            if n != 0 && n <= old && n > SIZES[c - 1] && large_end(n).is_none_or(|e| e == old) {
                return p;
            }
            let q = if n > old {
                let target = if SECURE { n } else { n.max(old + old / 2) };
                if target > LARGE_MAX {
                    alloc_huge_room(a, n)
                } else {
                    alloc_in(Some(arena(a)), target)
                }
            } else {
                alloc_in(Some(arena(a)), n)
            };
            copy_free(p, old, q, n, None)
        }
        Owner::Huge(b) => {
            check(b.arena);
            if n > LARGE_MAX && huge::resize_in_place(addr, n) {
                return p;
            }
            let q = if n > LARGE_MAX {
                alloc_huge_room(b.arena, n)
            } else {
                alloc_in(Some(arena(b.arena)), n)
            };
            copy_free(p, b.size, q, n, None)
        }
        Owner::Bootstrap => {
            let q = alloc_in(expect, n);
            if !q.is_null() {
                let avail = BOOTSTRAP_SIZE - (addr - (&raw const BOOTSTRAP).addr());
                // SAFETY: both ranges are readable/writable for this length.
                unsafe { core::ptr::copy_nonoverlapping(p, q, avail.min(n)) };
            }
            q
        }
        Owner::Foreign => crate::foreign_realloc(p, n, expect),
    }
}

fn alloc_huge_room(a: usize, n: usize) -> *mut u8 {
    if n > isize::MAX as usize {
        return core::ptr::null_mut();
    }
    vm::heap_ptr(huge::alloc(a, n, PAGE, true)).with_addr_or_null()
}

pub fn realloc(p: *mut u8, n: usize) -> *mut u8 {
    realloc_in(None, p, n)
}

pub fn arena_from_id(id: u64) -> &'static Arena {
    if !ready() {
        init();
    }
    arena::from_id(id)
}

pub fn arena_create(p: &arena::ArenaParams) -> u64 {
    if !ready() {
        init();
    }
    arena::create(p)
}

pub fn arena_dispose(id: u64) {
    arena::dispose(id)
}

pub use arena::ArenaParams;

static FORK_PID: AtomicUsize = AtomicUsize::new(0);

pub fn prefork() {
    if !ready() {
        return;
    }
    arena::lock_for_fork();
    huge::lock_for_fork();
    large::lock_for_fork();
    span::lock_for_fork();
    tcache::lock_for_fork();
    crate::meta::lock_for_fork();
    FORK_PID.store(sys::process_id(), Relaxed);
}

extern "C" fn fork_prepare() {
    prefork()
}

extern "C" fn fork_done() {
    postfork()
}

pub fn postfork() {
    let pid = FORK_PID.swap(0, Relaxed);
    if pid == 0 {
        return;
    }
    let child = sys::process_id() != pid;
    crate::meta::unlock_after_fork(child);
    tcache::unlock_after_fork(child);
    span::unlock_after_fork(child);
    large::unlock_after_fork(child);
    huge::unlock_after_fork(child);
    arena::unlock_after_fork(child);
}

pub fn is_ready() -> bool {
    ready()
}

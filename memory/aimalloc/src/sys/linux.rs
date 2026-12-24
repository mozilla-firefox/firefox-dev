/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Linux and Android (glibc and bionic, 64-bit). The constants are checked
//! against the system headers by static_asserts in
//! memory/build/alt/aimalloc_glue.cpp.

use core::ffi::{c_int, c_long, c_uint, c_void};
use core::sync::atomic::{AtomicU32, Ordering::*};

pub type RawLock = u32;

const PROT_NONE: c_int = 0;
const PROT_READ: c_int = 1;
const PROT_WRITE: c_int = 2;
const MAP_PRIVATE: c_int = 0x2;
const MAP_FIXED: c_int = 0x10;
const MAP_ANONYMOUS: c_int = 0x20;
const MAP_NORESERVE: c_int = 0x4000;
const MADV_DONTNEED: c_int = 4;
const CLOCK_MONOTONIC: c_int = 1;
#[cfg(target_os = "android")]
const SC_PAGESIZE: c_int = 0x27;
#[cfg(not(target_os = "android"))]
const SC_PAGESIZE: c_int = 30;
const FUTEX_WAIT_PRIVATE: c_int = 128;
const FUTEX_WAKE_PRIVATE: c_int = 129;
#[cfg(target_arch = "x86_64")]
const SYS_FUTEX: c_long = 202;
#[cfg(target_arch = "x86_64")]
const SYS_GETRANDOM: c_long = 318;
#[cfg(target_arch = "aarch64")]
const SYS_FUTEX: c_long = 98;
#[cfg(target_arch = "aarch64")]
const SYS_GETRANDOM: c_long = 278;

#[repr(C)]
struct Timespec {
    sec: i64,
    nsec: i64,
}

unsafe extern "C" {
    fn mmap(
        addr: *mut c_void,
        len: usize,
        prot: c_int,
        flags: c_int,
        fd: c_int,
        off: i64,
    ) -> *mut c_void;
    fn madvise(addr: *mut c_void, len: usize, advice: c_int) -> c_int;
    fn pthread_key_create(
        key: *mut c_uint,
        dtor: Option<unsafe extern "C" fn(*mut c_void)>,
    ) -> c_int;
    fn pthread_getspecific(key: c_uint) -> *mut c_void;
    fn pthread_setspecific(key: c_uint, value: *const c_void) -> c_int;
    fn pthread_self() -> usize;
    fn pthread_atfork(
        prepare: Option<extern "C" fn()>,
        parent: Option<extern "C" fn()>,
        child: Option<extern "C" fn()>,
    ) -> c_int;
    fn syscall(n: c_long, ...) -> c_long;
    fn clock_gettime(clock: c_int, ts: *mut Timespec) -> c_int;
    fn getpid() -> c_int;
    fn sysconf(name: c_int) -> c_long;
    pub fn abort() -> !;
    fn write(fd: c_int, buf: *const c_void, n: usize) -> isize;
}

fn futex(l: &AtomicU32, op: c_int, val: u32) {
    // SAFETY: a futex call on a live u32; no timeout.
    unsafe { syscall(SYS_FUTEX, l.as_ptr(), op, val, core::ptr::null::<c_void>()) };
}

/// # Safety
/// `l` must point to a lock that lives as long as it is held.
#[inline]
pub unsafe fn lock(l: *mut RawLock) {
    // SAFETY: per the caller; all accesses to the lock word are atomic.
    let a = unsafe { AtomicU32::from_ptr(l) };
    if a.compare_exchange(0, 1, Acquire, Relaxed).is_ok() {
        return;
    }
    lock_slow(a)
}

#[cold]
fn lock_slow(a: &AtomicU32) {
    for _ in 0..100 {
        if a.load(Relaxed) == 0 && a.compare_exchange(0, 1, Acquire, Relaxed).is_ok() {
            return;
        }
        core::hint::spin_loop();
    }
    // 2: locked, maybe with waiters.
    while a.swap(2, Acquire) != 0 {
        futex(a, FUTEX_WAIT_PRIVATE, 2);
    }
}

/// # Safety
/// The calling thread must hold `l`.
#[inline]
pub unsafe fn unlock(l: *mut RawLock) {
    // SAFETY: per the caller.
    let a = unsafe { AtomicU32::from_ptr(l) };
    if a.swap(0, Release) == 2 {
        futex(a, FUTEX_WAKE_PRIVATE, 1);
    }
}

/// # Safety
/// As for `lock`.
#[inline]
pub unsafe fn try_lock(l: *mut RawLock) -> bool {
    // SAFETY: per the caller.
    let a = unsafe { AtomicU32::from_ptr(l) };
    a.compare_exchange(0, 1, Acquire, Relaxed).is_ok()
}

pub fn page_size() -> usize {
    // SAFETY: no pointers.
    unsafe { sysconf(SC_PAGESIZE) as usize }
}

fn map(p: *mut c_void, len: usize, prot: c_int, flags: c_int) -> *mut u8 {
    // SAFETY: an anonymous mapping; with MAP_FIXED the caller owns the range.
    let r = unsafe { mmap(p, len, prot, MAP_PRIVATE | MAP_ANONYMOUS | flags, -1, 0) };
    if r.addr() == usize::MAX {
        core::ptr::null_mut()
    } else {
        r.cast()
    }
}

pub fn reserve(hint: usize, len: usize) -> *mut u8 {
    map(
        core::ptr::with_exposed_provenance_mut(hint),
        len,
        PROT_NONE,
        MAP_NORESERVE,
    )
}

/// # Safety
/// `p..p + len` must be part of our reservation that the caller owns.
pub unsafe fn commit(p: *mut u8, len: usize) -> bool {
    !map(p.cast(), len, PROT_READ | PROT_WRITE, MAP_FIXED).is_null()
}

/// # Safety
/// As for `commit`.
pub unsafe fn decommit(p: *mut u8, len: usize) -> bool {
    !map(p.cast(), len, PROT_NONE, MAP_FIXED | MAP_NORESERVE).is_null()
}

/// The metadata range is mostly untouched, so it isn't charged against the
/// commit limit.
///
/// # Safety
/// As for `commit`.
pub unsafe fn map_meta(p: *mut u8, len: usize) -> bool {
    !map(
        p.cast(),
        len,
        PROT_READ | PROT_WRITE,
        MAP_FIXED | MAP_NORESERVE,
    )
    .is_null()
}

pub fn meta_commit(_: *mut u8, _: usize) -> bool {
    true
}

/// MADV_DONTNEED drops the pages from RSS at once (MADV_FREE would leave them
/// counted until memory pressure); they read as zero afterwards.
///
/// # Safety
/// The caller owns these pages and nothing uses them.
pub unsafe fn purge(p: *mut u8, len: usize) {
    // SAFETY: per the caller.
    unsafe { madvise(p.cast(), len, MADV_DONTNEED) };
}

/// # Safety
/// The caller owns these pages.
pub unsafe fn reuse(_: *mut u8, _: usize) {}

/// Fills `len` (at most 256) bytes at `buf` with random bytes, or with
/// clock and address bits if getrandom is unavailable.
pub fn random(buf: *mut u8, len: usize) {
    // SAFETY: the caller passes a writable buffer.
    let n = unsafe { syscall(SYS_GETRANDOM, buf, len, 0 as c_uint) };
    if n == len as c_long {
        return;
    }
    let mut x = now_ns() ^ (buf.addr() as u64).rotate_left(32) ^ 0x9e37_79b9_7f4a_7c15;
    for i in 0..len {
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        // SAFETY: i < len.
        unsafe { *buf.add(i) = x as u8 };
    }
}

pub fn now_ns() -> u64 {
    let mut ts = Timespec { sec: 0, nsec: 0 };
    // SAFETY: ts is a valid out pointer.
    unsafe { clock_gettime(CLOCK_MONOTONIC, &mut ts) };
    ts.sec as u64 * 1_000_000_000 + ts.nsec as u64
}

pub fn process_id() -> usize {
    // SAFETY: no arguments.
    unsafe { getpid() as usize }
}

pub fn thread_id() -> usize {
    // SAFETY: no arguments.
    unsafe { pthread_self() }
}

/// A thread-local slot whose non-null value is passed to `dtor` when its
/// thread exits.
pub fn key_create(dtor: unsafe extern "C" fn(*mut c_void)) -> Option<usize> {
    let mut k: c_uint = 0;
    // SAFETY: k is a valid out pointer.
    (unsafe { pthread_key_create(&mut k, Some(dtor)) } == 0).then_some(k as usize)
}

#[inline(always)]
pub fn key_get(k: usize) -> *mut c_void {
    // SAFETY: k came from key_create.
    unsafe { pthread_getspecific(k as c_uint) }
}

pub fn key_set(k: usize, v: *const c_void) {
    // SAFETY: k came from key_create.
    unsafe { pthread_setspecific(k as c_uint, v) };
}

pub fn write_stderr(b: &[u8]) {
    // SAFETY: b is readable for its length.
    unsafe { write(2, b.as_ptr().cast(), b.len()) };
}

/// Runs `prefork` before fork() and `postfork` after it in parent and child.
pub fn register_fork_hooks(prefork: extern "C" fn(), postfork: extern "C" fn()) {
    // SAFETY: plain function pointers.
    unsafe { pthread_atfork(Some(prefork), Some(postfork), Some(postfork)) };
}

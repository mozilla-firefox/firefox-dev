/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! macOS. The constants are checked against the SDK headers by
//! static_asserts in memory/build/alt/aimalloc_glue.cpp.

use core::ffi::{c_int, c_void};

pub type RawLock = u32;

const PROT_NONE: c_int = 0;
const PROT_READ: c_int = 1;
const PROT_WRITE: c_int = 2;
const MAP_PRIVATE: c_int = 0x2;
const MAP_FIXED: c_int = 0x10;
const MAP_ANON: c_int = 0x1000;
const MADV_FREE_REUSABLE: c_int = 7;
const MADV_FREE_REUSE: c_int = 8;
const CLOCK_UPTIME_RAW: u32 = 8;
const SC_PAGESIZE: c_int = 29;
const OS_UNFAIR_LOCK_DATA_SYNCHRONIZATION: u32 = 0x0001_0000;
const OS_UNFAIR_LOCK_ADAPTIVE_SPIN: u32 = 0x0004_0000;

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
        key: *mut usize,
        dtor: Option<unsafe extern "C" fn(*mut c_void)>,
    ) -> c_int;
    fn pthread_getspecific(key: usize) -> *mut c_void;
    fn pthread_setspecific(key: usize, value: *const c_void) -> c_int;
    fn pthread_self() -> usize;
    fn os_unfair_lock_lock_with_options(lock: *mut u32, options: u32);
    fn os_unfair_lock_unlock(lock: *mut u32);
    fn os_unfair_lock_trylock(lock: *mut u32) -> bool;
    fn getentropy(buf: *mut c_void, len: usize) -> c_int;
    fn clock_gettime_nsec_np(clock: u32) -> u64;
    fn getpid() -> c_int;
    fn sysconf(name: c_int) -> isize;
    pub fn abort() -> !;
    fn write(fd: c_int, buf: *const c_void, n: usize) -> isize;
}

/// # Safety
/// `l` must point to a lock that lives as long as it is held.
#[inline]
pub unsafe fn lock(l: *mut RawLock) {
    // SAFETY: per the caller.
    unsafe {
        os_unfair_lock_lock_with_options(
            l,
            OS_UNFAIR_LOCK_DATA_SYNCHRONIZATION | OS_UNFAIR_LOCK_ADAPTIVE_SPIN,
        )
    }
}

/// # Safety
/// The calling thread must hold `l`.
#[inline]
pub unsafe fn unlock(l: *mut RawLock) {
    // SAFETY: per the caller.
    unsafe { os_unfair_lock_unlock(l) }
}

/// # Safety
/// As for `lock`.
#[inline]
pub unsafe fn try_lock(l: *mut RawLock) -> bool {
    // SAFETY: per the caller.
    unsafe { os_unfair_lock_trylock(l) }
}

pub fn page_size() -> usize {
    // SAFETY: no pointers.
    unsafe { sysconf(SC_PAGESIZE) as usize }
}

fn map(p: *mut c_void, len: usize, prot: c_int, flags: c_int) -> *mut u8 {
    // SAFETY: an anonymous mapping; with MAP_FIXED the caller owns the range.
    let r = unsafe { mmap(p, len, prot, MAP_PRIVATE | MAP_ANON | flags, -1, 0) };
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
        0,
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
    !map(p.cast(), len, PROT_NONE, MAP_FIXED).is_null()
}

/// # Safety
/// As for `commit`.
pub unsafe fn map_meta(p: *mut u8, len: usize) -> bool {
    // SAFETY: per the caller.
    unsafe { commit(p, len) }
}

pub fn meta_commit(_: *mut u8, _: usize) -> bool {
    true
}

/// Free pages leave phys_footprint at once.
///
/// # Safety
/// The caller owns these pages and nothing uses them.
pub unsafe fn purge(p: *mut u8, len: usize) {
    // SAFETY: per the caller.
    unsafe { madvise(p.cast(), len, MADV_FREE_REUSABLE) };
}

/// # Safety
/// The caller owns these pages.
pub unsafe fn reuse(p: *mut u8, len: usize) {
    // SAFETY: per the caller.
    unsafe { madvise(p.cast(), len, MADV_FREE_REUSE) };
}

/// Fills `len` (at most 256) bytes at `buf` with random bytes.
pub fn random(buf: *mut u8, len: usize) {
    // SAFETY: the caller passes a writable buffer.
    unsafe { getentropy(buf.cast(), len) };
}

pub fn now_ns() -> u64 {
    // SAFETY: no pointers; does not allocate.
    unsafe { clock_gettime_nsec_np(CLOCK_UPTIME_RAW) }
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
    let mut k = 0;
    // SAFETY: k is a valid out pointer.
    (unsafe { pthread_key_create(&mut k, Some(dtor)) } == 0).then_some(k)
}

#[inline(always)]
pub fn key_get(k: usize) -> *mut c_void {
    // SAFETY: k came from key_create.
    unsafe { pthread_getspecific(k) }
}

pub fn key_set(k: usize, v: *const c_void) {
    // SAFETY: k came from key_create.
    unsafe { pthread_setspecific(k, v) };
}

pub fn write_stderr(b: &[u8]) {
    // SAFETY: b is readable for its length.
    unsafe { write(2, b.as_ptr().cast(), b.len()) };
}

/// libSystem calls the exported _malloc_prefork/_malloc_postfork through
/// mozglue's zone.
pub fn register_fork_hooks(_: extern "C" fn(), _: extern "C" fn()) {}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Hand-written libSystem declarations. The constants are checked against the
//! SDK headers by static_asserts in memory/build/alt/aimalloc_glue.cpp.

#![allow(non_camel_case_types)]

use core::ffi::{c_int, c_void};

pub type pthread_key_t = usize;

pub const PROT_NONE: c_int = 0;
pub const PROT_READ: c_int = 1;
pub const PROT_WRITE: c_int = 2;
pub const MAP_PRIVATE: c_int = 0x2;
pub const MAP_FIXED: c_int = 0x10;
pub const MAP_ANON: c_int = 0x1000;
pub const MADV_FREE_REUSABLE: c_int = 7;
pub const MADV_FREE_REUSE: c_int = 8;
pub const CLOCK_UPTIME_RAW: u32 = 8;
pub const SC_PAGESIZE: c_int = 29;
pub const OS_UNFAIR_LOCK_DATA_SYNCHRONIZATION: u32 = 0x0001_0000;
pub const OS_UNFAIR_LOCK_ADAPTIVE_SPIN: u32 = 0x0004_0000;

pub fn map_failed(p: *mut c_void) -> bool {
    p.addr() == usize::MAX
}

unsafe extern "C" {
    pub fn mmap(
        addr: *mut c_void,
        len: usize,
        prot: c_int,
        flags: c_int,
        fd: c_int,
        off: i64,
    ) -> *mut c_void;
    pub fn madvise(addr: *mut c_void, len: usize, advice: c_int) -> c_int;
    pub fn mprotect(addr: *mut c_void, len: usize, prot: c_int) -> c_int;
    pub fn pthread_key_create(
        key: *mut pthread_key_t,
        dtor: Option<unsafe extern "C" fn(*mut c_void)>,
    ) -> c_int;
    pub fn pthread_getspecific(key: pthread_key_t) -> *mut c_void;
    pub fn pthread_setspecific(key: pthread_key_t, value: *const c_void) -> c_int;
    pub fn pthread_self() -> usize;
    pub fn os_unfair_lock_lock_with_options(lock: *mut u32, options: u32);
    pub fn os_unfair_lock_unlock(lock: *mut u32);
    pub fn os_unfair_lock_trylock(lock: *mut u32) -> bool;
    pub fn getentropy(buf: *mut c_void, len: usize) -> c_int;
    pub fn clock_gettime_nsec_np(clock: u32) -> u64;
    pub fn getpid() -> c_int;
    pub fn sysconf(name: c_int) -> isize;
    pub fn abort() -> !;
}

pub fn now_ns() -> u64 {
    // SAFETY: no arguments, does not allocate.
    unsafe { clock_gettime_nsec_np(CLOCK_UPTIME_RAW) }
}

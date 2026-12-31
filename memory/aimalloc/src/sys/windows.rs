/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Windows (64-bit). Memory is reserved once and committed per span, slot,
//! huge block and metadata chunk, so the commit charge follows what is used.
//! Purging decommits. The glue provides the thread-local slot and the OS
//! random bytes.

use core::ffi::c_void;
use core::sync::atomic::{AtomicPtr, AtomicU64, AtomicUsize, Ordering::Acquire, Ordering::Relaxed, Ordering::Release};

pub type RawLock = usize;

const MEM_COMMIT: u32 = 0x1000;
const MEM_RESERVE: u32 = 0x2000;
const MEM_DECOMMIT: u32 = 0x4000;
const PAGE_NOACCESS: u32 = 0x01;
const PAGE_READWRITE: u32 = 0x04;
const FLS_OUT_OF_INDEXES: u32 = u32::MAX;
const STD_ERROR_HANDLE: u32 = -12i32 as u32;

#[repr(C)]
struct SystemInfo {
    oem_id: u32,
    page_size: u32,
    min_address: *mut c_void,
    max_address: *mut c_void,
    active_processor_mask: usize,
    number_of_processors: u32,
    processor_type: u32,
    allocation_granularity: u32,
    processor_level: u16,
    processor_revision: u16,
}

unsafe extern "system" {
    fn VirtualAlloc(addr: *mut c_void, size: usize, ty: u32, prot: u32) -> *mut c_void;
    fn VirtualFree(addr: *mut c_void, size: usize, ty: u32) -> i32;
    fn WaitOnAddress(addr: *const c_void, cmp: *const c_void, size: usize, ms: u32) -> i32;
    fn WakeByAddressSingle(addr: *const c_void);
    fn FlsAlloc(callback: Option<unsafe extern "system" fn(*mut c_void)>) -> u32;
    fn FlsSetValue(index: u32, value: *const c_void) -> i32;
    fn QueryPerformanceCounter(count: *mut i64) -> i32;
    fn QueryPerformanceFrequency(freq: *mut i64) -> i32;
    fn GetCurrentThreadId() -> u32;
    fn GetCurrentProcessId() -> u32;
    fn GetStdHandle(which: u32) -> *mut c_void;
    fn WriteFile(
        file: *mut c_void,
        buf: *const c_void,
        len: u32,
        written: *mut u32,
        overlapped: *mut c_void,
    ) -> i32;
    fn GetSystemInfo(info: *mut SystemInfo);
}

unsafe extern "C" {
    pub fn abort() -> !;
    fn aim_tls_get() -> *mut c_void;
    fn aim_tls_set(v: *const c_void);
    fn aim_os_random(buf: *mut c_void, len: usize) -> bool;
}

/// # Safety
/// `l` must point to a lock that lives as long as it is held.
#[inline]
pub unsafe fn lock(l: *mut RawLock) {
    let a = unsafe { AtomicUsize::from_ptr(l) };
    if a.compare_exchange(0, 1, Acquire, Relaxed).is_ok() {
        return;
    }
    lock_slow(a)
}

#[cold]
fn lock_slow(a: &AtomicUsize) {
    for _ in 0..100 {
        if a.load(Relaxed) == 0 && a.compare_exchange(0, 1, Acquire, Relaxed).is_ok() {
            return;
        }
        core::hint::spin_loop();
    }
    let two: usize = 2;
    while a.swap(2, Acquire) != 0 {
        unsafe {
            WaitOnAddress(
                a.as_ptr().cast(),
                (&two as *const usize).cast(),
                size_of::<usize>(),
                u32::MAX,
            )
        };
    }
}

/// # Safety
/// The calling thread must hold `l`.
#[inline]
pub unsafe fn unlock(l: *mut RawLock) {
    let a = unsafe { AtomicUsize::from_ptr(l) };
    if a.swap(0, Release) == 2 {
        unsafe { WakeByAddressSingle(a.as_ptr().cast()) };
    }
}

/// # Safety
/// As for `lock`.
#[inline]
pub unsafe fn try_lock(l: *mut RawLock) -> bool {
    let a = unsafe { AtomicUsize::from_ptr(l) };
    a.compare_exchange(0, 1, Acquire, Relaxed).is_ok()
}

pub fn page_size() -> usize {
    // SAFETY: SystemInfo is plain data, and info a valid out pointer.
    let info = unsafe {
        let mut info: SystemInfo = core::mem::zeroed();
        GetSystemInfo(&mut info);
        info
    };
    info.page_size as usize
}

pub fn reserve(hint: usize, len: usize) -> *mut u8 {
    // SAFETY: a fresh reservation.
    unsafe {
        VirtualAlloc(
            core::ptr::with_exposed_provenance_mut(hint),
            len,
            MEM_RESERVE,
            PAGE_NOACCESS,
        )
        .cast()
    }
}

/// Commits pages. Pages that were decommitted (or never committed) come back
/// zeroed; the callers only commit those.
///
/// # Safety
/// `p..p + len` must be part of our reservation that the caller owns.
pub unsafe fn commit(p: *mut u8, len: usize) -> bool {
    // SAFETY: per the caller.
    !unsafe { VirtualAlloc(p.cast(), len, MEM_COMMIT, PAGE_READWRITE) }.is_null()
}

/// # Safety
/// As for `commit`.
pub unsafe fn decommit(p: *mut u8, len: usize) -> bool {
    // SAFETY: per the caller.
    unsafe { VirtualFree(p.cast(), len, MEM_DECOMMIT) != 0 }
}

/// The metadata range is committed as it is used (`meta_commit`).
///
/// # Safety
/// As for `commit`.
pub unsafe fn map_meta(_: *mut u8, _: usize) -> bool {
    true
}

pub fn meta_commit(p: *mut u8, len: usize) -> bool {
    // SAFETY: the metadata range is ours; committing is idempotent.
    unsafe { commit(p, len) }
}

/// # Safety
/// The caller owns these pages and nothing uses them.
pub unsafe fn purge(p: *mut u8, len: usize) {
    // SAFETY: per the caller.
    unsafe { decommit(p, len) };
}

/// # Safety
/// The caller owns these pages.
pub unsafe fn reuse(p: *mut u8, len: usize) {
    // SAFETY: per the caller.
    if !unsafe { commit(p, len) } {
        crate::crash::crash(c"aimalloc: out of memory");
    }
}

/// Fills `len` (at most 256) bytes at `buf` with random bytes (through
/// mfbt's GenerateRandomBytesFromOS, since advapi32 is delay-loaded), or with
/// clock and address bits if that fails.
pub fn random(buf: *mut u8, len: usize) {
    // SAFETY: the caller passes a writable buffer.
    if unsafe { aim_os_random(buf.cast(), len) } {
        return;
    }
    let mut x = now_ns() ^ (buf.addr() as u64).rotate_left(32) ^ thread_id() as u64;
    for i in 0..len {
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        // SAFETY: i < len.
        unsafe { *buf.add(i) = x as u8 };
    }
}

static QPC_FREQ: AtomicU64 = AtomicU64::new(0);

pub fn now_ns() -> u64 {
    let mut f = QPC_FREQ.load(Relaxed);
    if f == 0 {
        let mut v = 0i64;
        // SAFETY: v is a valid out pointer.
        unsafe { QueryPerformanceFrequency(&mut v) };
        f = (v as u64).max(1);
        QPC_FREQ.store(f, Relaxed);
    }
    let mut c = 0i64;
    // SAFETY: c is a valid out pointer.
    unsafe { QueryPerformanceCounter(&mut c) };
    (c as u64 as u128 * 1_000_000_000 / f as u128) as u64
}

pub fn process_id() -> usize {
    // SAFETY: no arguments.
    unsafe { GetCurrentProcessId() as usize }
}

pub fn thread_id() -> usize {
    // SAFETY: no arguments.
    unsafe { GetCurrentThreadId() as usize }
}

static DTOR: AtomicPtr<c_void> = AtomicPtr::new(core::ptr::null_mut());

unsafe extern "system" fn fls_callback(v: *mut c_void) {
    let d = DTOR.load(Relaxed);
    if !d.is_null() && !v.is_null() {
        // SAFETY: DTOR only holds the function key_create was given.
        let f: unsafe extern "C" fn(*mut c_void) = unsafe { core::mem::transmute(d) };
        // SAFETY: as the destructor's contract.
        unsafe { f(v) };
    }
}

/// A thread-local slot whose non-null value is passed to `dtor` when its
/// thread exits. One per process. The value lives in a C++ thread_local in
/// the glue (FlsGetValue/TlsGetValue may reset the thread's last error); an
/// FLS slot holds a copy for the exit callback.
pub fn key_create(dtor: unsafe extern "C" fn(*mut c_void)) -> Option<usize> {
    DTOR.store(dtor as *mut c_void, Relaxed);
    // SAFETY: fls_callback has the FLS callback ABI.
    let k = unsafe { FlsAlloc(Some(fls_callback)) };
    (k != FLS_OUT_OF_INDEXES).then_some(k as usize)
}

#[inline(always)]
pub fn key_get(_: usize) -> *mut c_void {
    // SAFETY: reads the calling thread's slot.
    unsafe { aim_tls_get() }
}

pub fn key_set(k: usize, v: *const c_void) {
    // SAFETY: k came from key_create; writes the calling thread's slots.
    unsafe {
        aim_tls_set(v);
        FlsSetValue(k as u32, v);
    }
}

pub fn write_stderr(b: &[u8]) {
    let mut n = 0u32;
    // SAFETY: b is readable for its length; n is a valid out pointer.
    unsafe {
        let h = GetStdHandle(STD_ERROR_HANDLE);
        if !h.is_null() && h.addr() != usize::MAX {
            WriteFile(h, b.as_ptr().cast(), b.len() as u32, &mut n, core::ptr::null_mut());
        }
    }
}

/// No fork on Windows.
pub fn register_fork_hooks(_: extern "C" fn(), _: extern "C" fn()) {}

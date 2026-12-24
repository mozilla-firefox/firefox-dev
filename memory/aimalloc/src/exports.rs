/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! The C entry points. mozmemory_wrap.h names the malloc family unprefixed,
//! except on Windows where it is je_* (mozglue.def exports those as malloc
//! etc.). On Windows the glue wraps the moz_arena_* functions so that they
//! are dllexported. The rest of the mozmemory API is in
//! memory/build/alt/aimalloc_glue.cpp and reaches the aim_* functions below.

use crate::size::PAGE;
use crate::stats::{AimBinStats, AimPtrInfo, AimStats, NUM_BINS};
use core::ffi::{c_int, c_void};

const EINVAL: c_int = 22;
const ENOMEM: c_int = 12;

type ArenaId = usize;

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_malloc"))]
pub extern "C" fn malloc(n: usize) -> *mut c_void {
    crate::malloc(n).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_calloc"))]
pub extern "C" fn calloc(num: usize, size: usize) -> *mut c_void {
    crate::calloc(num, size).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_realloc"))]
pub unsafe extern "C" fn realloc(p: *mut c_void, n: usize) -> *mut c_void {
    crate::realloc(p.cast(), n).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_free"))]
pub unsafe extern "C" fn free(p: *mut c_void) {
    crate::free(p.cast())
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_memalign"))]
pub extern "C" fn memalign(align: usize, n: usize) -> *mut c_void {
    crate::memalign(align, n).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_posix_memalign"))]
pub unsafe extern "C" fn posix_memalign(out: *mut *mut c_void, align: usize, n: usize) -> c_int {
    if align < size_of::<usize>() || !align.is_power_of_two() {
        return EINVAL;
    }
    let p = crate::memalign(align, n);
    if p.is_null() {
        return ENOMEM;
    }
    // SAFETY: the caller passes a valid out pointer.
    unsafe { *out = p.cast() };
    0
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_aligned_alloc"))]
pub extern "C" fn aligned_alloc(align: usize, n: usize) -> *mut c_void {
    if !align.is_power_of_two() || n % align != 0 {
        return core::ptr::null_mut();
    }
    crate::memalign(align, n).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_valloc"))]
pub extern "C" fn valloc(n: usize) -> *mut c_void {
    crate::memalign(PAGE, n).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_malloc_usable_size"))]
pub unsafe extern "C" fn malloc_usable_size(p: *const c_void) -> usize {
    crate::usable_size(p.cast())
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "je_malloc_good_size"))]
pub extern "C" fn malloc_good_size(n: usize) -> usize {
    crate::good_size(n)
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "aim_win_moz_arena_malloc"))]
pub extern "C" fn moz_arena_malloc(id: ArenaId, n: usize) -> *mut c_void {
    crate::alloc_in(Some(crate::arena_from_id(id as u64)), n).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "aim_win_moz_arena_calloc"))]
pub extern "C" fn moz_arena_calloc(id: ArenaId, num: usize, size: usize) -> *mut c_void {
    crate::calloc_in(Some(crate::arena_from_id(id as u64)), num, size).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "aim_win_moz_arena_realloc"))]
pub unsafe extern "C" fn moz_arena_realloc(id: ArenaId, p: *mut c_void, n: usize) -> *mut c_void {
    crate::realloc_in(Some(crate::arena_from_id(id as u64)), p.cast(), n).cast()
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "aim_win_moz_arena_free"))]
pub unsafe extern "C" fn moz_arena_free(id: ArenaId, p: *mut c_void) {
    let a = crate::arena_from_id(id as u64);
    crate::free_checked(p.cast(), Some(a.idx()))
}

#[cfg_attr(not(windows), unsafe(no_mangle))]
#[cfg_attr(windows, unsafe(export_name = "aim_win_moz_arena_memalign"))]
pub extern "C" fn moz_arena_memalign(id: ArenaId, align: usize, n: usize) -> *mut c_void {
    crate::memalign_in(
        Some(crate::arena_from_id(id as u64)),
        align.max(size_of::<usize>()),
        n,
    )
    .cast()
}

#[cfg(target_os = "macos")]
#[unsafe(no_mangle)]
pub extern "C" fn _malloc_prefork() {
    crate::prefork()
}

#[cfg(target_os = "macos")]
#[unsafe(no_mangle)]
pub extern "C" fn _malloc_postfork() {
    crate::postfork()
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn aim_arena_create(p: *const crate::ArenaParams) -> ArenaId {
    // SAFETY: the glue passes a valid pointer.
    crate::arena_create(unsafe { &*p }) as ArenaId
}

#[unsafe(no_mangle)]
pub extern "C" fn aim_arena_dispose(id: ArenaId) {
    crate::arena_dispose(id as u64)
}

#[unsafe(no_mangle)]
pub extern "C" fn aim_arena_max_dirty(id: ArenaId) -> usize {
    crate::arena_from_id(id as u64)
        .max_dirty
        .load(core::sync::atomic::Ordering::Relaxed)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn aim_stats(out: *mut AimStats, bins: *mut AimBinStats) {
    // SAFETY: the glue passes valid pointers; bins has NUM_BINS entries.
    let bins =
        (!bins.is_null()).then(|| unsafe { core::slice::from_raw_parts_mut(bins, NUM_BINS) });
    // SAFETY: as above.
    crate::stats(unsafe { &mut *out }, bins)
}

#[unsafe(no_mangle)]
pub extern "C" fn aim_num_bins() -> usize {
    NUM_BINS
}

#[unsafe(no_mangle)]
pub extern "C" fn aim_stats_lite() -> usize {
    crate::stats_lite()
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn aim_ptr_info(p: *const c_void, out: *mut AimPtrInfo) {
    // SAFETY: the glue passes a valid out pointer.
    unsafe { *out = crate::ptr_info(p.cast()) }
}

#[unsafe(no_mangle)]
pub extern "C" fn aim_purge_all() {
    crate::purge_all()
}

#[unsafe(no_mangle)]
pub extern "C" fn aim_purge_excess() {
    crate::purge_excess()
}

#[unsafe(no_mangle)]
pub extern "C" fn aim_set_modifier(m: i32) {
    crate::set_modifier(m)
}

#[unsafe(no_mangle)]
pub extern "C" fn aim_enable_deferred(on: bool) -> bool {
    crate::enable_deferred(on)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn aim_may_purge_now(
    peek: bool,
    min_ms: u32,
    max_ms: u32,
    keep_going: Option<unsafe extern "C" fn(*mut c_void) -> bool>,
    closure: *mut c_void,
) -> u32 {
    crate::may_purge_now(peek, min_ms, max_ms, &mut || match keep_going {
        // SAFETY: a C callback from TaskController with its own closure.
        Some(f) => unsafe { f(closure) },
        None => true,
    })
}

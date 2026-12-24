/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

use core::ffi::CStr;

#[cfg(feature = "gecko")]
unsafe extern "C" {
    static mut gMozCrashReason: *const core::ffi::c_char;
}

/// MOZ_CRASH: records the reason in gMozCrashReason, then runs
/// MOZ_CrashSequence (a store of the line number to address 0) and aborts.
#[cfg(not(test))]
#[cold]
#[inline(never)]
#[track_caller]
pub fn crash(reason: &'static CStr) -> ! {
    let line = core::panic::Location::caller().line() as usize;
    // SAFETY: the writes read `reason`'s bytes. gMozCrashReason is mfbt's
    // MFBT_DATA, in the same dylib. The store to address 0 is the intended
    // fault.
    unsafe {
        crate::sys::write_stderr(reason.to_bytes());
        crate::sys::write_stderr(b"\n");
        #[cfg(feature = "gecko")]
        core::ptr::write_volatile(&raw mut gMozCrashReason, reason.as_ptr());
        #[cfg(not(feature = "gecko"))]
        let _ = reason;
        #[cfg(target_arch = "aarch64")]
        core::arch::asm!("str {l}, [{a}]", a = in(reg) 0usize, l = in(reg) line, options(nostack));
        #[cfg(target_arch = "x86_64")]
        core::arch::asm!("mov qword ptr [{a}], {l}", a = in(reg) 0usize, l = in(reg) line, options(nostack));
        crate::sys::abort()
    }
}

#[cfg(test)]
#[track_caller]
pub fn crash(reason: &'static CStr) -> ! {
    panic!("{}", reason.to_str().unwrap())
}

#[cfg(not(test))]
#[panic_handler]
fn panic(_: &core::panic::PanicInfo) -> ! {
    crash(c"aimalloc: internal panic")
}

#[track_caller]
#[inline(always)]
pub fn release_assert(cond: bool, reason: &'static CStr) {
    if !cond {
        crash(reason)
    }
}

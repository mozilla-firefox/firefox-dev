/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// The sysroot's core and compiler_builtins are built with panic=unwind, so
// their unwind info names a personality routine that the no_std aimalloc crate
// lacks. Weak, so that std's wins where another Rust library shares the link.
// Only unwind info refers to it, which LTO and dead stripping don't see, hence
// "used" and no LTO (see moz.build).
__attribute__((weak, used)) void rust_eh_personality(void) { __builtin_trap(); }

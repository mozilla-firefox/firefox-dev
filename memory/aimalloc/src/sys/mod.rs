/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! The OS layer, one module per platform behind the same interface:
//!
//! - `RawLock`, `lock`, `unlock`, `try_lock`: a lock that is unlocked when
//!   all-zero.
//! - `page_size`, `reserve`: the system page size, and an inaccessible
//!   reservation (null on failure).
//! - `commit`: fresh zeroed read-write pages in the reservation; `decommit`:
//!   inaccessible again, contents dropped.
//! - `map_meta`, `meta_commit`: the metadata range, either mapped at once or
//!   committed as it is used.
//! - `purge`, `reuse`: give free pages back, and take them again before use.
//! - `random`, `now_ns`, `thread_id`, `key_create`, `key_get`, `key_set`,
//!   `write_stderr`, `abort`, `register_fork_hooks`.

#[cfg(target_os = "macos")]
mod macos;
#[cfg(target_os = "macos")]
pub use macos::*;

#[cfg(any(target_os = "linux", target_os = "android"))]
mod linux;
#[cfg(any(target_os = "linux", target_os = "android"))]
pub use linux::*;

#[cfg(windows)]
mod windows;
#[cfg(windows)]
pub use windows::*;

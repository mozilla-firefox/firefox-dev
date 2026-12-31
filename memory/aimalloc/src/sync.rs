/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

//! Locks. Data behind a `Lock` is only reachable through its guard.

use crate::sys;
use core::cell::UnsafeCell;
use core::ops::{Deref, DerefMut};
use core::sync::atomic::{AtomicU8, Ordering};

/// The OS lock (sys::RawLock) protecting a T. All-zero bytes are an unlocked
/// lock, so a Lock<T> in zeroed metadata is valid when T is.
#[repr(C)]
pub struct Lock<T> {
    raw: UnsafeCell<sys::RawLock>,
    data: UnsafeCell<T>,
}

// SAFETY: the data is only reached with the lock held.
unsafe impl<T: Send> Sync for Lock<T> {}
// SAFETY: as above.
unsafe impl<T: Send> Send for Lock<T> {}

impl<T> Lock<T> {
    pub const fn new(v: T) -> Self {
        Lock {
            raw: UnsafeCell::new(0),
            data: UnsafeCell::new(v),
        }
    }

    #[inline]
    pub fn lock(&self) -> Guard<'_, T> {
        self.force_lock();
        Guard { lock: self, held: true }
    }

    #[inline]
    pub fn lock_if(&self, take: bool) -> Guard<'_, T> {
        if take {
            self.force_lock();
        }
        Guard { lock: self, held: take }
    }

    #[inline]
    pub fn try_lock(&self) -> Option<Guard<'_, T>> {
        // SAFETY: raw is a valid lock.
        if unsafe { sys::try_lock(self.raw.get()) } {
            Some(Guard { lock: self, held: true })
        } else {
            None
        }
    }

    /// Takes the lock without a guard, for fork handling.
    #[inline]
    pub fn force_lock(&self) {
        // SAFETY: raw is a valid lock.
        unsafe { sys::lock(self.raw.get()) }
    }

    /// Releases a lock taken with force_lock by this thread.
    #[inline]
    pub fn force_unlock(&self) {
        // SAFETY: the caller took the lock on this thread.
        unsafe { sys::unlock(self.raw.get()) }
    }

    /// Resets the lock in a fork child, where the owner recorded in it (on
    /// macOS, the parent's thread port) is meaningless and unlocking would
    /// trap.
    pub fn reinit_in_child(&self) {
        // SAFETY: only the forking thread exists in the child, and it holds
        // the lock from prefork.
        unsafe { *self.raw.get() = 0 }
    }
}

pub struct Guard<'a, T> {
    lock: &'a Lock<T>,
    held: bool,
}

impl<T> Deref for Guard<'_, T> {
    type Target = T;
    #[inline]
    fn deref(&self) -> &T {
        // SAFETY: the guard proves the lock is held.
        unsafe { &*self.lock.data.get() }
    }
}

impl<T> DerefMut for Guard<'_, T> {
    #[inline]
    fn deref_mut(&mut self) -> &mut T {
        // SAFETY: the guard proves the lock is held, and is borrowed mutably.
        unsafe { &mut *self.lock.data.get() }
    }
}

impl<T> Drop for Guard<'_, T> {
    #[inline]
    fn drop(&mut self) {
        if self.held {
            self.lock.force_unlock();
        }
    }
}

/// The byte lock of a thread cache: taken by its owner on every operation and
/// by a remote drainer with try_lock.
#[repr(transparent)]
pub struct ByteLock(AtomicU8);

impl ByteLock {
    #[inline(always)]
    pub fn owner_lock(&self) -> bool {
        self.0.swap(1, Ordering::Acquire) == 0
    }

    #[inline(always)]
    pub fn try_lock(&self) -> bool {
        self.0
            .compare_exchange(0, 1, Ordering::Acquire, Ordering::Relaxed)
            .is_ok()
    }

    #[inline(always)]
    pub fn unlock(&self) {
        self.0.store(0, Ordering::Release)
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// Included before PartitionAlloc's stack/stack.cc on Linux, so that its
// declaration of ld.so's __libc_stack_end does not become hidden through
// config/gcc_hidden.h, as mozglue/misc/StackWalk.cpp does.

#ifndef memory_build_alt_partition_alloc_compat_libc_stack_end_h
#define memory_build_alt_partition_alloc_compat_libc_stack_end_h

extern "C" __attribute__((visibility("default"))) void* __libc_stack_end;

#endif

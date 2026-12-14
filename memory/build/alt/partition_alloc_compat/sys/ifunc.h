/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// <sys/ifunc.h> for Linux sysroots older than glibc 2.30, which PartitionAlloc
// includes on arm64. The ifunc resolver ABI is the kernel's and glibc's.

#ifndef memory_build_alt_partition_alloc_compat_sys_ifunc_h
#define memory_build_alt_partition_alloc_compat_sys_ifunc_h

#if __has_include_next(<sys/ifunc.h>)
#  include_next <sys/ifunc.h>
#else
typedef struct __ifunc_arg_t {
  unsigned long _size;
  unsigned long _hwcap;
  unsigned long _hwcap2;
} __ifunc_arg_t;

#  define _IFUNC_ARG_HWCAP (1ULL << 62)
#endif

#endif

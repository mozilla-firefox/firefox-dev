/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// Included before PartitionAlloc's sources on Linux. Firefox builds with
// -fno-aligned-new, so that nothing needs the libstdc++ versions that provide
// aligned operator new/delete, but then libstdc++ does not declare
// std::align_val_t, which PartitionAlloc's internal allocator names in its
// class-specific operator new/delete.

#ifndef memory_build_alt_partition_alloc_compat_align_val_t_h
#define memory_build_alt_partition_alloc_compat_align_val_t_h

#include <cstddef>
#include <new>

#if defined(__GLIBCXX__) && !defined(__cpp_aligned_new)
namespace std {
enum class align_val_t : size_t {};
}
#endif

#endif

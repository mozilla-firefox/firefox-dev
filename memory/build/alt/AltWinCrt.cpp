/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// The CRT heap functions mozjemalloc.cpp exports from mozglue on Windows, so
// that callers do not hand the allocator's pointers to the ucrt versions.

#include <string.h>

#include "mozmemory_wrap.h"
#include "mozilla/CheckedInt.h"

#define MALLOC_DECL(name, return_type, ...) \
  MOZ_MEMORY_API return_type name##_impl(__VA_ARGS__);
#define MALLOC_FUNCS MALLOC_FUNCS_MALLOC
#include "malloc_decls.h"

extern "C" {

MOZ_EXPORT void* _recalloc(void* aPtr, size_t aCount, size_t aSize) {
  size_t oldSize = aPtr ? malloc_usable_size_impl(aPtr) : 0;
  mozilla::CheckedInt<size_t> newSize =
      mozilla::CheckedInt<size_t>(aCount) * aSize;
  if (!newSize.isValid()) {
    return nullptr;
  }
  aPtr = realloc_impl(aPtr, newSize.value());
  if (aPtr && oldSize < newSize.value()) {
    memset(static_cast<char*>(aPtr) + oldSize, 0, newSize.value() - oldSize);
  }
  return aPtr;
}

// Never resizes: only says whether the block is already large enough.
MOZ_EXPORT void* _expand(void* aPtr, size_t aNewSize) {
  return malloc_usable_size_impl(aPtr) >= aNewSize ? aPtr : nullptr;
}

MOZ_EXPORT size_t _msize(void* aPtr) { return malloc_usable_size_impl(aPtr); }

}  // extern "C"

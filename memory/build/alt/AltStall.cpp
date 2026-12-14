/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// mozglue exports GetAllocatorStallSpecs and MozVirtualAlloc on Windows when
// MOZ_MEMORY is set (mozmemory_stall.h); with an alt allocator they come from
// here instead of mozjemalloc's Chunk.cpp, with the same behaviour.

#include <windows.h>

#include "mozmemory_stall.h"

#include "mozilla/Likely.h"
#if !defined(JS_STANDALONE)
#  include "mozilla/ProcessType.h"
#endif

namespace {

constexpr mozilla::StallSpecs kMaxStall = {.maxAttempts = 10, .delayMs = 50};

mozilla::StallSpecs GetStallSpecs() {
#if defined(JS_STANDALONE)
  return kMaxStall;
#else
  if (mozilla::GetGeckoProcessType() ==
      GeckoProcessType::GeckoProcessType_Default) {
    return kMaxStall;
  }
  return {.maxAttempts = kMaxStall.maxAttempts / 2,
          .delayMs = kMaxStall.delayMs};
#endif
}

bool IsOOMError() {
  switch (::GetLastError()) {
    case ERROR_COMMITMENT_LIMIT:
    case ERROR_NOT_ENOUGH_MEMORY:
      return true;
  }
  return false;
}

}  // namespace

namespace mozilla {

StallSpecs GetAllocatorStallSpecs() { return GetStallSpecs(); }

void* MozVirtualAlloc(void* lpAddress, size_t dwSize, uint32_t flAllocationType,
                      uint32_t flProtect) {
  DWORD const lastError = ::GetLastError();

  void* ptr = ::VirtualAlloc(lpAddress, dwSize, flAllocationType, flProtect);
  if (MOZ_LIKELY(ptr)) {
    return ptr;
  }
  if (!IsOOMError() || !(flAllocationType & MEM_COMMIT)) {
    return nullptr;
  }

  const auto ret =
      GetStallSpecs().StallAndRetry(&::Sleep, [&]() -> std::optional<void*> {
        void* ptr =
            ::VirtualAlloc(lpAddress, dwSize, flAllocationType, flProtect);
        if (ptr) {
          if (IsOOMError()) {
            ::SetLastError(lastError);
          }
          return ptr;
        }
        if (!IsOOMError()) {
          return nullptr;
        }
        return std::nullopt;
      });
  return ret.value_or(nullptr);
}

}  // namespace mozilla

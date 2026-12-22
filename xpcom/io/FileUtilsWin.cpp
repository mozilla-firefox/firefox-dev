/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "FileUtilsWin.h"

#include <psapi.h>
#include <windows.h>

#include "base/process_util.h"
#include "mozilla/FilePreferences.h"
#include "mozilla/ProfilerLabels.h"
#include "mozilla/ScopeExit.h"
#include "nsReadableUtils.h"
#include "nsWindowsHelpers.h"

namespace mozilla {

bool HandleToFilename(HANDLE aHandle, const LARGE_INTEGER& aOffset,
                      nsAString& aFilename) {
  AUTO_PROFILER_LABEL("HandletoFilename", OTHER);

  aFilename.Truncate();
  // This implementation is nice because it uses fully documented APIs that
  // are available on all Windows versions that we support.
  nsAutoHandle fileMapping(
      CreateFileMapping(aHandle, nullptr, PAGE_READONLY, 0, 1, nullptr));
  if (!fileMapping) {
    return false;
  }
  const auto view = MapViewOfFile(fileMapping, FILE_MAP_READ, aOffset.HighPart,
                                  aOffset.LowPart, 1);
  if (!view) {
    return false;
  }
  const auto cleanup = MakeScopeExit([&]() { (void)UnmapViewOfFile(view); });

  nsAutoString mappedFilename;
  DWORD len = 0;
  SetLastError(ERROR_SUCCESS);
  do {
    mappedFilename.SetLength(mappedFilename.Length() + MAX_PATH);
    len = GetMappedFileNameW(GetCurrentProcess(), view, mappedFilename.get(),
                             mappedFilename.Length());
  } while (!len && GetLastError() == ERROR_INSUFFICIENT_BUFFER);
  if (!len) {
    return false;
  }
  mappedFilename.Truncate(len);
  return NtPathToDosPath(mappedFilename, aFilename);
}

template <class T>
struct RVAMap {
  RVAMap(HANDLE map, DWORD offset) {
    SYSTEM_INFO info;
    GetSystemInfo(&info);

    DWORD alignedOffset =
        (offset / info.dwAllocationGranularity) * info.dwAllocationGranularity;

    MOZ_ASSERT(offset - alignedOffset < info.dwAllocationGranularity, "Wtf");

    mRealView = ::MapViewOfFile(map, FILE_MAP_READ, 0, alignedOffset,
                                sizeof(T) + (offset - alignedOffset));

    mMappedView =
        mRealView
            ? reinterpret_cast<T*>((char*)mRealView + (offset - alignedOffset))
            : nullptr;
  }
  ~RVAMap() {
    if (mRealView) {
      ::UnmapViewOfFile(mRealView);
    }
  }
  operator const T*() const { return mMappedView; }
  const T* operator->() const { return mMappedView; }

 private:
  const T* mMappedView;
  void* mRealView;
};

uint32_t GetExecutableArchitecture(const wchar_t* aPath) {
  nsAutoHandle file(::CreateFileW(aPath, GENERIC_READ, FILE_SHARE_READ, nullptr,
                                  OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL,
                                  nullptr));
  if (!file) {
    return base::PROCESS_ARCH_INVALID;
  }

  nsAutoHandle map(
      ::CreateFileMappingW(file, nullptr, PAGE_READONLY, 0, 0, nullptr));
  if (!map) {
    return base::PROCESS_ARCH_INVALID;
  }

  RVAMap<IMAGE_DOS_HEADER> peHeader(map, 0);
  if (!peHeader) {
    return base::PROCESS_ARCH_INVALID;
  }

  RVAMap<IMAGE_NT_HEADERS> ntHeader(map, peHeader->e_lfanew);
  if (!ntHeader) {
    return base::PROCESS_ARCH_INVALID;
  }

  switch (ntHeader->FileHeader.Machine) {
    case IMAGE_FILE_MACHINE_I386:
      return base::PROCESS_ARCH_I386;
    case IMAGE_FILE_MACHINE_AMD64:
      return base::PROCESS_ARCH_X86_64;
    case IMAGE_FILE_MACHINE_ARM64:
      return base::PROCESS_ARCH_ARM_64;
    case IMAGE_FILE_MACHINE_ARM:
    case IMAGE_FILE_MACHINE_ARMNT:
    case IMAGE_FILE_MACHINE_THUMB:
      return base::PROCESS_ARCH_ARM;
    default:
      return base::PROCESS_ARCH_INVALID;
  }
}

static constexpr auto kUNCPrefix = u"\\\\"_ns;
static constexpr auto kLocalDevicePrefix = u"\\\\.\\"_ns;
static constexpr auto kDeviceUNCPrefix = u"\\\\?\\UNC\\"_ns;

Win32FileApiPath PathForWin32FileApi(const nsAString& aPath) {
  using FilePreferences::kDevicePathSpecifier;

  // CreateDirectoryW has the lowest limit, it requires that an 8.3 file name
  // can be appended to the path.
  constexpr uint32_t kMaxUnprefixedLength = MAX_PATH - 12;

  Win32FileApiPath path(aPath);
  if (path.Length() < kMaxUnprefixedLength ||
      StringBeginsWith(path, kDevicePathSpecifier) ||
      StringBeginsWith(path, kLocalDevicePrefix)) {
    return path;
  }

  // The prefix disables normalization, so it has to happen first.
  DWORD bufferLength = ::GetFullPathNameW(path.get(), 0, nullptr, nullptr);
  Win32FileApiPath fullPath{EmptyString()};
  if (!bufferLength || !fullPath.SetLength(bufferLength, fallible)) {
    return path;
  }
  DWORD length = ::GetFullPathNameW(
      path.get(), bufferLength,
      reinterpret_cast<wchar_t*>(fullPath.BeginWriting()), nullptr);
  if (!length || length >= bufferLength) {
    return path;
  }
  fullPath.Truncate(length);

  if (FilePreferences::StartsWithDiskDesignatorAndBackslash(fullPath)) {
    fullPath.Insert(kDevicePathSpecifier, 0);
  } else if (StringBeginsWith(fullPath, kUNCPrefix) &&
             !StringBeginsWith(fullPath, kDevicePathSpecifier) &&
             !StringBeginsWith(fullPath, kLocalDevicePrefix)) {
    fullPath.Replace(0, kUNCPrefix.Length(), kDeviceUNCPrefix);
  }
  return fullPath;
}

void StripWin32FileApiPrefix(nsAString& aPath) {
  using FilePreferences::kDevicePathSpecifier;

  if (StringBeginsWith(aPath, kDeviceUNCPrefix)) {
    aPath.Replace(0, kDeviceUNCPrefix.Length(), kUNCPrefix);
  } else if (StringBeginsWith(aPath, kDevicePathSpecifier)) {
    aPath.Cut(0, kDevicePathSpecifier.Length());
  }
}

}  // namespace mozilla

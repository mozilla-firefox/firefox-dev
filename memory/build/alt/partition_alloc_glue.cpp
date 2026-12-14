/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// mozmemory API (malloc_decls.h) implemented on top of Chromium's
// PartitionAlloc, configured as Chromium configures it for malloc on each
// platform (USE_PARTITION_ALLOC_AS_MALLOC, no BackupRefPtr) but without its
// allocator shim: this file (and Zone.c on macOS) play the shim's role,
// following shim/allocator_shim_default_dispatch_to_partition_alloc.cc.
//
// - The main root is created on first use with the thread cache disabled, and
//   gets its thread cache once the process is up, as in Chromium.
// - Each moz arena is its own PartitionRoot without a thread cache, like
//   Blink's extra partitions. Roots cannot be destroyed while allocations may
//   remain, so disposed arenas are purged and their root reused.
// - The exception is SpiderMonkey's two "JS malloc" arenas, which take the
//   main root's place as SpiderMonkey's malloc: each gets a root with its own
//   thread cache slot, and is never reused.
// - PartitionAlloc has no timers; the embedder runs MemoryReclaimer and the
//   thread cache purge periodically. Here Firefox's deferred purge
//   (moz_may_purge_now, driven by TaskController when idle) does that.

#ifdef XP_DARWIN
#  include <crt_externs.h>
#  include <mach/mach.h>
#endif
#ifdef XP_WIN
#  include <wchar.h>
#  include <windows.h>
#else
#  include <fcntl.h>
#  include <time.h>
#  include <unistd.h>
#endif

#include <atomic>
#include <new>

#include "AltCommon.h"
#include "mozilla/Attributes.h"
#include "mozilla/Likely.h"

#include "partition_alloc/memory_reclaimer.h"
#include "partition_alloc/page_allocator.h"
#include "partition_alloc/partition_address_space.h"
#include "partition_alloc/partition_alloc.h"
#include "partition_alloc/partition_root.h"
#include "partition_alloc/partition_stats.h"
#include "partition_alloc/internal/partition_root_internal.h"
#include "partition_alloc/internal/reservation_offset_table_internal.h"
#include "partition_alloc/reservation_offset_table.h"
#include "partition_alloc/thread_cache.h"

using namespace mozilla::alt;
namespace pa = partition_alloc;

namespace {

// Only roots created with allow_giga_allocations honour kAllowGigaAllocations.
constexpr auto kAllocFlags =
    pa::AllocFlags::kReturnNull | pa::AllocFlags::kAllowGigaAllocations;
constexpr auto kZeroAllocFlags = kAllocFlags | pa::AllocFlags::kZeroFill;

std::atomic<pa::PartitionRoot*> gMainRoot{nullptr};
alignas(pa::PartitionRoot) char gMainRootStorage[sizeof(pa::PartitionRoot)];
std::atomic_flag gMainRootInitLock = ATOMIC_FLAG_INIT;
std::atomic<ThreadId> gMainRootInitThread{};

[[noreturn]] void OnOutOfMemory(size_t) { MOZ_CRASH("PartitionAlloc OOM"); }

#ifdef XP_DARWIN
// Creating the main root reserves PartitionAlloc's address space, which on
// macOS queries code signing through CoreFoundation and so allocates. Those
// nested allocations are served by libSystem's own zone; free() forwards them
// back there like any other pointer PartitionAlloc does not own.
malloc_zone_t* SystemZone() {
  static malloc_zone_t* sZone = nullptr;
  if (!sZone) {
    vm_address_t* zones = nullptr;
    unsigned count = 0;
    if (malloc_get_all_zones(0, nullptr, &zones, &count) == KERN_SUCCESS) {
      for (unsigned i = 0; i < count; i++) {
        auto* zone = reinterpret_cast<malloc_zone_t*>(zones[i]);
        if (zone->zone_name && !strcmp(zone->zone_name, "DefaultMallocZone")) {
          sZone = zone;
          break;
        }
      }
    }
    MOZ_RELEASE_ASSERT(sZone);
  }
  return sZone;
}

void* EarlyMalloc(size_t aSize) {
  return malloc_zone_malloc(SystemZone(), aSize);
}

void* EarlyCalloc(size_t aNum, size_t aSize) {
  return malloc_zone_calloc(SystemZone(), aNum, aSize);
}

void* EarlyRealloc(void* aPtr, size_t aSize) {
  return malloc_zone_realloc(SystemZone(), aPtr, aSize);
}

void* EarlyMemalign(size_t aAlignment, size_t aSize) {
  return malloc_zone_memalign(SystemZone(), aAlignment, aSize);
}

inline bool IsEarly(const void*) { return false; }

inline size_t EarlySize(const void*) { return 0; }
#else
// Elsewhere there is no other allocator to forward to: allocations made while
// the main root is being created (pthread_atfork on Linux, for one) come from
// this static buffer and are never freed.
constexpr size_t kEarlyHeapSize = 64 * 1024;
constexpr size_t kEarlyHeader = 16;
alignas(kEarlyHeader) char gEarlyHeap[kEarlyHeapSize];
std::atomic<size_t> gEarlyHeapUsed{0};

inline bool IsEarly(const void* aPtr) {
  uintptr_t addr = reinterpret_cast<uintptr_t>(aPtr);
  uintptr_t base = reinterpret_cast<uintptr_t>(gEarlyHeap);
  return addr >= base && addr < base + kEarlyHeapSize;
}

inline size_t EarlySize(const void* aPtr) {
  return reinterpret_cast<const size_t*>(aPtr)[-1];
}

void* EarlyMemalign(size_t aAlignment, size_t aSize) {
  if (aAlignment < kEarlyHeader) {
    aAlignment = kEarlyHeader;
  }
  uintptr_t base = reinterpret_cast<uintptr_t>(gEarlyHeap);
  size_t used = gEarlyHeapUsed.load(std::memory_order_relaxed);
  size_t offset, end;
  do {
    offset = (used + kEarlyHeader + aAlignment - 1) & ~(aAlignment - 1);
    if (aSize > kEarlyHeapSize || offset > kEarlyHeapSize - aSize) {
      return nullptr;
    }
    end = offset + aSize;
  } while (!gEarlyHeapUsed.compare_exchange_weak(used, end,
                                                 std::memory_order_relaxed));
  void* p = reinterpret_cast<void*>(base + offset);
  reinterpret_cast<size_t*>(p)[-1] = aSize;
  return p;
}

void* EarlyMalloc(size_t aSize) { return EarlyMemalign(kEarlyHeader, aSize); }

// The buffer starts zeroed and is never reused.
void* EarlyCalloc(size_t aNum, size_t aSize) {
  size_t total;
  if (__builtin_mul_overflow(aNum, aSize, &total)) {
    return nullptr;
  }
  return EarlyMalloc(total);
}

void* EarlyRealloc(void* aPtr, size_t aSize) {
  void* p = EarlyMalloc(aSize);
  if (p && aPtr) {
    size_t oldSize = EarlySize(aPtr);
    memcpy(p, aPtr, oldSize < aSize ? oldSize : aSize);
  }
  return p;
}
#endif

#ifdef XP_DARWIN
void* BigAlignedAlloc(size_t aAlignment, size_t aSize) {
  return malloc_zone_memalign(SystemZone(), aAlignment, aSize);
}

inline size_t BigAlignedSize(const void*) { return 0; }

inline bool BigAlignedFree(void*) { return false; }
#else
// PartitionAlloc refuses alignments above kMaxSupportedAlignment (a quarter or
// half of a 2 MiB super page) with a PA_CHECK in GetAdjustedSizeForAlignment,
// even with kReturnNull. Chromium never asks for more, but Firefox's callers
// can: system libx264 memalign()s 2 MiB-aligned frames to get huge pages,
// which crashed the WebCodecs crashtests on Linux. mozjemalloc supports any
// power-of-two alignment, so serve those requests straight from the page
// allocator. The blocks live outside PartitionAlloc's pools, so free() and
// malloc_usable_size() only look them up on the path for pointers
// PartitionAlloc does not own, which ordinary frees never take. On macOS the
// system zone takes them instead, and free() finds it like any foreign
// pointer.
struct BigAlignedBlock {
  void* mPtr;
  size_t mSize;
};
constexpr size_t kMaxBigAligned = 256;
BigAlignedBlock gBigAligned[kMaxBigAligned];
StaticMutex gBigAlignedLock;

void* BigAlignedAlloc(size_t aAlignment, size_t aSize) {
  size_t granularity = pa::internal::PageAllocationGranularity();
  if (aSize > SIZE_MAX - granularity) {
    return nullptr;
  }
  size_t size =
      aSize ? (aSize + granularity - 1) & ~(granularity - 1) : granularity;
  void* p = reinterpret_cast<void*>(
      pa::AllocPages(size, aAlignment,
                     pa::PageAccessibilityConfiguration(
                         pa::PageAccessibilityConfiguration::kReadWrite),
                     pa::PageTag::kPartitionAlloc));
  if (!p) {
    return nullptr;
  }
  MutexAutoLock lock(gBigAlignedLock);
  for (BigAlignedBlock& block : gBigAligned) {
    if (!block.mPtr) {
      block = {p, size};
      return p;
    }
  }
  pa::FreePages(p, size);
  return nullptr;
}

size_t BigAlignedSize(const void* aPtr) {
  MutexAutoLock lock(gBigAlignedLock);
  for (const BigAlignedBlock& block : gBigAligned) {
    if (block.mPtr == aPtr) {
      return block.mSize;
    }
  }
  return 0;
}

bool BigAlignedFree(void* aPtr) {
  size_t size = 0;
  {
    MutexAutoLock lock(gBigAlignedLock);
    for (BigAlignedBlock& block : gBigAligned) {
      if (block.mPtr == aPtr) {
        size = block.mSize;
        block = {};
        break;
      }
    }
  }
  if (!size) {
    return false;
  }
  pa::FreePages(aPtr, size);
  return true;
}
#endif

void FreeUnowned(void* aPtr) {
  if (!IsEarly(aPtr) && !BigAlignedFree(aPtr)) {
    ForeignFree(aPtr);
  }
}

template <typename AllocFn>
void* ReallocUnowned(void* aPtr, size_t aSize, AllocFn aAlloc) {
  size_t oldSize = IsEarly(aPtr) ? EarlySize(aPtr) : BigAlignedSize(aPtr);
  if (!oldSize) {
    return ForeignRealloc(aPtr, aSize, aAlloc);
  }
  void* p = aAlloc(aSize);
  if (p) {
    memcpy(p, aPtr, oldSize < aSize ? oldSize : aSize);
    BigAlignedFree(aPtr);
  }
  return p;
}

// Returns null when called from within the main root's own creation.
MOZ_NEVER_INLINE pa::PartitionRoot* InitMainRoot() {
  if (ThreadIdEqual(gMainRootInitThread.load(std::memory_order_relaxed),
                    GetThreadId())) {
    return nullptr;
  }
  while (gMainRootInitLock.test_and_set(std::memory_order_acquire)) {
  }
  pa::PartitionRoot* root = gMainRoot.load(std::memory_order_relaxed);
  if (!root) {
    gMainRootInitThread.store(GetThreadId(), std::memory_order_relaxed);
    pa::PartitionAllocGlobalInit(OnOutOfMemory);
    pa::PartitionOptions opts;
    opts.thread_cache = pa::PartitionOptions::kDisabled;
    opts.backup_ref_ptr = pa::PartitionOptions::kDisabled;
    // Chromium's malloc root refuses anything over MaxAllocationSize() (2 GiB
    // less a super page). Firefox expects such allocations to succeed, as
    // they do with mozjemalloc: e.g. nsString's fallible SetCapacity of ~1G
    // chars (Strings.huge_capacity), and Blob construction, which must reach
    // its own size check and throw RangeError rather than fail with OOM.
    // Giga allocations only change that limit, to 16 GiB.
    opts.allow_giga_allocations = pa::PartitionOptions::kAllowed;
    // The index the main root's thread cache uses once enabled, as set by
    // Chromium's ConfigurePartitions().
    opts.thread_cache_index = 0;
    root = new (gMainRootStorage) pa::PartitionRoot(opts);
    gMainRoot.store(root, std::memory_order_release);
    gMainRootInitThread.store(ThreadId{}, std::memory_order_relaxed);
  }
  gMainRootInitLock.clear(std::memory_order_release);
  return root;
}

MOZ_ALWAYS_INLINE pa::PartitionRoot* MainRootOrNull() {
  pa::PartitionRoot* root = gMainRoot.load(std::memory_order_acquire);
  return MOZ_LIKELY(root) ? root : InitMainRoot();
}

// For callers that never run during the main root's creation.
pa::PartitionRoot* MainRoot() {
  pa::PartitionRoot* root = MainRootOrNull();
  MOZ_RELEASE_ASSERT(root);
  return root;
}

inline bool IsOwned(const void* aPtr) {
  return pa::IsManagedByPartitionAlloc(reinterpret_cast<uintptr_t>(aPtr));
}

// Chromium's GetSizeEstimate: addresses in the pools whose super page has been
// released report 1, so that the zone still claims them without reading
// decommitted metadata.
size_t OwnedSize(const void* aPtr) {
  const pa::tagging::UntaggedAddr address = pa::tagging::StripTag(aPtr);
  if (!pa::IsManagedByPartitionAlloc(address)) {
    return IsEarly(aPtr) ? EarlySize(aPtr) : BigAlignedSize(aPtr);
  }
  if (!pa::internal::ReservationOffsetTable::Get(address)
           .IsManagedByNormalBucketsOrDirectMap(address)) {
    return 1;
  }
  size_t size = pa::PartitionRoot::GetExternalUsableSize(aPtr);
  return size ? size : 1;
}

constexpr size_t kMaxArenas = 1024;

alignas(pa::PartitionAllocator) char gArenaStorage[kMaxArenas][sizeof(
    pa::PartitionAllocator)];
pa::PartitionRoot* gArenaRoots[kMaxArenas];
StaticMutex gArenaLock;
size_t gArenaCount = 1;  // Id 0 is the main root.
arena_id_t gFreeArenas[kMaxArenas];
size_t gFreeArenaCount = 0;

// Thread cache slots of the "JS malloc" arenas, which SpiderMonkey creates
// in this order. Slot 0 is the main root's; slot 1, the shim's second
// partition in Chromium, is the main thread's root's (see
// jemalloc_set_main_thread).
constexpr size_t kMainThreadCacheIndex = 1;
constexpr size_t kMallocArenaCacheIndex = 2;
constexpr size_t kBackgroundMallocArenaCacheIndex = 3;
static_assert(pa::kNumPartitions == 2 &&
              pa::internal::kMaxThreadCacheIndex == 4);
arena_id_t gCachedArenas[pa::internal::kMaxThreadCacheIndex];

// Set once no root gets a thread cache anymore, as ThreadCache::Init requires
// the default largest cached size. Guarded by gArenaLock.
bool gThreadCacheSetupDone = false;

// Called with gArenaLock held. Returns 0 for an arena without a thread cache.
size_t CacheIndexForArena(const arena_params_t* aParams) {
  if (gThreadCacheSetupDone || !aParams || !aParams->mLabel ||
      strcmp(aParams->mLabel, "JS malloc")) {
    return 0;
  }
  for (size_t index :
       {kMallocArenaCacheIndex, kBackgroundMallocArenaCacheIndex}) {
    if (!gCachedArenas[index]) {
      return index;
    }
  }
  return 0;
}

bool IsCachedArena(arena_id_t aId) {
  for (arena_id_t id : gCachedArenas) {
    if (id == aId) {
      return true;
    }
  }
  return false;
}

std::atomic<pa::PartitionRoot*> gMainThreadRoot{nullptr};

// The root malloc and friends use on the current thread. Only the main thread
// ever allocates from gMainThreadRoot, so only it has a thread cache in that
// slot, which tells it apart using PartitionAlloc's own TLS.
MOZ_ALWAYS_INLINE pa::PartitionRoot* MallocRootOrNull() {
  pa::PartitionRoot* mainThreadRoot =
      gMainThreadRoot.load(std::memory_order_relaxed);
  if (mainThreadRoot && pa::internal::ThreadCache::Get(kMainThreadCacheIndex)) {
    return mainThreadRoot;
  }
  return MainRootOrNull();
}

inline pa::PartitionRoot* RootForArena(arena_id_t aId) {
  return aId && aId < kMaxArenas && gArenaRoots[aId] ? gArenaRoots[aId]
                                                     : MainRoot();
}

template <typename F>
void ForEachRoot(F aFunc) {
  aFunc(MainRoot());
  gArenaLock.Lock();
  size_t count = gArenaCount;
  gArenaLock.Unlock();
  for (size_t i = 1; i < count; i++) {
    if (pa::PartitionRoot* root = gArenaRoots[i]) {
      aFunc(root);
    }
  }
}

constexpr int kPurgeFlags = pa::PurgeFlags::kDecommitEmptySlotSpans |
                            pa::PurgeFlags::kDiscardUnusedSystemPages;

std::atomic<bool> gDeferredPurge{false};
std::atomic<int64_t> gNextReclaimMicros{0};
std::atomic<int64_t> gNextThreadCachePurgeMicros{0};

int64_t NowMicros() {
#ifdef XP_WIN
  static const int64_t sFrequency = [] {
    LARGE_INTEGER frequency;
    QueryPerformanceFrequency(&frequency);
    return int64_t(frequency.QuadPart);
  }();
  LARGE_INTEGER now;
  QueryPerformanceCounter(&now);
  return int64_t(now.QuadPart) / sFrequency * 1000000 +
         int64_t(now.QuadPart) % sFrequency * 1000000 / sFrequency;
#else
  struct timespec ts;
#  ifdef CLOCK_MONOTONIC_RAW
  clock_gettime(CLOCK_MONOTONIC_RAW, &ts);
#  else
  clock_gettime(CLOCK_MONOTONIC, &ts);
#  endif
  return int64_t(ts.tv_sec) * 1000000 + ts.tv_nsec / 1000;
#endif
}

#ifdef XP_DARWIN
pid_t gForkPid = -1;
#endif

enum class ProcessKind { Parent, Content, OtherChild };
ProcessKind gProcessKind = ProcessKind::Parent;

#if !defined(XP_WIN) && !defined(XP_DARWIN)
// Reads /proc/self/cmdline (NUL-separated arguments) into aBuf, NUL-terminated.
size_t ReadCmdline(char* aBuf, size_t aSize) {
  int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
  if (fd < 0) {
    return 0;
  }
  size_t len = 0;
  while (len < aSize - 1) {
    ssize_t n = read(fd, aBuf + len, aSize - 1 - len);
    if (n <= 0) {
      break;
    }
    len += size_t(n);
  }
  close(fd);
  aBuf[len] = '\0';
  return len;
}
#endif

#ifdef ANDROID
// Gecko's child processes are Android services, named "<package>:<name>" with
// "tab" in the name of content processes (tab, isolatedTab, zygoteTab).
ProcessKind GetProcessKind() {
  static char sCmdline[256];
  ReadCmdline(sCmdline, sizeof(sCmdline));
  const char* name = strchr(sCmdline, ':');
  if (!name) {
    return ProcessKind::Parent;
  }
  return strstr(name, "tab") || strstr(name, "Tab") ? ProcessKind::Content
                                                    : ProcessKind::OtherChild;
}
#elif defined(XP_WIN)
// GeckoChildProcessHost passes every child -parentPid, and the process type
// last.
ProcessKind GetProcessKind() {
  const wchar_t* cmdline = GetCommandLineW();
  if (!wcsstr(cmdline, L" -parentPid ")) {
    return ProcessKind::Parent;
  }
  const wchar_t* end = cmdline + wcslen(cmdline);
  while (end > cmdline && end[-1] == L' ') {
    end--;
  }
  const wchar_t* last = end;
  while (last > cmdline && last[-1] != L' ') {
    last--;
  }
  return end - last == 3 && !wcsncmp(last, L"tab", 3) ? ProcessKind::Content
                                                      : ProcessKind::OtherChild;
}
#else
// GeckoChildProcessHost passes every child -parentPid, and the process type
// last.
ProcessKind GetProcessKind() {
  bool child = false;
  const char* last = "";
#  ifdef XP_DARWIN
  int argc = *_NSGetArgc();
  char** argv = *_NSGetArgv();
  for (int i = 1; i < argc; i++) {
    child = child || !strcmp(argv[i], "-parentPid");
    last = argv[i];
  }
#  else
  static char sCmdline[64 * 1024];
  size_t len = ReadCmdline(sCmdline, sizeof(sCmdline));
  for (const char* arg = sCmdline; arg < sCmdline + len;
       arg += strlen(arg) + 1) {
    child = child || !strcmp(arg, "-parentPid");
    last = arg;
  }
#  endif
  if (!child) {
    return ProcessKind::Parent;
  }
  return !strcmp(last, "tab") ? ProcessKind::Content : ProcessKind::OtherChild;
}
#endif

// A content process's priority, as ContentChild reports it through
// moz_set_max_dirty_page_modifier; Chromium's renderer foreground/background.
enum class Visibility : uint8_t { Default, Foreground, Background };
std::atomic<Visibility> gVisibility{Visibility::Default};

// kPartitionAllocLargeEmptySlotSpanRing and
// kPartitionAllocAdjustSizeWhenInForeground, enabled by default on macOS and
// Windows only.
#if defined(XP_DARWIN) || defined(XP_WIN)
constexpr bool kAdjustSlotSpanRing = true;
#else
constexpr bool kAdjustSlotSpanRing = false;
#endif

// kPartitionAllocUseDenserDistribution, enabled except on 32-bit Android.
#if defined(ANDROID) && !PA_BUILDFLAG(HAS_64_BIT_POINTERS)
constexpr bool kDenserBucketDistribution = false;
#else
constexpr bool kDenserBucketDistribution = true;
#endif

// The empty slot span ring Chromium uses: kPartitionAllocLargeEmptySlotSpanRing
// by default, and kPartitionAllocAdjustSizeWhenInForeground's sizes for
// foreground renderers.
void AdjustSlotSpanRing(pa::PartitionRoot* aRoot) {
  if (!kAdjustSlotSpanRing) {
    return;
  }
  if (gVisibility.load(std::memory_order_relaxed) == Visibility::Foreground) {
    aRoot->AdjustSlotSpanRing(
        static_cast<int16_t>(pa::internal::kMaxEmptySlotSpanRingSize),
        /* dirty_bytes_shift */ 2);
  } else {
    aRoot->AdjustSlotSpanRing(pa::internal::SlotSpanRingMaxSize::kMedium,
                              /* dirty_bytes_shift */ 3);
  }
}

// What Chromium's ReconfigureAfterFeatureListInit does to its malloc
// partitions: the denser bucket distribution in the browser process only, and
// the larger empty slot span ring.
void ConfigureMallocRoot(pa::PartitionRoot* aRoot) {
  if (kDenserBucketDistribution && gProcessKind == ProcessKind::Parent) {
    aRoot->SwitchToDenserBucketDistribution();
  }
  AdjustSlotSpanRing(aRoot);
}

// The largest size foreground renderers cache, Chromium's
// largest_cached_size_.
size_t gLargestCachedSize = pa::kThreadCacheDefaultSizeThreshold;

// Chromium's ReconfigureAfterTaskRunnerInit: renderers cache sizes up to
// kThreadCacheLargeSizeThreshold (kPartitionAllocLargeThreadCacheSize), except
// on Android devices with less than 3.2 GiB. Runs once every thread-cached
// root exists, with gArenaLock held.
void FinishThreadCacheSetup() {
  if (gThreadCacheSetupDone) {
    return;
  }
  gThreadCacheSetupDone = true;
  if (gProcessKind != ProcessKind::Content) {
    return;
  }
#ifdef ANDROID
  double physicalMemory =
      double(sysconf(_SC_PHYS_PAGES)) * double(sysconf(_SC_PAGESIZE));
  if (physicalMemory < 3.2 * 1024 * 1024 * 1024) {
    return;
  }
#endif
  gLargestCachedSize = pa::kThreadCacheLargeSizeThreshold;
  pa::ThreadCache::SetLargestCachedSize(gLargestCachedSize);
}

// Chromium's kFirstPAPurgeOrReclaimDelay.
constexpr int64_t kFirstPurgeDelayMicros = 60 * 1000 * 1000;
constexpr int64_t kBackgroundReclaimDelayMicros = 10 * 1000 * 1000;
std::atomic<bool> gReclaimAllPending{false};

}  // namespace

// Gives the main root its thread cache once the process is up, the way
// Chromium does after its early allocations, and registers it with the
// memory reclaimer (which allocates, so it cannot happen on first use).
__attribute__((constructor)) static void FinishMainRootSetup() {
  pa::PartitionRoot* root = MainRoot();
  gProcessKind = GetProcessKind();
#ifdef XP_WIN
  // As Chromium does for its browser process.
  if (gProcessKind == ProcessKind::Parent) {
    pa::SetRetryOnCommitFailure(true);
  }
#endif
  ConfigureMallocRoot(root);
  root->EnableThreadCacheIfSupported();
  pa::MemoryReclaimer::Instance()->RegisterPartition(root);
  int64_t firstPurge = NowMicros() + kFirstPurgeDelayMicros;
  gNextReclaimMicros.store(firstPurge, std::memory_order_relaxed);
  gNextThreadCachePurgeMicros.store(firstPurge, std::memory_order_relaxed);
}

MOZ_MEMORY_API void* malloc_impl(size_t aSize) {
  pa::PartitionRoot* root = MallocRootOrNull();
  if (MOZ_UNLIKELY(!root)) {
    return EarlyMalloc(aSize);
  }
  return root->Alloc<kAllocFlags>(aSize);
}

MOZ_MEMORY_API void* calloc_impl(size_t aNum, size_t aSize) {
  size_t total;
  if (__builtin_mul_overflow(aNum, aSize, &total)) {
    return nullptr;
  }
  pa::PartitionRoot* root = MallocRootOrNull();
  if (MOZ_UNLIKELY(!root)) {
    return EarlyCalloc(aNum, aSize);
  }
  return root->Alloc<kZeroAllocFlags>(total);
}

MOZ_MEMORY_API void free_impl(void* aPtr) {
  if (MOZ_LIKELY(IsOwned(aPtr))) {
    pa::PartitionRoot::FreeInUnknownRoot(aPtr);
  } else if (aPtr) {
    FreeUnowned(aPtr);
  }
}

MOZ_MEMORY_API void* realloc_impl(void* aPtr, size_t aSize) {
  pa::PartitionRoot* root = MallocRootOrNull();
  if (MOZ_UNLIKELY(!root)) {
    return EarlyRealloc(aPtr, aSize);
  }
  if (!aPtr || IsOwned(aPtr)) {
    return root->Realloc<kAllocFlags>(aPtr, aSize, "");
  }
  return ReallocUnowned(aPtr, aSize, malloc_impl);
}

MOZ_MEMORY_API void* memalign_impl(size_t aAlignment, size_t aSize) {
  pa::PartitionRoot* root = MallocRootOrNull();
  if (MOZ_UNLIKELY(!root)) {
    return EarlyMemalign(aAlignment, aSize);
  }
  if (aAlignment <= pa::internal::kAlignment) {
    return root->Alloc<kAllocFlags>(aSize);
  }
  if (aAlignment > pa::internal::kMaxSupportedAlignment) {
    return BigAlignedAlloc(aAlignment, aSize);
  }
  return root->AlignedAlloc<kAllocFlags>(aAlignment, aSize);
}

ALT_DEFINE_MEMALIGN_VARIANTS()

MOZ_MEMORY_API size_t malloc_usable_size_impl(usable_ptr_t aPtr) {
  return OwnedSize(aPtr);
}

MOZ_MEMORY_API size_t malloc_good_size_impl(size_t aSize) {
  pa::PartitionRoot* root = MainRootOrNull();
  return root ? root->AllocationCapacityFromRequestedSize(aSize) : aSize;
}

namespace {

bool IsArrayBufferArena(const arena_params_t* aParams) {
  return aParams && aParams->mLabel &&
         !strcmp(aParams->mLabel, "Array buffer contents");
}

pa::PartitionRoot* NewArenaRoot(arena_id_t aId, size_t aCacheIndex,
                                bool aAllowGiga = false) {
  pa::PartitionOptions opts;
  // As Blink's ArrayBuffer partition, for SpiderMonkey's up to 16 GiB
  // ArrayBuffers.
  if (aAllowGiga) {
    opts.allow_giga_allocations = pa::PartitionOptions::kAllowed;
  }
  if (aCacheIndex) {
    opts.thread_cache = pa::PartitionOptions::kEnabled;
    opts.thread_cache_index = aCacheIndex;
  } else {
    opts.thread_cache = pa::PartitionOptions::kDisabled;
  }
  opts.backup_ref_ptr = pa::PartitionOptions::kDisabled;
  pa::PartitionRoot* root =
      (new (gArenaStorage[aId]) pa::PartitionAllocator(opts))->root();
  if (aCacheIndex) {
    ConfigureMallocRoot(root);
  } else if (gVisibility.load(std::memory_order_relaxed) !=
             Visibility::Default) {
    AdjustSlotSpanRing(root);
  }
  __atomic_store_n(&gArenaRoots[aId], root, __ATOMIC_RELEASE);
  return root;
}

}  // namespace

MOZ_JEMALLOC_API arena_id_t
moz_create_arena_with_params(arena_params_t* aParams) {
  MainRoot();
  gArenaLock.Lock();
  arena_id_t id = 0;
  size_t cacheIndex = CacheIndexForArena(aParams);
  if (cacheIndex) {
    // Under the lock, so that FinishThreadCacheSetup cannot run in between.
    if (gArenaCount < kMaxArenas) {
      id = gArenaCount++;
      gCachedArenas[cacheIndex] = id;
      NewArenaRoot(id, cacheIndex);
    }
    if (cacheIndex == kBackgroundMallocArenaCacheIndex) {
      FinishThreadCacheSetup();
    }
    gArenaLock.Unlock();
    return id;
  }
  bool allowGiga = IsArrayBufferArena(aParams);
  if (gFreeArenaCount && !allowGiga) {
    id = gFreeArenas[--gFreeArenaCount];
    gArenaLock.Unlock();
    return id;
  }
  if (gArenaCount < kMaxArenas) {
    id = gArenaCount++;
  }
  gArenaLock.Unlock();
  if (id) {
    NewArenaRoot(id, 0, allowGiga);
  }
  return id;
}

MOZ_JEMALLOC_API void moz_dispose_arena(arena_id_t aId) {
  if (!aId || aId >= kMaxArenas || !gArenaRoots[aId]) {
    return;
  }
  gArenaRoots[aId]->PurgeMemory(kPurgeFlags);
  gArenaLock.Lock();
  if (!IsCachedArena(aId)) {
    gFreeArenas[gFreeArenaCount++] = aId;
  }
  gArenaLock.Unlock();
}

MOZ_JEMALLOC_API void* moz_arena_malloc(arena_id_t aId, size_t aSize) {
  return RootForArena(aId)->Alloc<kAllocFlags>(aSize);
}

MOZ_JEMALLOC_API void* moz_arena_calloc(arena_id_t aId, size_t aNum,
                                        size_t aSize) {
  size_t total;
  if (__builtin_mul_overflow(aNum, aSize, &total)) {
    return nullptr;
  }
  return RootForArena(aId)->Alloc<kZeroAllocFlags>(total);
}

MOZ_JEMALLOC_API void* moz_arena_realloc(arena_id_t aId, void* aPtr,
                                         size_t aSize) {
  pa::PartitionRoot* root = RootForArena(aId);
  if (!aPtr || IsOwned(aPtr)) {
    return root->Realloc<kAllocFlags>(aPtr, aSize, "");
  }
  return ReallocUnowned(
      aPtr, aSize, [root](size_t aN) { return root->Alloc<kAllocFlags>(aN); });
}

MOZ_JEMALLOC_API void moz_arena_free(arena_id_t, void* aPtr) {
  free_impl(aPtr);
}

MOZ_JEMALLOC_API void* moz_arena_memalign(arena_id_t aId, size_t aAlignment,
                                          size_t aSize) {
  pa::PartitionRoot* root = RootForArena(aId);
  if (aAlignment <= pa::internal::kAlignment) {
    return root->Alloc<kAllocFlags>(aSize);
  }
  if (aAlignment > pa::internal::kMaxSupportedAlignment) {
    return BigAlignedAlloc(aAlignment, aSize);
  }
  return root->AlignedAlloc<kAllocFlags>(aAlignment, aSize);
}

namespace {

class TotalsDumper : public pa::PartitionStatsDumper {
 public:
  void PartitionDumpTotals(const char*,
                           const pa::PartitionMemoryStats* aStats) override {
    mMapped += aStats->total_mmapped_bytes;
    mCommitted += aStats->total_committed_bytes;
    mAllocated += aStats->total_allocated_bytes;
    mResident += aStats->total_resident_bytes;
    mActive += aStats->total_active_bytes;
    mDecommittable += aStats->total_decommittable_bytes;
    mDiscardable += aStats->total_discardable_bytes;
    if (aStats->has_thread_cache) {
      mThreadCache += aStats->all_thread_caches_stats.bucket_total_memory;
    }
  }
  void PartitionsDumpBucketStats(
      const char*, const pa::PartitionBucketMemoryStats*) override {}

  size_t mMapped = 0;
  size_t mCommitted = 0;
  size_t mAllocated = 0;
  size_t mResident = 0;
  size_t mActive = 0;
  size_t mDecommittable = 0;
  size_t mDiscardable = 0;
  size_t mThreadCache = 0;
};

}  // namespace

MOZ_JEMALLOC_API void jemalloc_stats_internal(jemalloc_stats_t* aStats,
                                              jemalloc_bin_stats_t*) {
  if (!aStats) {
    return;
  }
  memset(aStats, 0, sizeof(*aStats));
  TotalsDumper dumper;
  size_t roots = 0;
  ForEachRoot([&](pa::PartitionRoot* aRoot) {
    aRoot->DumpStats("moz", /* is_light_dump */ true,
                     /* populate_discardable_bytes */ true, &dumper);
    roots++;
  });
  aStats->narenas = roots;
  aStats->quantum = pa::internal::kAlignment;
  aStats->page_size = PageSize();
  aStats->real_page_size = PageSize();
  aStats->chunksize = pa::internal::kSuperPageSize;
  aStats->mapped = dumper.mMapped;
  // The roots count slots held by thread caches as allocated.
  aStats->allocated = dumper.mAllocated > dumper.mThreadCache
                          ? dumper.mAllocated - dumper.mThreadCache
                          : dumper.mAllocated;
  aStats->bin_unused = dumper.mThreadCache;
  aStats->waste =
      dumper.mResident > dumper.mActive + dumper.mDecommittable
          ? dumper.mResident - dumper.mActive - dumper.mDecommittable
          : 0;
  aStats->pages_dirty = dumper.mDecommittable;
  aStats->pages_madvised = dumper.mCommitted > dumper.mResident
                               ? dumper.mCommitted - dumper.mResident
                               : 0;
}

MOZ_JEMALLOC_API size_t jemalloc_stats_num_bins() { return 0; }

MOZ_JEMALLOC_API void jemalloc_stats_lite(jemalloc_stats_lite_t* aStats) {
  if (!aStats) {
    return;
  }
  size_t allocated = 0;
  ForEachRoot([&](pa::PartitionRoot* aRoot) {
    allocated += aRoot->get_total_size_of_allocated_bytes();
  });
  aStats->allocated_bytes = allocated;
  aStats->num_operations = 0;
}

// mozjemalloc gives the main thread an arena of its own (see the
// jemalloc_thread_local_arena call next to this one's), so that it never waits
// for the arena lock while other threads allocate. Without that, a content
// process main thread spent much of tsvgr_opacity's small-group-opacity test
// in ThreadCache::FillBucket waiting for the main root's lock, held by Stylo
// threads refilling their own thread caches. The main thread here gets its own
// root, with a thread cache in the slot Chromium's shim uses for its second
// partition. That removed the main thread's lock waits and made
// small-group-opacity 12% faster on Linux. It needs to exist before
// FinishThreadCacheSetup.
MOZ_JEMALLOC_API void jemalloc_set_main_thread() {
  MainRoot();
  gArenaLock.Lock();
  if (gThreadCacheSetupDone || gCachedArenas[kMainThreadCacheIndex] ||
      gArenaCount >= kMaxArenas) {
    gArenaLock.Unlock();
    return;
  }
  arena_id_t id = gArenaCount++;
  gCachedArenas[kMainThreadCacheIndex] = id;
  pa::PartitionOptions opts;
  opts.thread_cache = pa::PartitionOptions::kEnabled;
  opts.thread_cache_index = kMainThreadCacheIndex;
  opts.backup_ref_ptr = pa::PartitionOptions::kDisabled;
  opts.allow_giga_allocations = pa::PartitionOptions::kAllowed;
  // A PartitionRoot rather than a PartitionAllocator, which refuses the slots
  // of Chromium's malloc partitions.
  static_assert(sizeof(pa::PartitionRoot) <= sizeof(gArenaStorage[0]));
  pa::PartitionRoot* root = new (gArenaStorage[id]) pa::PartitionRoot(opts);
  ConfigureMallocRoot(root);
  __atomic_store_n(&gArenaRoots[id], root, __ATOMIC_RELEASE);
  gArenaLock.Unlock();
  pa::MemoryReclaimer::Instance()->RegisterPartition(root);
  // Creates the main thread's thread cache in that slot.
  pa::PartitionRoot::FreeInUnknownRoot(root->Alloc<kAllocFlags>(1));
  gMainThreadRoot.store(root, std::memory_order_relaxed);
}

MOZ_JEMALLOC_API void jemalloc_purge_freed_pages() {
  pa::ThreadCache::PurgeCurrentThread();
  pa::MemoryReclaimer::Instance()->ReclaimAll();
}

MOZ_JEMALLOC_API void jemalloc_free_dirty_pages() {
  pa::ThreadCache::PurgeAllThread();
  pa::MemoryReclaimer::Instance()->ReclaimAll();
}

MOZ_JEMALLOC_API void jemalloc_free_excess_dirty_pages() {
  pa::MemoryReclaimer::Instance()->ReclaimFast();
}

// ContentChild sets 4 for foreground content processes, -2 for background
// ones and 0 otherwise. Chromium's OnForegrounded / OnBackgrounded for
// renderers: the larger thread cache and empty slot span ring only in the
// foreground, and in the background no periodic reclaim, but one full reclaim
// 10 s later.
MOZ_JEMALLOC_API void moz_set_max_dirty_page_modifier(int32_t aModifier) {
  if (gProcessKind != ProcessKind::Content) {
    return;
  }
  Visibility visibility = aModifier > 0   ? Visibility::Foreground
                          : aModifier < 0 ? Visibility::Background
                                          : Visibility::Default;
  if (gVisibility.exchange(visibility, std::memory_order_relaxed) ==
      visibility) {
    return;
  }
  gArenaLock.Lock();
  FinishThreadCacheSetup();
  pa::ThreadCache::SetLargestCachedSize(
      visibility == Visibility::Background
          ? pa::kThreadCacheDefaultSizeThreshold
          : gLargestCachedSize);
  gArenaLock.Unlock();
  ForEachRoot([](pa::PartitionRoot* aRoot) { AdjustSlotSpanRing(aRoot); });
  int64_t now = NowMicros();
  if (visibility == Visibility::Background) {
    gReclaimAllPending.store(true, std::memory_order_relaxed);
    gNextReclaimMicros.store(now + kBackgroundReclaimDelayMicros,
                             std::memory_order_relaxed);
  } else if (gNextReclaimMicros.load(std::memory_order_relaxed) == INT64_MAX) {
    gNextReclaimMicros.store(
        now + pa::MemoryReclaimer::Instance()
                  ->GetRecommendedReclaimIntervalInMicroseconds(),
        std::memory_order_relaxed);
  }
}

MOZ_JEMALLOC_API bool moz_enable_deferred_purge(bool aEnable) {
  return gDeferredPurge.exchange(aEnable);
}

// Runs MemoryReclaimer::ReclaimFast and ThreadCache::RunPeriodicPurge at the
// intervals PartitionAlloc recommends, which Chromium does from its own task
// runners.
MOZ_JEMALLOC_API may_purge_now_result_t moz_may_purge_now(bool aPeekOnly,
                                                          uint32_t, uint32_t,
                                                          purge_keep_going_t,
                                                          void*) {
  if (!gDeferredPurge.load(std::memory_order_relaxed)) {
    return Done;
  }
  int64_t now = NowMicros();
  bool reclaimDue = now >= gNextReclaimMicros.load(std::memory_order_relaxed);
  bool tcacheDue =
      now >= gNextThreadCachePurgeMicros.load(std::memory_order_relaxed);
  if (!reclaimDue && !tcacheDue) {
    return WantsLater;
  }
  if (aPeekOnly) {
    return NeedsMore;
  }
  gArenaLock.Lock();
  FinishThreadCacheSetup();
  gArenaLock.Unlock();
  if (reclaimDue) {
    auto* reclaimer = pa::MemoryReclaimer::Instance();
    if (gReclaimAllPending.exchange(false, std::memory_order_relaxed)) {
      reclaimer->ReclaimAll();
    } else {
      reclaimer->ReclaimFast();
    }
    gNextReclaimMicros.store(
        gVisibility.load(std::memory_order_relaxed) == Visibility::Background
            ? INT64_MAX
            : now + reclaimer->GetRecommendedReclaimIntervalInMicroseconds(),
        std::memory_order_relaxed);
  }
  if (tcacheDue) {
    pa::ThreadCache::RunPeriodicPurge();
    gNextThreadCachePurgeMicros.store(
        now + pa::ThreadCache::GetPeriodicPurgeNextIntervalInMicroseconds(),
        std::memory_order_relaxed);
  }
  return WantsLater;
}

MOZ_JEMALLOC_API void jemalloc_reset_small_alloc_randomization(bool) {}

MOZ_JEMALLOC_API void jemalloc_thread_local_arena(bool) {}

MOZ_JEMALLOC_API void jemalloc_ptr_info(const void* aPtr,
                                        jemalloc_ptr_info_t* aInfo) {
  size_t size = OwnedSize(aPtr);
  if (size > 1) {
    SetPtrInfo(aInfo, TagLiveAlloc, const_cast<void*>(aPtr), size);
  } else {
    SetPtrInfo(aInfo, TagUnknown, nullptr, 0);
  }
}

ALT_DEFINE_PROFILER_CALLBACKS_STUB()

#ifdef XP_DARWIN
// The hooks Chromium's macOS zone calls from force_lock / force_unlock /
// reinit_lock. Zone.c calls _malloc_postfork in both parent and child. On
// Linux, PartitionAlloc registers its own pthread_atfork handlers; Chromium
// has none on Android or Windows.
extern "C" void _malloc_prefork(void) {
  gForkPid = getpid();
  pa::PartitionAllocMallocHookOnBeforeForkInParent();
}

extern "C" void _malloc_postfork(void) {
  if (getpid() == gForkPid) {
    pa::PartitionAllocMallocHookOnAfterForkInParent();
  } else {
    pa::PartitionAllocMallocHookOnAfterForkInChild();
  }
  gForkPid = -1;
}
#endif

#if defined(__GLIBC__) && !defined(__UCLIBC__)
// As mozjemalloc does, so that libraries dlopen()ed with RTLD_DEEPBIND still
// use this allocator.
extern "C" {
MOZ_EXPORT void (*__free_hook)(void*) = free_impl;
MOZ_EXPORT void* (*__malloc_hook)(size_t) = malloc_impl;
MOZ_EXPORT void* (*__realloc_hook)(void*, size_t) = realloc_impl;
MOZ_EXPORT void* (*__memalign_hook)(size_t, size_t) = memalign_impl;
}
#endif

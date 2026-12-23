/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// mozmemory API (malloc_decls.h) implemented on top of WebKit's libpas, built
// as WebKit builds it for bmalloc (PAS_BMALLOC=1). This file stands in for the
// parts of WebKit's bmalloc that libpas expects (g_config, the SystemHeap
// hooks) and drives libpas the way bmalloc/bmalloc.cpp does.
//
// Every moz arena gets its own libpas auxiliary (primitive) heap, the same
// mechanism bmalloc uses for its Gigacage heaps. libpas cannot destroy a heap,
// so a disposed arena's heap is reused by the next arena; the scavenger
// returns its free pages like any other.

#include <atomic>
#include <bit>
#include <chrono>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#ifdef XP_WIN
#  include <intrin.h>
#  include <process.h>
#else
#  include <pthread.h>
#  include <unistd.h>
#endif
#ifdef XP_LINUX
#  include <errno.h>
#  include <sys/syscall.h>
#endif
#ifdef XP_DARWIN
#  include <sched.h>
#  include <sys/mman.h>
#endif

#include "AltCommon.h"
#include "mozilla/Attributes.h"
#include "mozilla/Likely.h"

// libpas headers include <stdatomic.h> and the system headers above, which
// must not end up inside the extern "C" blocks below.
#include <stdatomic.h>

extern "C" {
#include "bmalloc_heap.h"
#include "bmalloc_heap_inlines.h"
#include "bmalloc_heap_innards.h"
#include "bmalloc_heap_ref.h"
#include "bmalloc_heap_utils.h"
#include "bmalloc_type.h"
#include "pas_all_heaps.h"
#include "pas_baseline_allocator_table.h"
#include "pas_bitfit_directory.h"
#include "pas_bitfit_heap.h"
#include "pas_bitfit_view.h"
#include "pas_bitvector.h"
#include "pas_epoch.h"
#include "pas_heap_lock.h"
#include "pas_heap_summary.h"
#include "pas_local_allocator.h"
#include "pas_local_allocator_config_kind.h"
#include "pas_mar_registry.h"
#include "pas_page_malloc.h"
#include "pas_page_sharing_pool.h"
#include "pas_runtime_config.h"
#include "pas_scavenger.h"
#include "pas_segregated_directory.h"
#include "pas_segregated_exclusive_view.h"
#include "pas_segregated_heap.h"
#include "pas_segregated_size_directory.h"
#include "pas_segregated_view.h"
#include "pas_system_heap.h"
#include "pas_thread_local_cache.h"
#include "pas_thread_local_cache_layout.h"
#include "pas_thread_local_cache_node.h"
#include "pas_thread_suspend_lock.h"
#include "pas_utility_heap.h"
#include "pas_virtual_range.h"
}

using namespace mozilla::alt;

// WebKit keeps libpas' runtime configuration in WTF's g_config.
extern "C" {
alignas(16) Slot g_config[PAS_RUNTIME_CONFIG_RESERVED_SLOTS];
}

// WebKit's SystemHeap, which diverts bmalloc to system malloc when requested
// through the environment. Like WebKit by default, it is never enabled here.
extern "C" {
bool pas_system_heap_is_enabled(pas_heap_config_kind) { return false; }
bool pas_system_heap_should_supplant_bmalloc(pas_heap_config_kind) {
  return false;
}
void* pas_system_heap_malloc(size_t) { MOZ_CRASH("no system heap"); }
void* pas_system_heap_memalign(size_t, size_t) { MOZ_CRASH("no system heap"); }
void* pas_system_heap_realloc(void*, size_t) { MOZ_CRASH("no system heap"); }
void* pas_system_heap_malloc_untagged(size_t) { MOZ_CRASH("no system heap"); }
void* pas_system_heap_memalign_untagged(size_t, size_t) {
  MOZ_CRASH("no system heap");
}
void* pas_system_heap_realloc_untagged(void*, size_t) {
  MOZ_CRASH("no system heap");
}
void pas_system_heap_free(void*) { MOZ_CRASH("no system heap"); }
}

namespace {

inline size_t LibpasSize(const void* aPtr) {
  return aPtr ? bmalloc_get_allocation_size(const_cast<void*>(aPtr)) : 0;
}

constexpr size_t kMaxArenas = 1024;

// libpas keeps pointers to the type and heap ref, so slots never move.
struct Arena {
  bmalloc_type mType;
  pas_primitive_heap_ref mRef;
  char mLabel[128];
};

Arena gArenas[kMaxArenas];
StaticMutex gArenaLock;
size_t gArenaCount = 1;  // Id 0 is the common heap.
arena_id_t gFreeArenas[kMaxArenas];
size_t gFreeArenaCount = 0;
std::atomic<size_t> gLiveArenas{0};

inline pas_primitive_heap_ref* RefForArena(arena_id_t aId) {
  return aId && aId < kMaxArenas ? &gArenas[aId].mRef : nullptr;
}

void ScavengeThisThread() {
  pas_thread_local_cache_shrink(pas_thread_local_cache_try_get(),
                                pas_lock_is_not_held);
}

#if !defined(XP_DARWIN) && !defined(XP_WIN)
// libpas starts its scavenger thread from within an allocation, e.g. while it
// creates a thread's local cache. Firefox's pthread_create interposer
// allocates, which would reenter libpas there, so start the thread from
// outside libpas before the first allocation, and again after fork.
std::atomic<bool> gScavengerNeedsStart{true};

#  ifdef XP_LINUX
// Kernel thread ids of scavenger threads that may not have exited yet; see
// WaitForScavengerExit.
std::atomic<pid_t> gScavengerTids[4];

bool ThreadGone(pid_t aTid) {
  return syscall(SYS_tgkill, getpid(), aTid, 0) != 0 && errno == ESRCH;
}

void ScavengerDidStart() {
  pid_t tid = static_cast<pid_t>(syscall(SYS_gettid));
  for (auto& slot : gScavengerTids) {
    pid_t old = slot.load();
    if ((!old || ThreadGone(old)) && slot.compare_exchange_strong(old, tid)) {
      return;
    }
  }
}
#  endif

}  // namespace
extern "C" void _malloc_prefork(void);
extern "C" void _malloc_postfork(void);
namespace {

// Register the fork handlers on the first allocation, as mozjemalloc does in
// malloc_init, rather than from a static initializer. glibc runs child
// handlers in registration order, and while the child runs the handlers that
// come before ours the heap lock is still held from _malloc_prefork; any of
// them that allocates blocks forever. In PGO-instrumented Linux builds,
// build/unix/profiling's static initializer registers a child handler that
// strdups, and it ran before ours: the forked crashhelper daemon hung in it,
// was left behind when Firefox exited, and generate-profile timed out. That
// initializer allocates before it registers, so registering here puts ours
// first. pthread_atfork may allocate, which comes back through
// EnsureScavenger after gScavengerNeedsStart was cleared.
std::atomic<bool> gAtForkRegistered{false};

// The scavenger is also held back until XPCOM starts, as on macOS (see
// below), by jemalloc_set_main_thread. The fork server never starts XPCOM, so
// it never runs a scavenger thread, and _malloc_prefork has no thread to stop
// and wait for on each of its forks. Before this, content process startup
// (talos cpstartup) was 15% slower than with mozjemalloc on Linux, the only
// platform with a fork server. Children that start XPCOM get a scavenger
// then; children of processes that already had one restart it on their first
// allocation (see _malloc_postfork).
std::atomic<bool> gScavengerSuspended{false};

MOZ_NEVER_INLINE void StartScavenger() {
  gScavengerNeedsStart.store(false, std::memory_order_relaxed);
  if (!gAtForkRegistered.exchange(true)) {
    pthread_atfork(_malloc_prefork, _malloc_postfork, _malloc_postfork);
#  ifdef XP_LINUX
    pas_scavenger_did_start_callback = ScavengerDidStart;
#  endif
    pas_scavenger_suspend();
    gScavengerSuspended.store(true);
    return;
  }
  if (pas_scavenger_did_create_eligible()) {
    pas_scavenger_notify_eligibility_if_needed();
  }
}

inline void EnsureScavenger() {
  if (MOZ_UNLIKELY(gScavengerNeedsStart.load(std::memory_order_relaxed))) {
    StartScavenger();
  }
}
#else
// libpas would start its scavenger thread during the first allocations, so
// every process that links mozglue becomes multithreaded almost immediately.
// Once a process has ever had a second thread, the objc runtime treats its
// fork() children as unsafe: the first use of a class whose +initialize has
// not run yet aborts with "may have been in progress in another thread when
// fork() was called". crashhelper links mozglue, is single-threaded otherwise,
// and calls fork() in daemonize(); with the scavenger running, its child
// aborted and every crash test timed out on macOS CI (macOS 15; macOS 27 does
// not abort). So hold the thread back until XPCOM starts, which crashhelper
// never does: see jemalloc_set_main_thread, which nsThreadManager::Init calls
// in every XPCOM process.
//
// On Windows, the thread would also be running while wmain installs the DLL
// blocklist's LdrLoadDll hook. A talos process crashed 2 s after starting with
// its only other thread, started by _beginthreadex as libpas' is, executing
// the middle of the hook's patch in LdrLoadDll's prologue, as a thread that
// was already in LdrLoadDll when the patch was written would.
std::atomic<bool> gScavengerNeedsSuspend{true};
std::atomic<bool> gScavengerSuspended{false};

MOZ_NEVER_INLINE void SuspendScavenger() {
  if (gScavengerNeedsSuspend.exchange(false)) {
    pas_scavenger_suspend();
    gScavengerSuspended.store(true);
  }
}

inline void EnsureScavenger() {
  if (MOZ_UNLIKELY(gScavengerNeedsSuspend.load(std::memory_order_relaxed))) {
    SuspendScavenger();
  }
}
#endif

// libpas' inline allocation paths round the size up without an overflow check,
// so with a warm thread-local cache a request close to SIZE_MAX (e.g.
// malloc(SIZE_MAX)) wraps into the smallest size class and returns a 16-byte
// block instead of failing. moz_xmalloc then never sees null, and the OOM
// crash tests (CRASH_OOM in nsTestCrasher.cpp) failed. Nothing can be
// allocated past PTRDIFF_MAX anyway, so refuse those sizes up front.
inline bool TooLarge(size_t aSize) { return MOZ_UNLIKELY(aSize > PTRDIFF_MAX); }

// libpas only reallocates in place when the new size fits in the block it
// already has, so growing a block always allocates, copies and frees it.
// mozjemalloc extends large blocks in place instead, and code that grows a
// buffer in small steps relies on that. On macOS the GPU process's Metal
// shader cache (libCoreFSCache's fscache_open_worker) grows its buffer that way
// at every startup and fixes up pointers into it each time it moves; with
// libpas that took ~40 more samples of Renderer time in every talos startup
// profile, and ts_paint and sessionrestore regressed by ~50%. So when a block
// of at least a page grows by less than half, allocate half as much again, as
// the callers that grow geometrically (nsTArray, strings) already do. That
// halved the shader cache's cost; the big blocks below removed the rest.
constexpr size_t kReallocSlackMinSize = 4096;

inline size_t ReallocSize(size_t aOldSize, size_t aSize) {
  if (aOldSize < kReallocSlackMinSize || aSize <= aOldSize) {
    return aSize;
  }
  size_t grown = aOldSize + aOldSize / 2;
  return grown > aSize && !TooLarge(grown) ? grown : aSize;
}

#ifdef XP_DARWIN
// With the slack above the shader cache still took ~15 more Renderer samples
// per startup than with mozjemalloc: its buffer grows to several megabytes,
// and each move copies all of it and relocates the pointers into it.
// mozjemalloc grows such huge blocks in place, by mapping the address space
// that follows them. So once a block grows past kBigBlockMinSize, it moves to
// a mapping of its own, twice as large as needed (address space only; pages
// are faulted in as they are used), where it then grows in place, and which is
// extended in place when the following address space is free. This made macOS
// ts_paint, sessionrestore and startup_about_home_paint 20-30% faster, on par
// with mozjemalloc.
constexpr size_t kBigBlockMinSize = 1024 * 1024;
constexpr size_t kMaxBigBlocks = 512;

struct BigBlock {
  char* mBase;
  size_t mSize;
  size_t mReserved;
};

BigBlock gBigBlocks[kMaxBigBlocks];
std::atomic<size_t> gBigBlockCount{0};
std::atomic_flag gBigBlockLock = ATOMIC_FLAG_INIT;

void LockBigBlocks() {
  while (gBigBlockLock.test_and_set(std::memory_order_acquire)) {
    sched_yield();
  }
}

void UnlockBigBlocks() { gBigBlockLock.clear(std::memory_order_release); }

// Called with the lock held.
BigBlock* FindBigBlock(const void* aPtr) {
  size_t count = gBigBlockCount.load(std::memory_order_relaxed);
  for (size_t i = 0; i < count; i++) {
    if (gBigBlocks[i].mBase == aPtr) {
      return &gBigBlocks[i];
    }
  }
  return nullptr;
}

size_t BigBlockSize(const void* aPtr) {
  if (!gBigBlockCount.load(std::memory_order_relaxed)) {
    return 0;
  }
  LockBigBlocks();
  BigBlock* block = FindBigBlock(aPtr);
  size_t size = block ? block->mSize : 0;
  UnlockBigBlocks();
  return size;
}

size_t BigBlockReservation(size_t aSize) {
  constexpr size_t mask = kBigBlockMinSize - 1;
  if (aSize > (PTRDIFF_MAX - mask) / 2) {
    return 0;
  }
  return (aSize * 2 + mask) & ~mask;
}

char* MapBigBlock(size_t aSize, void* aHint = nullptr) {
  void* p =
      mmap(aHint, aSize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0);
  return p == MAP_FAILED ? nullptr : static_cast<char*>(p);
}

// Copies aOldSize bytes of aOld into a new big block, or returns null.
void* NewBigBlock(const void* aOld, size_t aOldSize, size_t aSize) {
  size_t reserved = BigBlockReservation(aSize);
  char* base = reserved ? MapBigBlock(reserved) : nullptr;
  if (!base) {
    return nullptr;
  }
  LockBigBlocks();
  size_t count = gBigBlockCount.load(std::memory_order_relaxed);
  if (count == kMaxBigBlocks) {
    UnlockBigBlocks();
    munmap(base, reserved);
    return nullptr;
  }
  gBigBlocks[count] = {base, aSize, reserved};
  gBigBlockCount.store(count + 1, std::memory_order_relaxed);
  UnlockBigBlocks();
  memcpy(base, aOld, aOldSize < aSize ? aOldSize : aSize);
  return base;
}

bool FreeBigBlock(void* aPtr) {
  if (!gBigBlockCount.load(std::memory_order_relaxed)) {
    return false;
  }
  LockBigBlocks();
  BigBlock* block = FindBigBlock(aPtr);
  if (!block) {
    UnlockBigBlocks();
    return false;
  }
  size_t reserved = block->mReserved;
  size_t count = gBigBlockCount.load(std::memory_order_relaxed) - 1;
  *block = gBigBlocks[count];
  gBigBlockCount.store(count, std::memory_order_relaxed);
  UnlockBigBlocks();
  munmap(aPtr, reserved);
  return true;
}

// aPtr is a big block. Small enough sizes go back to libpas; others stay in
// the mapping, which grows in place when it can.
void* ReallocBigBlock(void* aPtr, size_t aSize) {
  LockBigBlocks();
  BigBlock* block = FindBigBlock(aPtr);
  MOZ_RELEASE_ASSERT(block);
  size_t oldSize = block->mSize;
  size_t reserved = block->mReserved;
  if (aSize >= kBigBlockMinSize / 2 && aSize <= reserved) {
    block->mSize = aSize;
    UnlockBigBlocks();
    size_t page = PageSize();
    size_t keep = (aSize + page - 1) & ~(page - 1);
    size_t used = (oldSize + page - 1) & ~(page - 1);
    if (used > keep) {
      madvise(static_cast<char*>(aPtr) + keep, used - keep, MADV_FREE);
    }
    return aPtr;
  }
  if (aSize > reserved) {
    size_t newReserved = BigBlockReservation(aSize);
    char* end = static_cast<char*>(aPtr) + reserved;
    char* extension =
        newReserved ? MapBigBlock(newReserved - reserved, end) : nullptr;
    if (extension == end) {
      block->mSize = aSize;
      block->mReserved = newReserved;
      UnlockBigBlocks();
      return aPtr;
    }
    UnlockBigBlocks();
    if (extension) {
      munmap(extension, newReserved - reserved);
    }
    char* base = newReserved ? MapBigBlock(newReserved) : nullptr;
    if (!base) {
      return nullptr;
    }
    memcpy(base, aPtr, oldSize);
    LockBigBlocks();
    block = FindBigBlock(aPtr);
    *block = {base, aSize, newReserved};
    UnlockBigBlocks();
    munmap(aPtr, reserved);
    return base;
  }
  UnlockBigBlocks();
  void* p = bmalloc_try_allocate_inline(aSize);
  if (p) {
    memcpy(p, aPtr, aSize);
    FreeBigBlock(aPtr);
  }
  return p;
}

void BigBlockTotals(size_t* aAllocated, size_t* aMapped) {
  size_t page = PageSize();
  LockBigBlocks();
  size_t count = gBigBlockCount.load(std::memory_order_relaxed);
  for (size_t i = 0; i < count; i++) {
    *aAllocated += gBigBlocks[i].mSize;
    *aMapped += (gBigBlocks[i].mSize + page - 1) & ~(page - 1);
  }
  UnlockBigBlocks();
}
#else
constexpr size_t kBigBlockMinSize = SIZE_MAX;
inline void LockBigBlocks() {}
inline void UnlockBigBlocks() {}
inline size_t BigBlockSize(const void*) { return 0; }
inline void* NewBigBlock(const void*, size_t, size_t) { return nullptr; }
inline bool FreeBigBlock(void*) { return false; }
inline void* ReallocBigBlock(void*, size_t) { MOZ_CRASH(); }
inline void BigBlockTotals(size_t*, size_t*) {}
#endif

inline size_t OwnedSize(const void* aPtr) {
  size_t size = LibpasSize(aPtr);
  return size || !aPtr ? size : BigBlockSize(aPtr);
}

}  // namespace

MOZ_MEMORY_API void* malloc_impl(size_t aSize) {
  EnsureScavenger();
  if (TooLarge(aSize)) {
    return nullptr;
  }
  return bmalloc_try_allocate_inline(aSize);
}

MOZ_MEMORY_API void* calloc_impl(size_t aNum, size_t aSize) {
  EnsureScavenger();
  size_t total;
  if (__builtin_mul_overflow(aNum, aSize, &total) || TooLarge(total)) {
    return nullptr;
  }
  return bmalloc_try_allocate_zeroed_inline(total);
}

MOZ_MEMORY_API void free_impl(void* aPtr) {
  if (!aPtr || bmalloc_try_deallocate_inline_only(aPtr) ||
      bmalloc_try_deallocate_casual(aPtr) || FreeBigBlock(aPtr)) {
    return;
  }
  ForeignFree(aPtr);
}

MOZ_MEMORY_API void* realloc_impl(void* aPtr, size_t aSize) {
  EnsureScavenger();
  if (TooLarge(aSize)) {
    return nullptr;
  }
  size_t oldSize = LibpasSize(aPtr);
  if (!aPtr || oldSize) {
    size_t size = ReallocSize(oldSize, aSize);
    if (size >= kBigBlockMinSize && aSize > oldSize && aPtr) {
      if (void* result = NewBigBlock(aPtr, oldSize, aSize)) {
        free_impl(aPtr);
        return result;
      }
    }
    void* result = bmalloc_try_reallocate_inline(
        aPtr, size, pas_reallocate_free_if_successful);
    if (MOZ_UNLIKELY(!result && size != aSize)) {
      result = bmalloc_try_reallocate_inline(aPtr, aSize,
                                             pas_reallocate_free_if_successful);
    }
    return result;
  }
  if (BigBlockSize(aPtr)) {
    return ReallocBigBlock(aPtr, aSize);
  }
  return ForeignRealloc(aPtr, aSize, malloc_impl);
}

MOZ_MEMORY_API void* memalign_impl(size_t aAlignment, size_t aSize) {
  EnsureScavenger();
  if (TooLarge(aSize)) {
    return nullptr;
  }
  if (aAlignment < sizeof(void*)) {
    aAlignment = sizeof(void*);
  }
  return bmalloc_try_allocate_with_alignment_inline(aSize, aAlignment);
}

ALT_DEFINE_MEMALIGN_VARIANTS()

MOZ_MEMORY_API size_t malloc_usable_size_impl(usable_ptr_t aPtr) {
  return OwnedSize(aPtr);
}

namespace {
// libpas has no size-class rounding API: its size classes ("size directories")
// are created lazily per heap, and a size can be served by a larger existing
// class until a closer one exists. Returning aSize unchanged made callers that
// size buffers with malloc_good_size (AudioCompactor, LifoAlloc, SQLite's
// xRoundup) waste the rounding slack, which the AudioCompactor gtests catch.
// Measure one allocation per 16 bytes of size instead and remember it. A
// remembered size can only be larger than what libpas would now pick, which
// is still correct: the caller then just asks for that many bytes. Beyond the
// cached range libpas' medium and large allocations are page-granular.
constexpr size_t kGoodSizeQuantum = 16;
constexpr size_t kGoodSizeCacheMax = 64 * 1024;
std::atomic<uint32_t> gGoodSizes[kGoodSizeCacheMax / kGoodSizeQuantum + 1];
}  // namespace

MOZ_MEMORY_API size_t malloc_good_size_impl(size_t aSize) {
  if (aSize > kGoodSizeCacheMax) {
    size_t mask = PageSize() - 1;
    return aSize > SIZE_MAX - mask ? aSize : (aSize + mask) & ~mask;
  }
  size_t index = (aSize + kGoodSizeQuantum - 1) / kGoodSizeQuantum;
  if (uint32_t cached = gGoodSizes[index].load(std::memory_order_relaxed)) {
    return cached;
  }
  void* p = malloc_impl(index ? index * kGoodSizeQuantum : 1);
  if (!p) {
    return aSize;
  }
  size_t size = OwnedSize(p);
  free_impl(p);
  gGoodSizes[index].store(size, std::memory_order_relaxed);
  return size;
}

MOZ_JEMALLOC_API arena_id_t
moz_create_arena_with_params(arena_params_t* aParams) {
  gLiveArenas.fetch_add(1, std::memory_order_relaxed);
  gArenaLock.Lock();
  arena_id_t id = 0;
  if (gFreeArenaCount) {
    id = gFreeArenas[--gFreeArenaCount];
  } else if (gArenaCount < kMaxArenas) {
    id = gArenaCount++;
    Arena& arena = gArenas[id];
    snprintf(arena.mLabel, sizeof(arena.mLabel), "%s",
             aParams && aParams->mLabel ? aParams->mLabel : "moz_arena");
    arena.mType = BMALLOC_TYPE_INITIALIZER(1, 1, arena.mLabel);
    arena.mRef = BMALLOC_AUXILIARY_HEAP_REF_INITIALIZER(&arena.mType);
  }
  gArenaLock.Unlock();
  return id;
}

MOZ_JEMALLOC_API void moz_dispose_arena(arena_id_t aId) {
  gLiveArenas.fetch_sub(1, std::memory_order_relaxed);
  if (!RefForArena(aId)) {
    return;
  }
  gArenaLock.Lock();
  gFreeArenas[gFreeArenaCount++] = aId;
  gArenaLock.Unlock();
}

MOZ_JEMALLOC_API void* moz_arena_malloc(arena_id_t aId, size_t aSize) {
  EnsureScavenger();
  if (TooLarge(aSize)) {
    return nullptr;
  }
  if (pas_primitive_heap_ref* ref = RefForArena(aId)) {
    return bmalloc_try_allocate_auxiliary_inline(ref, aSize);
  }
  return malloc_impl(aSize);
}

MOZ_JEMALLOC_API void* moz_arena_calloc(arena_id_t aId, size_t aNum,
                                        size_t aSize) {
  EnsureScavenger();
  pas_primitive_heap_ref* ref = RefForArena(aId);
  if (!ref) {
    return calloc_impl(aNum, aSize);
  }
  size_t total;
  if (__builtin_mul_overflow(aNum, aSize, &total) || TooLarge(total)) {
    return nullptr;
  }
  return bmalloc_try_allocate_auxiliary_zeroed_inline(ref, total);
}

MOZ_JEMALLOC_API void* moz_arena_realloc(arena_id_t aId, void* aPtr,
                                         size_t aSize) {
  EnsureScavenger();
  pas_primitive_heap_ref* ref = RefForArena(aId);
  if (!ref) {
    return realloc_impl(aPtr, aSize);
  }
  if (TooLarge(aSize)) {
    return nullptr;
  }
  size_t oldSize = LibpasSize(aPtr);
  if (!aPtr || oldSize) {
    size_t size = ReallocSize(oldSize, aSize);
    void* result = bmalloc_try_reallocate_auxiliary_inline(
        aPtr, ref, size, pas_reallocate_free_if_successful);
    if (MOZ_UNLIKELY(!result && size != aSize)) {
      result = bmalloc_try_reallocate_auxiliary_inline(
          aPtr, ref, aSize, pas_reallocate_free_if_successful);
    }
    return result;
  }
  return ForeignRealloc(aPtr, aSize, [ref](size_t aN) {
    return bmalloc_try_allocate_auxiliary_inline(ref, aN);
  });
}

MOZ_JEMALLOC_API void moz_arena_free(arena_id_t, void* aPtr) {
  free_impl(aPtr);
}

MOZ_JEMALLOC_API void* moz_arena_memalign(arena_id_t aId, size_t aAlignment,
                                          size_t aSize) {
  EnsureScavenger();
  pas_primitive_heap_ref* ref = RefForArena(aId);
  if (!ref) {
    return memalign_impl(aAlignment, aSize);
  }
  if (TooLarge(aSize)) {
    return nullptr;
  }
  if (aAlignment < sizeof(void*)) {
    aAlignment = sizeof(void*);
  }
  return bmalloc_try_allocate_auxiliary_with_alignment_inline(ref, aSize,
                                                              aAlignment);
}

namespace {

bool AddDirectorySummary(pas_segregated_directory* aDirectory, void* aArg) {
  auto* summary = static_cast<pas_heap_summary*>(aArg);
  const pas_segregated_page_config* config =
      pas_segregated_page_config_kind_get_config(aDirectory->page_config_kind);
  for (size_t i = pas_segregated_directory_size(aDirectory); i--;) {
    *summary = pas_heap_summary_add(
        *summary, pas_segregated_view_compute_summary(
                      pas_segregated_directory_get(aDirectory, i), config));
  }
  return true;
}

// Covers every heap, libpas' own utility heap included, so that
// heap-allocated covers everything libpas has handed out. This doesn't use
// pas_all_heaps_compute_total_non_utility_summary: its segregated part tests
// pas_segregated_page_config_kind_is_utility the wrong way round and counts
// only the utility heap's pages. heap-allocated then left out every small and
// medium allocation, came out below what the memory reporters measure, and
// AWSY failed on the resulting negative heap-unclassified.
//
// This walks every page, so it is too slow to call on every profiler sample.
pas_heap_summary HeapSummary() {
  pas_heap_summary summary = pas_heap_summary_create_empty();
  pas_heap_lock_lock();
  pas_all_heaps_for_each_segregated_directory(AddDirectorySummary, &summary);
  summary = pas_heap_summary_add(
      summary, pas_heap_summary_add(
                   pas_all_heaps_compute_total_non_utility_bitfit_summary(),
                   pas_all_heaps_compute_total_non_utility_large_summary()));
  pas_heap_lock_unlock();
  return summary;
}

// Free objects that threads' local allocators have claimed: what is left of
// the bump region, and one object per bit still set in the allocator's bits.
// The same rules pas_enumerate_segregated_heaps uses to skip them. Other
// threads may be allocating from these as we read them, so this is only an
// estimate, which is fine for memory reports.
size_t LocalAllocatorFreeBytes() {
  size_t pageShift = pas_page_malloc_alignment_shift();
  size_t total = 0;
  pas_heap_lock_lock();
  for (pas_thread_local_cache_node* node = pas_thread_local_cache_node_first;
       node; node = node->next) {
    pas_thread_local_cache* cache = node->cache;
    if (!cache) {
      continue;
    }
    pas_lock_lock(&node->scavenger_lock);
    pas_thread_local_cache_layout_node layout;
    for (PAS_THREAD_LOCAL_CACHE_LAYOUT_EACH_ALLOCATOR(layout)) {
      if (!pas_thread_local_cache_layout_node_represents_allocator(layout)) {
        continue;
      }
      pas_allocator_index index =
          pas_thread_local_cache_layout_node_get_allocator_index_generic(
              layout);
      if (index >= cache->allocator_index_upper_bound) {
        break;
      }
      uintptr_t begin = pas_thread_local_cache_offset_of_allocator(index);
      uintptr_t end = pas_thread_local_cache_offset_of_allocator(
          index +
          pas_thread_local_cache_layout_node_num_allocator_indices(layout));
      bool committed = true;
      for (uintptr_t page = begin >> pageShift; page <= (end - 1) >> pageShift;
           ++page) {
        committed &= pas_bitvector_get(cache->pages_committed, page);
      }
      if (!committed) {
        continue;
      }
      auto* allocator = static_cast<pas_local_allocator*>(
          pas_thread_local_cache_get_local_allocator_direct(cache, index));
      pas_local_allocator_config_kind kind = allocator->config_kind;
      if (kind == pas_local_allocator_config_kind_null ||
          kind == pas_local_allocator_config_kind_unselected ||
          pas_local_allocator_config_kind_is_bitfit(kind) ||
          !allocator->page_ish) {
        continue;
      }
      size_t objects = 0;
      unsigned current = allocator->current_offset;
      unsigned last = allocator->end_offset;
      for (unsigned word = current; word < last; ++word) {
        uint64_t bits = word == current && allocator->current_word_is_valid
                            ? allocator->current_word
                            : allocator->bits[word];
        objects += std::popcount(bits);
      }
      total += allocator->remaining + objects * allocator->object_size;
    }
    pas_lock_unlock(&node->scavenger_lock);
  }
  pas_heap_lock_unlock();
  return total;
}

uint64_t NowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

}  // namespace

MOZ_JEMALLOC_API void jemalloc_stats_internal(jemalloc_stats_t* aStats,
                                              jemalloc_bin_stats_t*) {
  if (!aStats) {
    return;
  }
  memset(aStats, 0, sizeof(*aStats));
  // A thread's local allocator marks every free object of the page it
  // allocates from as allocated, and frees wait in the thread's deallocation
  // log, so with warm caches the summary counts their free objects as
  // allocated. about:memory then showed them as heap-unclassified: 22MB instead
  // of mozjemalloc's 5MB in xpcshell, +265-295% in AWSY's Linux and Windows
  // content processes. (On macOS the resident reporter happened to clear them
  // first, through jemalloc_purge_freed_pages.) Report them as free, as
  // mozjemalloc, which has no thread caches, would. Flushing the logs works
  // everywhere, but only macOS can stop another thread's local allocator (by
  // suspending the thread), so elsewhere count what the allocators hold and
  // subtract it. Only memory reports and startup call this.
  pas_scavenger_clear_all_caches();
  pas_heap_summary s = HeapSummary();
  size_t claimed = LocalAllocatorFreeBytes();
  aStats->narenas = 1 + gLiveArenas.load(std::memory_order_relaxed);
  aStats->page_size = PageSize();
  aStats->real_page_size = PageSize();
  aStats->mapped = s.committed + s.decommitted;
  aStats->allocated = s.allocated > claimed ? s.allocated - claimed : 0;
  BigBlockTotals(&aStats->allocated, &aStats->mapped);
  aStats->waste = s.free_ineligible_for_decommit;
  aStats->pages_dirty = s.free_eligible_for_decommit;
  aStats->pages_madvised = s.decommitted;
  aStats->bookkeeping = s.meta;
  aStats->bin_unused = s.cached + claimed;
}

MOZ_JEMALLOC_API size_t jemalloc_stats_num_bins() { return 0; }

MOZ_JEMALLOC_API void jemalloc_stats_lite(jemalloc_stats_lite_t* aStats) {
  if (!aStats) {
    return;
  }
  // The profiler's memory counter calls this on every sample, about once per
  // millisecond, and HeapSummary walks every page: refresh at most once a
  // second.
  static std::atomic<uint64_t> sLastRefreshMs{0};
  static std::atomic<size_t> sAllocated{0};
  uint64_t now = NowMs();
  uint64_t last = sLastRefreshMs.load(std::memory_order_relaxed);
  if ((!last || now - last >= 1000) &&
      sLastRefreshMs.compare_exchange_strong(last, now,
                                             std::memory_order_relaxed)) {
    sAllocated.store(HeapSummary().allocated, std::memory_order_relaxed);
  }
  aStats->allocated_bytes = sAllocated.load(std::memory_order_relaxed);
  aStats->num_operations = 0;
}

MOZ_JEMALLOC_API void jemalloc_set_main_thread() {
  EnsureScavenger();
  pas_scavenger_max_epoch_delta = 1000ull * 1000ull * 1000ull;
  if (gScavengerSuspended.exchange(false)) {
    pas_scavenger_resume();
  }
}

// Same as bmalloc::api::scavenge().
MOZ_JEMALLOC_API void jemalloc_purge_freed_pages() {
  pas_scavenger_run_synchronously_now();
  ScavengeThisThread();
}

MOZ_JEMALLOC_API void jemalloc_free_dirty_pages() {
  jemalloc_purge_freed_pages();
}

// Only what the scavenger's own age policy would decommit on its next tick.
MOZ_JEMALLOC_API void jemalloc_free_excess_dirty_pages() {
  uint64_t epoch = pas_get_epoch();
  pas_physical_page_sharing_pool_scavenge(
      epoch > pas_scavenger_max_epoch_delta
          ? epoch - pas_scavenger_max_epoch_delta
          : PAS_EPOCH_MIN);
}

MOZ_JEMALLOC_API void moz_set_max_dirty_page_modifier(int32_t) {}

MOZ_JEMALLOC_API bool moz_enable_deferred_purge(bool) { return false; }

MOZ_JEMALLOC_API may_purge_now_result_t moz_may_purge_now(bool, uint32_t,
                                                          uint32_t,
                                                          purge_keep_going_t,
                                                          void*) {
  return Done;
}

MOZ_JEMALLOC_API void jemalloc_reset_small_alloc_randomization(bool) {}

MOZ_JEMALLOC_API void jemalloc_thread_local_arena(bool) {}

MOZ_JEMALLOC_API void jemalloc_ptr_info(const void* aPtr,
                                        jemalloc_ptr_info_t* aInfo) {
  if (size_t size = OwnedSize(aPtr)) {
    SetPtrInfo(aInfo, TagLiveAlloc, const_cast<void*>(aPtr), size);
  } else {
    SetPtrInfo(aInfo, TagUnknown, nullptr, 0);
  }
}

ALT_DEFINE_PROFILER_CALLBACKS_STUB()

#ifndef XP_WIN
// libpas registers no fork handlers (WebKit never forks a process that keeps
// using bmalloc), so these do what mozjemalloc's do: make the allocator's
// state consistent at fork() so that the child can keep allocating.
//
// Holding the heap lock is not enough on its own. The scavenger thread takes
// other libpas locks without the heap lock, e.g. a thread-local cache's
// scavenger_lock and segregated page locks, while it decommits. If fork()
// lands then, the child inherits a lock that no thread will ever release, and
// its first allocation that needs it spins forever. On Linux this happened
// constantly: content processes are forked from the fork server, which
// Firefox assumes is single-threaded but which runs the scavenger with libpas.
// The forked processes hung without a crash report (they are the fork
// server's children, so the harness does not dump them) and most browser
// tests timed out. So stop the scavenger before taking the heap lock. (The
// fork server no longer runs a scavenger at all, see StartScavenger, but other
// processes that fork still can.)
//
// pas_scavenger_suspend returns as soon as the scavenger thread has marked
// itself as gone, but the thread (detached, so it can't be joined) still has
// to return and run its TLS destructors. Those destroy its thread-local cache,
// which flushes its deallocation log under page locks, and mozglue's thread
// wrapper frees memory too. Forking in that window still left an occasional
// child spinning on a lock: a content process that never started, or a
// preallocated one that never shut down (AsyncShutdown timeouts at the end of
// most web-platform-tests chunks). So on Linux and Android, where the fork
// server forks all the time, also wait until the kernel reports the thread
// gone. The wait is bounded in case its thread id was already reused.
//
// The child may not unlock a lock taken by the parent, so it reinitializes
// the heap lock and the scavenger's locks and condition variable, drops the
// suspension, and lets the next allocation start a new scavenger thread.
//
// That covers the fork server, which has no other threads. A process that has
// other threads and forks a child that keeps allocating (the ProfileLock gtest
// does) can still fork while one of those threads holds a page lock, a view's
// ownership or commit lock, or a thread-local cache lock, e.g. while it frees
// an object or refills its cache. The child then blocked forever on the first
// such lock it needed. mozjemalloc avoids this by taking all of its locks
// before fork(), but libpas can't do that: page locks are taken in address
// order, a view's ownership lock is taken before the heap lock, the heap lock
// is taken before a thread-local cache's scavenger_lock and that before page
// locks, and new views appear while the locks would be taken. So instead, the
// child resets every libpas lock that is held, which it can do safely because
// it is the only thread. A thread that was in the middle of changing a page
// may leave it half-updated in the child; children of such processes exec or
// exit soon after, and a rare inconsistency is better than a certain hang.
// Only held locks are written, so the child doesn't copy every page that has
// a view on it.
namespace {
pid_t gForkPid = -1;

void ResetLock(pas_lock* aLock) {
  pas_lock unlocked;
  pas_lock_construct(&unlocked);
  if (memcmp(aLock, &unlocked, sizeof(unlocked))) {
    *aLock = unlocked;
  }
}

bool ResetSizeDirectoryLocks(pas_segregated_heap*,
                             pas_segregated_size_directory* aDirectory, void*) {
  pas_segregated_directory* directory = &aDirectory->base;
  size_t size = pas_segregated_directory_size(directory);
  for (size_t i = 0; i < size; i++) {
    pas_segregated_view view = pas_segregated_directory_get(directory, i);
    if (view && pas_segregated_view_is_some_exclusive(view)) {
      pas_segregated_exclusive_view* exclusive =
          pas_segregated_view_get_exclusive(view);
      ResetLock(&exclusive->ownership_lock);
      ResetLock(&exclusive->commit_lock);
    }
  }
  return true;
}

bool ResetSegregatedHeapLocks(pas_segregated_heap* aHeap,
                              const pas_heap_config*, void*) {
  pas_segregated_heap_for_each_size_directory(aHeap, ResetSizeDirectoryLocks,
                                              nullptr);
  pas_bitfit_heap* bitfit =
      pas_compact_atomic_bitfit_heap_ptr_load(&aHeap->bitfit_heap);
  if (!bitfit) {
    return true;
  }
  for (unsigned v = 0; v < PAS_NUM_BITFIT_PAGE_CONFIG_VARIANTS; v++) {
    pas_bitfit_directory* directory = pas_bitfit_heap_get_directory(
        bitfit, static_cast<pas_bitfit_page_config_variant>(v));
    unsigned size = pas_bitfit_directory_size(directory);
    for (unsigned i = 0; i < size; i++) {
      if (pas_bitfit_view* view = pas_bitfit_directory_get_view(directory, i)) {
        ResetLock(&view->ownership_lock);
        ResetLock(&view->commit_lock);
      }
    }
  }
  return true;
}

void ResetLocksInChild() {
  for (pas_thread_local_cache_node* node = pas_thread_local_cache_node_first;
       node; node = node->next) {
    ResetLock(&node->page_lock);
    ResetLock(&node->scavenger_lock);
  }
  if (pas_baseline_allocator_table) {
    for (unsigned i = 0; i < PAS_NUM_BASELINE_ALLOCATORS; i++) {
      ResetLock(&pas_baseline_allocator_table[i].lock);
    }
  }
  ResetLock(&pas_virtual_range_common_lock);
  ResetLock(&pas_thread_local_cache_layout_hashtable_lock);
  ResetLock(&pas_thread_suspend_lock);
#  ifdef XP_DARWIN
  ResetLock(&pas_mar_global_registry.lock);
#  endif
  pas_heap_lock_lock();
  pas_all_heaps_for_each_segregated_heap(ResetSegregatedHeapLocks, nullptr);
  pas_heap_lock_unlock();
}

void WaitForScavengerExit() {
#  ifdef XP_LINUX
  for (auto& slot : gScavengerTids) {
    if (pid_t tid = slot.load()) {
      for (int i = 0; i < 10000 && !ThreadGone(tid); i++) {
        usleep(100);
      }
      slot.store(0);
    }
  }
#  endif
}

// pas_scavenger_suspend wakes the scavenger thread, so it exits promptly
// rather than on its next tick, which would delay every content process
// launch.
void StopScavengerForFork() {
  pas_scavenger_suspend();
  WaitForScavengerExit();
}
}  // namespace

extern "C" void _malloc_prefork(void) {
  StopScavengerForFork();
  LockBigBlocks();
  pas_heap_lock_lock();
  gForkPid = getpid();
}

extern "C" void _malloc_postfork(void) {
  UnlockBigBlocks();
  if (getpid() == gForkPid) {
    pas_heap_lock_unlock();
    pas_scavenger_resume();
  } else {
    pas_lock_construct(&pas_heap_lock);
    ResetLocksInChild();
    if (pas_scavenger_data* data = pas_scavenger_data_instance) {
      pas_lock_construct(&data->lock);
      pas_condition_construct(&data->cond);
      pas_lock_construct(&data->foreign_work.lock);
    }
    pas_scavenger_should_suspend_count--;
    pas_scavenger_current_state = pas_scavenger_state_no_thread;
#  ifndef XP_DARWIN
    gScavengerNeedsStart.store(!gScavengerSuspended.load(),
                               std::memory_order_relaxed);
#  endif
#  ifdef XP_LINUX
    for (auto& slot : gScavengerTids) {
      slot.store(0);
    }
#  endif
  }
  gForkPid = -1;
}

#endif

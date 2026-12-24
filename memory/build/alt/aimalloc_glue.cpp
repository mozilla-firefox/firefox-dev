/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// The cold part of the mozmemory API for aimalloc (memory/aimalloc). The
// malloc family, the moz_arena_* allocation functions and the fork hooks are
// exported by the Rust crate itself; this file maps the rest onto its aim_*
// functions and gives Rust the foreign-pointer helpers.

#ifndef XP_WIN
#  include <pthread.h>
#  include <sys/mman.h>
#  include <time.h>
#  include <unistd.h>
#endif
#ifdef XP_LINUX
#  include <sys/syscall.h>
#endif

#include "AltCommon.h"
#include "aimalloc.h"
#include "mozilla/RandomNum.h"

using namespace mozilla::alt;

static_assert(sizeof(void*) == 8, "aimalloc is 64-bit only");
static_assert(sizeof(AimArenaParams) == 24);
static_assert(sizeof(AimStats) == 10 * sizeof(size_t));
static_assert(sizeof(AimBinStats) == 7 * sizeof(size_t));
static_assert(sizeof(AimPtrInfo) == 3 * sizeof(size_t));

// The constants memory/aimalloc/src/sys/*.rs declares by hand.
#ifdef XP_DARWIN
static_assert(PROT_NONE == 0 && PROT_READ == 1 && PROT_WRITE == 2);
static_assert(MAP_PRIVATE == 0x2 && MAP_FIXED == 0x10 && MAP_ANON == 0x1000);
static_assert(MADV_FREE_REUSABLE == 7 && MADV_FREE_REUSE == 8);
static_assert(CLOCK_UPTIME_RAW == 8);
static_assert(_SC_PAGESIZE == 29);
static_assert(sizeof(pthread_key_t) == sizeof(size_t));
#elif defined(XP_LINUX)
static_assert(PROT_NONE == 0 && PROT_READ == 1 && PROT_WRITE == 2);
static_assert(MAP_PRIVATE == 0x2 && MAP_FIXED == 0x10 &&
              MAP_ANONYMOUS == 0x20 && MAP_NORESERVE == 0x4000);
static_assert(MADV_DONTNEED == 4);
static_assert(CLOCK_MONOTONIC == 1);
#  ifdef ANDROID
static_assert(_SC_PAGESIZE == 0x27);
#  else
static_assert(_SC_PAGESIZE == 30);
#  endif
#  if defined(__x86_64__)
static_assert(SYS_futex == 202);
#    ifdef SYS_getrandom
static_assert(SYS_getrandom == 318);
#    endif
#  elif defined(__aarch64__)
static_assert(SYS_futex == 98);
#    ifdef SYS_getrandom
static_assert(SYS_getrandom == 278);
#    endif
#  endif
static_assert(sizeof(pthread_key_t) == sizeof(unsigned int));
#endif

#ifdef XP_WIN
static_assert(sizeof(SRWLOCK) == sizeof(size_t));

// The thread cache pointer (see key_get in memory/aimalloc/src/sys/windows.rs).
static thread_local void* sAimTls;
extern "C" void* aim_tls_get() { return sAimTls; }
extern "C" void aim_tls_set(void* aValue) { sAimTls = aValue; }

extern "C" bool aim_os_random(void* aBuf, size_t aLen) {
  return mozilla::GenerateRandomBytesFromOS(aBuf, aLen);
}

// Rust symbols aren't dllexported, so these export the arena functions.
extern "C" {
void* aim_win_moz_arena_malloc(arena_id_t, size_t);
void* aim_win_moz_arena_calloc(arena_id_t, size_t, size_t);
void* aim_win_moz_arena_realloc(arena_id_t, void*, size_t);
void aim_win_moz_arena_free(arena_id_t, void*);
void* aim_win_moz_arena_memalign(arena_id_t, size_t, size_t);
}

MOZ_JEMALLOC_API void* moz_arena_malloc(arena_id_t aId, size_t aSize) {
  return aim_win_moz_arena_malloc(aId, aSize);
}

MOZ_JEMALLOC_API void* moz_arena_calloc(arena_id_t aId, size_t aNum,
                                        size_t aSize) {
  return aim_win_moz_arena_calloc(aId, aNum, aSize);
}

MOZ_JEMALLOC_API void* moz_arena_realloc(arena_id_t aId, void* aPtr,
                                         size_t aSize) {
  return aim_win_moz_arena_realloc(aId, aPtr, aSize);
}

MOZ_JEMALLOC_API void moz_arena_free(arena_id_t aId, void* aPtr) {
  aim_win_moz_arena_free(aId, aPtr);
}

MOZ_JEMALLOC_API void* moz_arena_memalign(arena_id_t aId, size_t aAlignment,
                                          size_t aSize) {
  return aim_win_moz_arena_memalign(aId, aAlignment, aSize);
}
#endif

extern "C" void aim_foreign_free(void* aPtr) { ForeignFree(aPtr); }

extern "C" void* aim_foreign_realloc(void* aPtr, size_t aSize,
                                     uintptr_t aArena) {
  return ForeignRealloc(aPtr, aSize, [aArena](size_t aN) {
    return aArena ? moz_arena_malloc(aArena, aN) : malloc_impl(aN);
  });
}

MOZ_JEMALLOC_API arena_id_t
moz_create_arena_with_params(arena_params_t* aParams) {
  AimArenaParams p = {};
  if (aParams) {
    MOZ_RELEASE_ASSERT(!aParams->mChunkAllocator);
    p.max_dirty = aParams->mMaxDirty;
    p.inc_override = aParams->mMaxDirtyIncreaseOverride;
    p.dec_override = aParams->mMaxDirtyDecreaseOverride;
    p.flags = aParams->mFlags;
    p.is_js_malloc = aParams->mLabel && !strcmp(aParams->mLabel, "JS malloc");
  }
  return aim_arena_create(&p);
}

MOZ_JEMALLOC_API void moz_dispose_arena(arena_id_t aId) {
  aim_arena_dispose(aId);
}

MOZ_JEMALLOC_API void jemalloc_stats_internal(jemalloc_stats_t* aStats,
                                              jemalloc_bin_stats_t* aBins) {
  if (!aStats) {
    return;
  }
  AimStats s;
  AimBinStats bins[64];
  MOZ_RELEASE_ASSERT(aim_num_bins() <= 64);
  aim_stats(&s, aBins ? bins : nullptr);
  memset(aStats, 0, sizeof(*aStats));
  aStats->quantum = 16;
  aStats->quantum_max = 256;
  aStats->quantum_wide = 256;
  aStats->quantum_wide_max = 1024;
  aStats->subpage_max = AIM_PAGE_SIZE;
  aStats->large_max = 4 * 1024 * 1024;
  aStats->chunksize = AIM_SPAN_SIZE;
  aStats->page_size = AIM_PAGE_SIZE;
  aStats->real_page_size = PageSize();
  aStats->dirty_max = aim_arena_max_dirty(0);
  aStats->narenas = s.narenas;
  aStats->mapped = s.mapped;
  aStats->allocated = s.allocated;
  aStats->waste = s.waste;
  aStats->pages_dirty = s.pages_dirty;
  aStats->pages_fresh = s.pages_fresh;
  aStats->pages_madvised = s.pages_madvised;
  aStats->bookkeeping = s.bookkeeping;
  aStats->bin_unused = s.bin_unused;
  aStats->num_operations = s.num_operations;
  if (aBins) {
    for (size_t i = 0; i < aim_num_bins(); i++) {
      aBins[i].size = bins[i].size;
      aBins[i].num_non_full_runs = bins[i].num_non_full_runs;
      aBins[i].num_runs = bins[i].num_runs;
      aBins[i].bytes_unused = bins[i].bytes_unused;
      aBins[i].bytes_total = bins[i].bytes_total;
      aBins[i].bytes_per_run = bins[i].bytes_per_run;
      aBins[i].regions_per_run = bins[i].regions_per_run;
    }
  }
}

MOZ_JEMALLOC_API size_t jemalloc_stats_num_bins() { return aim_num_bins(); }

MOZ_JEMALLOC_API void jemalloc_stats_lite(jemalloc_stats_lite_t* aStats) {
  if (!aStats) {
    return;
  }
  aStats->allocated_bytes = aim_stats_lite();
  aStats->num_operations = 0;
}

MOZ_JEMALLOC_API void jemalloc_set_main_thread() {}

MOZ_JEMALLOC_API void jemalloc_purge_freed_pages() {}

MOZ_JEMALLOC_API void jemalloc_free_dirty_pages() { aim_purge_all(); }

MOZ_JEMALLOC_API void jemalloc_free_excess_dirty_pages() { aim_purge_excess(); }

MOZ_JEMALLOC_API void moz_set_max_dirty_page_modifier(int32_t aModifier) {
  aim_set_modifier(aModifier);
}

MOZ_JEMALLOC_API bool moz_enable_deferred_purge(bool aEnable) {
  return aim_enable_deferred(aEnable);
}

MOZ_JEMALLOC_API may_purge_now_result_t moz_may_purge_now(
    bool aPeekOnly, uint32_t aMinPurgeDelayMS, uint32_t aMaxPurgeDelayMS,
    purge_keep_going_t aKeepGoing, void* aClosure) {
  switch (aim_may_purge_now(aPeekOnly, aMinPurgeDelayMS, aMaxPurgeDelayMS,
                            aKeepGoing, aClosure)) {
    case 0:
      return Done;
    case 1:
      return NeedsMore;
    default:
      return WantsLater;
  }
}

MOZ_JEMALLOC_API void jemalloc_reset_small_alloc_randomization(bool) {}

MOZ_JEMALLOC_API void jemalloc_thread_local_arena(bool) {}

MOZ_JEMALLOC_API void jemalloc_ptr_info(const void* aPtr,
                                        jemalloc_ptr_info_t* aInfo) {
  AimPtrInfo info;
  aim_ptr_info(aPtr, &info);
  static const PtrInfoTag kTags[] = {TagUnknown, TagLiveAlloc, TagFreedAlloc,
                                     TagFreedPage};
  SetPtrInfo(aInfo, kTags[info.tag & 3], reinterpret_cast<void*>(info.addr),
             info.size);
}

ALT_DEFINE_PROFILER_CALLBACKS_STUB()

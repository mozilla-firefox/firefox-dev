/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// The cold part of the mozmemory API for aimalloc (memory/aimalloc). The
// malloc family, the moz_arena_* allocation functions and the fork hooks are
// exported by the Rust crate itself; this file maps the rest onto its aim_*
// functions and gives Rust the foreign-pointer helpers.

#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

#include "AltCommon.h"
#include "aimalloc.h"

using namespace mozilla::alt;

static_assert(sizeof(AimArenaParams) == 24);
static_assert(sizeof(AimStats) == 10 * sizeof(size_t));
static_assert(sizeof(AimBinStats) == 7 * sizeof(size_t));
static_assert(sizeof(AimPtrInfo) == 3 * sizeof(size_t));
static_assert(AIM_PROT_NONE == PROT_NONE && AIM_PROT_READ == PROT_READ &&
              AIM_PROT_WRITE == PROT_WRITE);
static_assert(AIM_MAP_PRIVATE == MAP_PRIVATE && AIM_MAP_FIXED == MAP_FIXED &&
              AIM_MAP_ANON == MAP_ANON);
static_assert(AIM_MADV_FREE_REUSABLE == MADV_FREE_REUSABLE &&
              AIM_MADV_FREE_REUSE == MADV_FREE_REUSE);
static_assert(AIM_CLOCK_UPTIME_RAW == CLOCK_UPTIME_RAW);
static_assert(AIM_SC_PAGESIZE == _SC_PAGESIZE);
static_assert(sizeof(pthread_key_t) == sizeof(size_t));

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

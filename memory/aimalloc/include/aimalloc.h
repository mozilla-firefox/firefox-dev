/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// The cold API of aimalloc (memory/aimalloc/src/exports.rs), for
// memory/build/alt/aimalloc_glue.cpp. Every struct mirrors a #[repr(C)] Rust
// struct of word-sized fields; both sides assert the sizes.

#ifndef aimalloc_h
#define aimalloc_h

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
  size_t max_dirty;
  int32_t inc_override;
  int32_t dec_override;
  uint32_t flags;
  uint32_t is_js_malloc;
} AimArenaParams;

typedef struct {
  size_t narenas;
  size_t mapped;
  size_t allocated;
  size_t waste;
  size_t pages_dirty;
  size_t pages_fresh;
  size_t pages_madvised;
  size_t bookkeeping;
  size_t bin_unused;
  size_t num_operations;
} AimStats;

typedef struct {
  size_t size;
  size_t num_non_full_runs;
  size_t num_runs;
  size_t bytes_unused;
  size_t bytes_total;
  size_t bytes_per_run;
  size_t regions_per_run;
} AimBinStats;

typedef struct {
  size_t tag;  // 0 unknown, 1 live, 2 freed allocation, 3 freed page
  size_t addr;
  size_t size;
} AimPtrInfo;

// Constants the Rust side declares by hand.
#define AIM_PAGE_SIZE 16384
#define AIM_SPAN_SIZE (256 * 1024)
#define AIM_PROT_NONE 0
#define AIM_PROT_READ 1
#define AIM_PROT_WRITE 2
#define AIM_MAP_PRIVATE 0x2
#define AIM_MAP_FIXED 0x10
#define AIM_MAP_ANON 0x1000
#define AIM_MADV_FREE_REUSABLE 7
#define AIM_MADV_FREE_REUSE 8
#define AIM_CLOCK_UPTIME_RAW 8
#define AIM_SC_PAGESIZE 29

uintptr_t aim_arena_create(const AimArenaParams* aParams);
void aim_arena_dispose(uintptr_t aId);
size_t aim_arena_max_dirty(uintptr_t aId);
void aim_stats(AimStats* aStats, AimBinStats* aBins);
size_t aim_num_bins(void);
size_t aim_stats_lite(void);
void aim_ptr_info(const void* aPtr, AimPtrInfo* aInfo);
void aim_purge_all(void);
void aim_purge_excess(void);
void aim_set_modifier(int32_t aModifier);
bool aim_enable_deferred(bool aEnable);
uint32_t aim_may_purge_now(bool aPeekOnly, uint32_t aMinDelayMS,
                           uint32_t aMaxDelayMS, bool (*aKeepGoing)(void*),
                           void* aClosure);

// Implemented by the glue for Rust.
void aim_foreign_free(void* aPtr);
void* aim_foreign_realloc(void* aPtr, size_t aSize, uintptr_t aArena);

#ifdef __cplusplus
}
#endif

#endif  // aimalloc_h

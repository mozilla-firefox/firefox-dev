/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// Pieces of jemalloc5_glue.cpp that need jemalloc's internal headers.

#include "jemalloc/internal/jemalloc_preamble.h"

#include "jemalloc/internal/arena.h"
#include "jemalloc/internal/assert.h"
#include "jemalloc/internal/jemalloc_init.h"
#include "jemalloc/internal/jemalloc_internal_inlines_a.h"
#include "jemalloc/internal/jemalloc_internal_inlines_c.h"

// How many of the most recent frees in the tcache bin a free is checked
// against.
#define kDoubleFreeScan 8

static inline size_t Lookup(const void* aPtr, unsigned* aArena, bool aFreeing) {
  if (!malloc_initialized()) {
    return 0;
  }
  tsdn_t* tsdn = tsdn_fetch();
  emap_full_alloc_ctx_t ctx;
  if (emap_full_alloc_ctx_try_lookup(tsdn, &arena_emap_global, aPtr, &ctx) ||
      !ctx.edata || edata_state_get(ctx.edata) != extent_state_active) {
    return 0;
  }
  uintptr_t offset = (uintptr_t)aPtr - (uintptr_t)edata_addr_get(ctx.edata);
  if (ctx.slab) {
    size_t regind = offset / bin_infos[ctx.szind].reg_size;
    if (regind * bin_infos[ctx.szind].reg_size != offset) {
      return 0;
    }
    if (aFreeing) {
      // A clear bit is a free region: freed and flushed from the tcaches.
      // Other threads may update the word, but not this region's bit.
      const bitmap_t* bitmap = edata_slab_data_get_const(ctx.edata)->bitmap;
      bitmap_t group = __atomic_load_n(&bitmap[regind >> LG_BITMAP_GROUP_NBITS],
                                       __ATOMIC_RELAXED);
      if (group & (ZU(1) << (regind & BITMAP_GROUP_NBITS_MASK))) {
        return 0;
      }
      tcache_t* tcache = tsdn_null(tsdn) ? NULL : tcache_get(tsdn_tsd(tsdn));
      if (tcache) {
        cache_bin_t* bin = &tcache->bins[ctx.szind];
        cache_bin_sz_t n = cache_bin_ncached_get_internal(bin);
        void** cached = bin->stack_head;
        for (cache_bin_sz_t i = 0; i < n && i < kDoubleFreeScan; i++) {
          if (cached[i] == aPtr) {
            return 0;
          }
        }
      }
    }
  } else if (offset) {
    return 0;
  }
  *aArena = edata_arena_ind_get(ctx.edata);
  return edata_usize_get(ctx.edata);
}

// Usable size of aPtr if it starts a region of a live jemalloc extent, 0
// otherwise (interior pointers, freed extents). Sets *aArena to the owning
// arena's index.
size_t moz_je5_lookup(const void* aPtr, unsigned* aArena) {
  return Lookup(aPtr, aArena, false);
}

// As moz_je5_lookup, but also 0 for a small region that is already free in
// its slab, or among the most recent frees in this thread's tcache.
size_t moz_je5_lookup_for_free(const void* aPtr, unsigned* aArena) {
  return Lookup(aPtr, aArena, true);
}

// jemalloc_ptr_info must handle pointers into the middle of a block: that is
// how MallocEnclosingSizeOf measures e.g. Rust's hashbrown tables, whose
// pointer is to the control bytes past the buckets. Looking the pointer up as
// is only works for slabs, whose every page is in jemalloc's emap; large
// extents only register their first and last pages, so the content
// classifier's domain-hash table (a large extent) was reported as 0 bytes.
// So walk back page by page to the extent's first page, this far at most.
#define kMaxEnclosingScan (32 << 20)

// Start and usable size of the live region holding aPtr, which may point
// inside it. Returns 0 if there is none.
size_t moz_je5_enclosing(const void* aPtr, void** aStart) {
  if (!malloc_initialized()) {
    return 0;
  }
  tsdn_t* tsdn = tsdn_fetch();
  uintptr_t ptr = (uintptr_t)aPtr;
  uintptr_t page = ptr & ~PAGE_MASK;
  for (size_t scanned = 0; page && scanned < kMaxEnclosingScan;
       page -= PAGE, scanned += PAGE) {
    emap_full_alloc_ctx_t ctx;
    if (emap_full_alloc_ctx_try_lookup(tsdn, &arena_emap_global, (void*)page,
                                       &ctx) ||
        !ctx.edata) {
      continue;
    }
    uintptr_t base = (uintptr_t)edata_addr_get(ctx.edata);
    if (edata_state_get(ctx.edata) != extent_state_active || ptr < base ||
        ptr - base >= edata_size_get(ctx.edata)) {
      return 0;
    }
    if (!ctx.slab) {
      *aStart = (void*)base;
      return edata_usize_get(ctx.edata);
    }
    size_t regSize = bin_infos[ctx.szind].reg_size;
    size_t regind = (ptr - base) / regSize;
    if (regind >= bin_infos[ctx.szind].nregs) {
      return 0;
    }
    const bitmap_t* bitmap = edata_slab_data_get_const(ctx.edata)->bitmap;
    bitmap_t group = __atomic_load_n(&bitmap[regind >> LG_BITMAP_GROUP_NBITS],
                                     __ATOMIC_RELAXED);
    if (group & (ZU(1) << (regind & BITMAP_GROUP_NBITS_MASK))) {
      return 0;
    }
    *aStart = (void*)(base + regind * regSize);
    return regSize;
  }
  return 0;
}

unsigned moz_je5_narenas(void) { return narenas_total_get(); }

// Dirty and muzzy pages of arena aInd, 0 if it is not initialized.
size_t moz_je5_unpurged_pages(unsigned aInd) {
  arena_t* arena = arena_get(TSDN_NULL, aInd, false);
  if (!arena) {
    return 0;
  }
  return ecache_npages_get(&arena->pa_shard.pac.ecache_dirty) +
         ecache_npages_get(&arena->pa_shard.pac.ecache_muzzy);
}

#ifdef __APPLE__
#  include "jemalloc/internal/jemalloc_fork.h"

bool moz_je5_prefork(void) {
  if (!malloc_initialized()) {
    return false;
  }
  jemalloc_prefork();
  return true;
}

void moz_je5_postfork_parent(void) { jemalloc_postfork_parent(); }

void moz_je5_postfork_child(void) { jemalloc_postfork_child(); }
#endif

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// mozmemory API (malloc_decls.h) implemented on top of upstream jemalloc 5,
// built with the je_ prefix and without its own macOS zone.
//
// SpiderMonkey's "JS malloc" arenas map onto the automatic arenas and thread
// caches, like plain malloc. Every other moz arena is a jemalloc arena
// (arenas.create) used without a thread cache, so its regions are never handed
// out by, or returned to, a cache shared with other arenas; frees and reallocs
// look up the owning arena to keep it that way. Main-thread-only arenas (the
// DOM arenas) each get an explicit tcache of their own instead, used only on
// the main thread and flushed by the deferred purge. Disposed arenas are purged
// and their index reused.
//
// jemalloc's default of four arenas per CPU gives nearly every Firefox thread
// an arena of its own, each with its own partly used slabs and dirty pages.
// The thread caches already absorb most contention, so the automatic arenas
// are capped instead, and the threads Gecko gives a thread-local arena (the
// main thread, WebRender's) get a dedicated one as with mozjemalloc.
//
// jemalloc's background thread is off by default (and unavailable on macOS), so
// its dirty page decay only advances when an arena allocates. Firefox's
// deferred purge (moz_may_purge_now, run by TaskController when the main thread
// is idle) advances it instead, so an idle process still returns its dirty
// pages.

#include <atomic>
#include <chrono>
#include <stdarg.h>
#include <stdio.h>
#ifdef XP_DARWIN
#  include <unistd.h>
#endif

#include "AltCommon.h"
#include "mozilla/Sprintf.h"

// On Windows mozmemory_wrap.h names the malloc_impl family je_*, so jemalloc
// is built with the je5_ prefix there: keep its je_* -> je5_* macros except
// for those names, and spell its standard entry points explicitly.
#ifdef XP_WIN
#  define JEMALLOC_NO_DEMANGLE
#endif
#include "jemalloc/jemalloc.h"

#ifdef XP_WIN
#  undef je_malloc
#  undef je_calloc
#  undef je_realloc
#  undef je_free
#  undef je_posix_memalign
#  undef je_aligned_alloc
#  undef je_malloc_usable_size
#  define JE_STD(name) je5_##name
#else
#  define JE_STD(name) je_##name
#endif

extern "C" {
size_t moz_je5_lookup(const void* aPtr, unsigned* aArena);
size_t moz_je5_lookup_for_free(const void* aPtr, unsigned* aArena);
size_t moz_je5_enclosing(const void* aPtr, void** aStart);
#ifdef XP_DARWIN
bool moz_je5_prefork(void);
void moz_je5_postfork_parent(void);
void moz_je5_postfork_child(void);
#endif
unsigned moz_je5_narenas(void);
size_t moz_je5_unpurged_pages(unsigned aInd);
}

using namespace mozilla::alt;

// Windows has no weak symbols, so it gets this from --with-malloc-conf.
#ifndef XP_WIN
const char* je_malloc_conf = "narenas:4,tcache:false,dirty_decay_ms:-1,muzzy_decay_ms:-1";
#endif

namespace {

constexpr arena_id_t kAutoArena = 0;
constexpr size_t kArenaLimit = MALLCTL_ARENAS_ALL;

// mallocx flags for each jemalloc arena index; 0 for arenas that use the
// thread cache.
int gArenaFlags[kArenaLimit];

// Explicit tcache index + 1 for each main-thread-only arena.
unsigned gMainThreadTcache[kArenaLimit];

ThreadId gMainThread;
std::atomic<bool> gHasMainThread{false};

inline bool OnMainThread() {
  return gHasMainThread.load(std::memory_order_relaxed) &&
         ThreadIdEqual(GetThreadId(), gMainThread);
}

inline unsigned MainThreadTcache(size_t aArena) {
  return __atomic_load_n(&gMainThreadTcache[aArena], __ATOMIC_RELAXED);
}

inline int ArenaFlags(size_t aArena) {
  if (aArena >= kArenaLimit) {
    return 0;
  }
  int flags = __atomic_load_n(&gArenaFlags[aArena], __ATOMIC_RELAXED);
  if (flags && OnMainThread()) {
    if (unsigned tcache = MainThreadTcache(aArena)) {
      return MALLOCX_ARENA(aArena) | MALLOCX_TCACHE(tcache - 1);
    }
  }
  return flags;
}

// Usable size of aPtr, 0 if it does not start a jemalloc allocation, or, with
// aFreeing, if freeing it would be a detectable double free.
inline size_t Lookup(const void* aPtr, int* aFlags, bool aFreeing = false) {
  unsigned arena;
  size_t size = !aPtr      ? 0
                : aFreeing ? moz_je5_lookup_for_free(aPtr, &arena)
                           : moz_je5_lookup(aPtr, &arena);
  if (size) {
    *aFlags = ArenaFlags(arena);
  }
  return size;
}

inline size_t NonZero(size_t aSize) { return aSize ? aSize : 1; }

template <typename T>
T CtlRead(const char* aName, T aDefault = T()) {
  T value = aDefault;
  size_t len = sizeof(value);
  if (je_mallctl(aName, &value, &len, nullptr, 0) != 0) {
    return aDefault;
  }
  return value;
}

template <typename T>
T CtlReadf(T aDefault, const char* aFormat, ...) {
  char name[128];
  va_list args;
  va_start(args, aFormat);
  VsprintfLiteral(name, aFormat, args);
  va_end(args);
  return CtlRead<T>(name, aDefault);
}

void CtlCallf(const char* aFormat, unsigned aArena) {
  char name[64];
  SprintfLiteral(name, aFormat, aArena);
  je_mallctl(name, nullptr, nullptr, nullptr, 0);
}

void RefreshStats() {
  uint64_t epoch = 1;
  size_t len = sizeof(epoch);
  je_mallctl("epoch", &epoch, &len, &epoch, len);
}

size_t TcacheExcluded(size_t aAllocated) {
  size_t cached = 0;
  for (const char* stat : {"tcache_bytes", "tcache_stashed_bytes"}) {
    cached +=
        CtlReadf<size_t>(0, "stats.arenas.%u.%s", MALLCTL_ARENAS_ALL, stat);
  }
  return aAllocated > cached ? aAllocated - cached : 0;
}

StaticMutex gArenaLock;
constexpr size_t kMaxFreeArenas = 4096;
unsigned gFreeArenas[kMaxFreeArenas];
size_t gFreeArenaCount = 0;

std::atomic<bool> gDeferredPurge{false};

// Deferred purge state, main thread only.
uint64_t gLastDecayPassMs = 0;
unsigned gNextDecayArena = 0;

void FlushMainThreadTcaches() {
  unsigned narenas = moz_je5_narenas();
  for (unsigned i = 0; i < narenas && i < kArenaLimit; i++) {
    if (unsigned tcache = MainThreadTcache(i)) {
      tcache--;
      je_mallctl("tcache.flush", nullptr, nullptr, &tcache, sizeof(tcache));
    }
  }
}

uint64_t NowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

bool AnyUnpurgedPages() {
  unsigned narenas = moz_je5_narenas();
  for (unsigned i = 0; i < narenas; i++) {
    if (moz_je5_unpurged_pages(i)) {
      return true;
    }
  }
  return false;
}

void DecayArena(unsigned aArena) {
  static size_t sMib[3];
  static size_t sMibLen = 0;
  if (!sMibLen) {
    size_t len = 3;
    if (je_mallctlnametomib("arena.0.decay", sMib, &len) != 0) {
      return;
    }
    sMibLen = len;
  }
  size_t mib[3] = {sMib[0], aArena, sMib[2]};
  je_mallctlbymib(mib, sMibLen, nullptr, nullptr, nullptr, 0);
}

}  // namespace

MOZ_MEMORY_API void* malloc_impl(size_t aSize) { return JE_STD(malloc)(aSize); }

MOZ_MEMORY_API void* calloc_impl(size_t aNum, size_t aSize) {
  return JE_STD(calloc)(aNum, aSize);
}

MOZ_MEMORY_API void free_impl(void* aPtr) {
  int flags;
  if (size_t size = Lookup(aPtr, &flags, true)) {
    je_sdallocx(aPtr, size, flags);
  } else if (aPtr) {
    ForeignFree(aPtr);
  }
}

MOZ_MEMORY_API void* realloc_impl(void* aPtr, size_t aSize) {
  if (!aPtr) {
    return JE_STD(malloc)(aSize);
  }
  int flags;
  if (Lookup(aPtr, &flags, true)) {
    return flags ? je_rallocx(aPtr, NonZero(aSize), flags)
                 : JE_STD(realloc)(aPtr, aSize);
  }
  return ForeignRealloc(aPtr, aSize, JE_STD(malloc));
}

MOZ_MEMORY_API void* memalign_impl(size_t aAlignment, size_t aSize) {
  if (aAlignment < sizeof(void*)) {
    aAlignment = sizeof(void*);
  }
  return je_mallocx(NonZero(aSize), MALLOCX_ALIGN(aAlignment));
}

ALT_DEFINE_MEMALIGN_VARIANTS()

MOZ_MEMORY_API size_t malloc_usable_size_impl(usable_ptr_t aPtr) {
  int flags;
  return Lookup(aPtr, &flags);
}

MOZ_MEMORY_API size_t malloc_good_size_impl(size_t aSize) {
  return je_nallocx(NonZero(aSize), 0);
}

MOZ_JEMALLOC_API arena_id_t
moz_create_arena_with_params(arena_params_t* aParams) {
  if (aParams && aParams->mLabel && !strcmp(aParams->mLabel, "JS malloc")) {
    return kAutoArena;
  }
  unsigned index = 0;
  gArenaLock.Lock();
  if (gFreeArenaCount) {
    index = gFreeArenas[--gFreeArenaCount];
  }
  gArenaLock.Unlock();
  if (!index) {
    size_t len = sizeof(index);
    MOZ_RELEASE_ASSERT(je_mallctl("arenas.create", &index, &len, nullptr, 0) ==
                       0);
    MOZ_RELEASE_ASSERT(index != kAutoArena && index < kArenaLimit);
    __atomic_store_n(&gArenaFlags[index],
                     MALLOCX_ARENA(index) | MALLOCX_TCACHE_NONE,
                     __ATOMIC_RELAXED);
  }
  if (aParams &&
      (aParams->mFlags & ARENA_FLAG_THREAD_MASK) ==
          ARENA_FLAG_THREAD_MAIN_THREAD_ONLY &&
      OnMainThread()) {
    unsigned tcache;
    size_t len = sizeof(tcache);
    if (je_mallctl("tcache.create", &tcache, &len, nullptr, 0) == 0) {
      __atomic_store_n(&gMainThreadTcache[index], tcache + 1, __ATOMIC_RELAXED);
    }
  }
  return index;
}

MOZ_JEMALLOC_API void moz_dispose_arena(arena_id_t aId) {
  if (aId == kAutoArena) {
    return;
  }
  if (aId < kArenaLimit) {
    if (unsigned tcache = MainThreadTcache(aId)) {
      if (!OnMainThread()) {
        return;
      }
      __atomic_store_n(&gMainThreadTcache[aId], 0, __ATOMIC_RELAXED);
      tcache--;
      je_mallctl("tcache.destroy", nullptr, nullptr, &tcache, sizeof(tcache));
    }
  }
  CtlCallf("arena.%u.purge", unsigned(aId));
  gArenaLock.Lock();
  if (gFreeArenaCount < kMaxFreeArenas) {
    gFreeArenas[gFreeArenaCount++] = unsigned(aId);
  }
  gArenaLock.Unlock();
}

MOZ_JEMALLOC_API void* moz_arena_malloc(arena_id_t aId, size_t aSize) {
  return je_mallocx(NonZero(aSize), ArenaFlags(aId));
}

MOZ_JEMALLOC_API void* moz_arena_calloc(arena_id_t aId, size_t aNum,
                                        size_t aSize) {
  size_t total;
  if (__builtin_mul_overflow(aNum, aSize, &total)) {
    return nullptr;
  }
  return je_mallocx(NonZero(total), ArenaFlags(aId) | MALLOCX_ZERO);
}

MOZ_JEMALLOC_API void* moz_arena_realloc(arena_id_t aId, void* aPtr,
                                         size_t aSize) {
  if (!aPtr) {
    return moz_arena_malloc(aId, aSize);
  }
  int flags;
  if (size_t oldSize = Lookup(aPtr, &flags, true)) {
    int arenaFlags = ArenaFlags(aId);
    if (flags == arenaFlags) {
      return je_rallocx(aPtr, NonZero(aSize), arenaFlags);
    }
    void* p = je_mallocx(NonZero(aSize), arenaFlags);
    if (p) {
      memcpy(p, aPtr, oldSize < aSize ? oldSize : aSize);
      je_sdallocx(aPtr, oldSize, flags);
    }
    return p;
  }
  return ForeignRealloc(aPtr, aSize,
                        [aId](size_t aN) { return moz_arena_malloc(aId, aN); });
}

MOZ_JEMALLOC_API void moz_arena_free(arena_id_t, void* aPtr) {
  free_impl(aPtr);
}

MOZ_JEMALLOC_API void* moz_arena_memalign(arena_id_t aId, size_t aAlignment,
                                          size_t aSize) {
  if (aAlignment < sizeof(void*)) {
    aAlignment = sizeof(void*);
  }
  return je_mallocx(NonZero(aSize),
                    ArenaFlags(aId) | MALLOCX_ALIGN(aAlignment));
}

MOZ_JEMALLOC_API void jemalloc_stats_internal(jemalloc_stats_t* aStats,
                                              jemalloc_bin_stats_t* aBins) {
  if (!aStats) {
    return;
  }
  RefreshStats();
  memset(aStats, 0, sizeof(*aStats));
  size_t page = CtlRead<size_t>("arenas.page", PageSize());
  // jemalloc counts objects sitting freed in thread caches as allocated. They
  // are free as far as Firefox is concerned: left in "allocated", about:memory
  // shows them as heap-unclassified (+15MB in xpcshell, +190% in AWSY content
  // processes), so count them as bin-unused like mozjemalloc's free regions.
  size_t allocated = TcacheExcluded(CtlRead<size_t>("stats.allocated"));
  size_t active = CtlRead<size_t>("stats.active");
  aStats->narenas = CtlRead<unsigned>("arenas.narenas");
  aStats->quantum = CtlRead<size_t>("arenas.quantum");
  aStats->page_size = page;
  aStats->real_page_size = PageSize();
  aStats->chunksize = page;
  aStats->mapped = CtlRead<size_t>("stats.mapped");
  aStats->allocated = allocated;
  aStats->bin_unused = active > allocated ? active - allocated : 0;
  aStats->bookkeeping = CtlRead<size_t>("stats.metadata");
  aStats->pages_dirty =
      CtlReadf<size_t>(0, "stats.arenas.%u.pdirty", MALLCTL_ARENAS_ALL) * page;
  aStats->pages_madvised =
      CtlReadf<size_t>(0, "stats.arenas.%u.pmuzzy", MALLCTL_ARENAS_ALL) * page;
  aStats->num_operations = 0;
  for (const char* kind : {"small", "large"}) {
    for (const char* op : {"nmalloc", "ndalloc"}) {
      aStats->num_operations += CtlReadf<uint64_t>(
          0, "stats.arenas.%u.%s.%s", MALLCTL_ARENAS_ALL, kind, op);
    }
  }

  if (!aBins) {
    return;
  }
  unsigned nbins = CtlRead<unsigned>("arenas.nbins");
  for (unsigned i = 0; i < nbins; i++) {
    jemalloc_bin_stats_t& bin = aBins[i];
    memset(&bin, 0, sizeof(bin));
    bin.size = CtlReadf<size_t>(0, "arenas.bin.%u.size", i);
    bin.regions_per_run = CtlReadf<uint32_t>(0, "arenas.bin.%u.nregs", i);
    bin.bytes_per_run = CtlReadf<size_t>(0, "arenas.bin.%u.slab_size", i);
    size_t curregs = CtlReadf<size_t>(0, "stats.arenas.%u.bins.%u.curregs",
                                      MALLCTL_ARENAS_ALL, i);
    bin.num_runs = CtlReadf<size_t>(0, "stats.arenas.%u.bins.%u.curslabs",
                                    MALLCTL_ARENAS_ALL, i);
    bin.num_non_full_runs = CtlReadf<size_t>(
        0, "stats.arenas.%u.bins.%u.nonfull_slabs", MALLCTL_ARENAS_ALL, i);
    bin.bytes_total = bin.num_runs * bin.bytes_per_run;
    size_t used = curregs * bin.size;
    bin.bytes_unused = bin.bytes_total > used ? bin.bytes_total - used : 0;
  }
}

MOZ_JEMALLOC_API size_t jemalloc_stats_num_bins() {
  return CtlRead<unsigned>("arenas.nbins");
}

MOZ_JEMALLOC_API void jemalloc_stats_lite(jemalloc_stats_lite_t* aStats) {
  if (!aStats) {
    return;
  }
  // The profiler's memory counter calls this on every sample, about once per
  // millisecond in every process. Refreshing jemalloc's stats epoch merges the
  // stats of every arena and size class, and doing that on every sample cost
  // each process ~2% of a core: with 256 content processes,
  // browser_very_fission.js pinned all CPUs and timed out on Linux CI. Refresh
  // at most every 100ms; the counter's graph doesn't need more.
  static std::atomic<uint64_t> sLastRefreshMs{0};
  static std::atomic<size_t> sAllocated{0};
  uint64_t now = NowMs();
  uint64_t last = sLastRefreshMs.load(std::memory_order_relaxed);
  if (now - last >= 100 && sLastRefreshMs.compare_exchange_strong(
                               last, now, std::memory_order_relaxed)) {
    RefreshStats();
    sAllocated.store(TcacheExcluded(CtlRead<size_t>("stats.allocated")),
                     std::memory_order_relaxed);
  }
  aStats->allocated_bytes = sAllocated.load(std::memory_order_relaxed);
  aStats->num_operations = 0;
}

MOZ_JEMALLOC_API void jemalloc_set_main_thread() {
  gMainThread = GetThreadId();
  gHasMainThread.store(true, std::memory_order_relaxed);
}

MOZ_JEMALLOC_API void jemalloc_purge_freed_pages() {
  je_mallctl("thread.tcache.flush", nullptr, nullptr, nullptr, 0);
  if (OnMainThread()) {
    FlushMainThreadTcaches();
  }
  CtlCallf("arena.%u.purge", MALLCTL_ARENAS_ALL);
}

MOZ_JEMALLOC_API void jemalloc_free_dirty_pages() {
  jemalloc_purge_freed_pages();
}

// Purges only what the decay settings say is overdue.
MOZ_JEMALLOC_API void jemalloc_free_excess_dirty_pages() {
  CtlCallf("arena.%u.decay", MALLCTL_ARENAS_ALL);
}

MOZ_JEMALLOC_API void moz_set_max_dirty_page_modifier(int32_t) {}

MOZ_JEMALLOC_API bool moz_enable_deferred_purge(bool aEnable) {
  return gDeferredPurge.exchange(aEnable);
}

// One pass flushes the main-thread tcaches, then runs arena.<i>.decay on every
// arena, which purges what the decay curve says is due. Passes run at most once
// per aMinPurgeDelayMS; the caller re-checks while dirty pages remain.
// aKeepGoing may split a pass between arenas.
MOZ_JEMALLOC_API may_purge_now_result_t
moz_may_purge_now(bool aPeekOnly, uint32_t aMinPurgeDelayMS, uint32_t,
                  purge_keep_going_t aKeepGoing, void* aClosure) {
  static volatile bool sOff = true;
  if (sOff) return Done;
  if (!gNextDecayArena) {
    if (!AnyUnpurgedPages()) {
      return Done;
    }
    if (NowMs() - gLastDecayPassMs < aMinPurgeDelayMS) {
      return WantsLater;
    }
  }
  if (aPeekOnly) {
    return NeedsMore;
  }
  if (!gNextDecayArena) {
    FlushMainThreadTcaches();
  }
  unsigned narenas = moz_je5_narenas();
  while (gNextDecayArena < narenas) {
    DecayArena(gNextDecayArena++);
    if (gNextDecayArena < narenas && aKeepGoing && !aKeepGoing(aClosure)) {
      return NeedsMore;
    }
  }
  gNextDecayArena = 0;
  gLastDecayPassMs = NowMs();
  return AnyUnpurgedPages() ? WantsLater : Done;
}

MOZ_JEMALLOC_API void jemalloc_reset_small_alloc_randomization(bool) {}

// mozjemalloc has no thread caches; Firefox gives its busiest threads (main,
// Stylo, WebRender) their own arenas so they don't contend on arena locks.
// jemalloc's tcaches already avoid that contention, but every thread that ever
// allocated kept one: a content process has ~30 threads, most of which
// allocate rarely and then sit idle on a full cache, since tcache GC only runs
// when the owning thread allocates. Content processes used ~5MB (+28%) more
// resident memory than with mozjemalloc, ~3.5MB of it in tcaches and their
// bookkeeping, and private arenas added ~1MB more. So the tcache is off by
// default (see je_malloc_conf) and the threads that ask for an arena get a
// tcache instead: about:blank content processes went from 25.0MB to 21.1MB
// resident-unique, vs 19.6MB with mozjemalloc.
MOZ_JEMALLOC_API void jemalloc_thread_local_arena(bool aEnabled) {
  je_mallctl("thread.tcache.enabled", nullptr, nullptr, &aEnabled,
             sizeof(aEnabled));
}

MOZ_JEMALLOC_API void jemalloc_ptr_info(const void* aPtr,
                                        jemalloc_ptr_info_t* aInfo) {
  void* start;
  if (size_t size = aPtr ? moz_je5_enclosing(aPtr, &start) : 0) {
    SetPtrInfo(aInfo, TagLiveAlloc, start, size);
  } else {
    SetPtrInfo(aInfo, TagUnknown, nullptr, 0);
  }
}

ALT_DEFINE_PROFILER_CALLBACKS_STUB()

#ifdef XP_DARWIN
// Upstream jemalloc registers pthread_atfork handlers, except when it installs
// its own malloc zone. We build it without (ac_cv_func_pthread_atfork=no, see
// memory/jemalloc5/README-vendoring.md) and drive the fork handlers from
// Zone.c's force_lock and force_unlock, as mozjemalloc does.
//
// With pthread_atfork, the child handler runs last: libSystem first runs its
// own child handlers (libmalloc, libdispatch, ...), which can allocate. Until
// jemalloc's handler reinitializes them, its mutexes are os_unfair_locks owned
// by the parent's thread, whose port name doesn't exist in the child, and
// taking one traps. An allocation that only hits the thread cache takes no
// lock, so only some forks crashed: on macOS CI, the
// ShutdownBlockingTicketDeathTest children that ran after earlier death tests
// died with SIGTRAP. libmalloc calls the zone's handlers in the right place
// in both parent and child. Zone.c calls _malloc_postfork in both.
namespace {
pid_t gForkPid = -1;
}

extern "C" void _malloc_prefork(void) {
  if (moz_je5_prefork()) {
    gForkPid = getpid();
  }
}

extern "C" void _malloc_postfork(void) {
  if (gForkPid == -1) {
    return;
  }
  if (getpid() == gForkPid) {
    moz_je5_postfork_parent();
  } else {
    moz_je5_postfork_child();
  }
  gForkPid = -1;
}
#endif

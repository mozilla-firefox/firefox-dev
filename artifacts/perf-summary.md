# Alt-allocator performance vs release-like mozjemalloc (2026-12-22)

Stack based on origin/main `a05ab036b550`, with jemalloc ce1d5ef708a4, libpas 3658e50f1c3e and PartitionAlloc 804eadebdc1c (see `rebase-2026-12-22.md`). Baseline: mozjemalloc built like release (no replace-malloc, PHC on, poison-on-free SOME).

| Build | Perf push | macOS sp3 / JetStream3 second push | Other |
|---|---|---|---|
| baseline | [`c8bd42511423`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=c8bd42511423) | [`04eb0f31fe45`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=04eb0f31fe45) | |
| PartitionAlloc | [`d7f29b7ebe62`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=d7f29b7ebe62) | [`5eb1c565c9cb`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=5eb1c565c9cb) | |
| jemalloc5 | [`58709cf18d70`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=58709cf18d70) | [`7fb076d517fe`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=7fb076d517fe) | Android from [`28057d94caf6`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=28057d94caf6) (first push's PGO profile step hung) |
| libpas | [`a423989904fa`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=a423989904fa) | [`2bb217f3ae21`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=2bb217f3ae21) | Windows from [`46bc2f29dfc2`](https://treeherder.mozilla.org/jobs?repo=firefox-dev&group_state=expanded&revision=46bc2f29dfc2) (scavenger fix for the `LdrLoadDll` crash) |

Each job ran 6 times per side (`--rebuild 3` plus 3 retriggers). macOS Speedometer 3 and JetStream3 couldn't be retriggered (toolchain expiry), so they're 3 runs from each of two pushes, pooled: the delta is the median of per-job means, significance is Mann-Whitney U (p<0.05) with |Cliff's delta| ≥ 0.15. Everything else is perfcompare-cli. ✅ / ❌ mean a significant improvement / regression. A negative delta is better for memory and time, worse for speedometer3 and jetstream3. The number in parentheses is the job count on the smaller side. With 6 jobs, small but consistent differences reach significance, so many ±1-4% marks below are real but small; the footnotes cover the larger ones.

| Suite | Platform | PartitionAlloc | jemalloc5 | libpas |
|---|---|---:|---:|---:|
| Base Content Explicit (awsy) | linux2404-64 | -18.4% ✅ (6) [^explicit] | -17.0% ✅ (6) [^explicit] | -16.0% ✅ (6) [^explicit] |
| Base Content Explicit (awsy) | macosx1500-aarch64 | -12.0% ✅ (6) [^explicit] | -7.7% ✅ (6) [^explicit] | -10.5% ✅ (6) [^explicit] |
| Base Content Explicit (awsy) | windows11-64 | -18.2% ✅ (6) [^explicit] | -17.1% ✅ (6) [^explicit] | -16.0% ✅ (6) [^explicit] |
| Base Content Heap Unclassified (awsy) | linux2404-64 | +0.2% ❌ (6) | +0.4% ❌ (6) | +4.0% ❌ (6) [^heapunc] |
| Base Content Heap Unclassified (awsy) | macosx1500-aarch64 | -8.1% ✅ (6) | +2.5% ❌ (6) | -5.8% ✅ (6) |
| Base Content Heap Unclassified (awsy) | windows11-64 | +1.0% ❌ (6) | +4.0% ❌ (6) [^heapunc] | +4.9% ❌ (6) [^heapunc] |
| Base Content JS (awsy) | linux2404-64 | -1.2% ✅ (6) | -0.5% ✅ (6) | +1.3% ❌ (6) |
| Base Content JS (awsy) | macosx1500-aarch64 | -3.3% ✅ (6) | -3.2% ✅ (6) | -2.4% ✅ (6) |
| Base Content JS (awsy) | windows11-64 | -1.2% ✅ (6) | -0.5% ✅ (6) | +1.3% ❌ (6) |
| Base Content Resident Unique Memory (awsy) | linux2404-64 | -4.9% ✅ (6) [^pa-rss] | +13.2% ❌ (6) [^je5-rss] | +19.2% ❌ (6) [^libpas-rss] |
| Base Content Resident Unique Memory (awsy) | macosx1500-aarch64 | -6.1% ✅ (6) [^pa-rss] | +8.8% ❌ (6) [^je5-rss] | +8.4% ❌ (6) [^libpas-rss] |
| Base Content Resident Unique Memory (awsy) | windows11-64 | -12.9% ✅ (6) [^pa-rss] | -1.3% (6) | +1.2% ❌ (6) |
| Explicit Memory tp6 (awsy) | linux2404-64 | -4.0% ✅ (6) | -2.4% ✅ (6) | -1.3% (6) |
| Explicit Memory tp6 (awsy) | macosx1500-aarch64 | -4.2% ✅ (5) | -2.6% ✅ (6) | -1.9% (6) |
| Explicit Memory tp6 (awsy) | windows11-64 | -6.1% ✅ (6) | -2.9% ✅ (6) | -2.7% (6) |
| Heap Unclassified tp6 (awsy) | linux2404-64 | -1.0% (6) | -0.0% (6) | +2.4% (6) |
| Heap Unclassified tp6 (awsy) | macosx1500-aarch64 | -5.3% ✅ (5) | -2.6% ✅ (6) | -2.2% (6) |
| Heap Unclassified tp6 (awsy) | windows11-64 | -0.6% (6) | +0.4% (6) | +7.0% ❌ (6) [^libpas-win-mem] |
| Images tp6 (awsy) | linux2404-64 | -2.8% ✅ (6) | -1.2% ✅ (6) | +1.2% ❌ (6) |
| Images tp6 (awsy) | macosx1500-aarch64 | -2.6% (5) | -1.3% (6) | +0.7% ❌ (6) |
| Images tp6 (awsy) | windows11-64 | -3.2% ✅ (6) | -1.6% ✅ (6) | +1.8% ❌ (6) |
| JS tp6 (awsy) | linux2404-64 | -0.3% (6) | -0.4% (6) | +1.9% ❌ (6) |
| JS tp6 (awsy) | macosx1500-aarch64 | -1.9% ✅ (5) | -1.2% (6) | +0.8% (6) |
| JS tp6 (awsy) | windows11-64 | -0.8% (6) | +5.0% (6) | +1.2% ❌ (6) |
| Resident Memory tp6 (awsy) | linux2404-64 | -6.7% ✅ (6) | +2.2% ❌ (6) | +3.1% ❌ (6) |
| Resident Memory tp6 (awsy) | macosx1500-aarch64 | +5.7% ❌ (5) [^mac-tp6-rss] | -5.0% ✅ (6) [^mac-tp6-rss] | +14.3% ❌ (6) [^mac-tp6-rss] |
| Resident Memory tp6 (awsy) | windows11-64 | -2.3% ✅ (6) | +2.6% ❌ (6) | +6.4% ❌ (6) [^libpas-win-mem] |
| jetstream3 (browsertime) | android-hw-a55-14-0-aarch64 | -0.9% (6) | +1.2% (6) | +0.4% (6) |
| jetstream3 (browsertime) | linux2404-64 | +0.5% (6) | +1.7% (6) | -0.1% (6) |
| jetstream3 (browsertime) | macosx1500-aarch64 | -0.6% (6) | +0.8% (6) | -0.2% (6) |
| jetstream3 (browsertime) | windows11-64 | -1.1% (6) | +0.9% (6) | -0.2% (6) |
| speedometer3 (browsertime) | android-hw-a55-14-0-aarch64 | -7.6% ❌ (6) [^pa-sp3] | -2.5% ❌ (6) [^je5-android] | -2.7% ❌ (6) [^libpas-sp3] |
| speedometer3 (browsertime) | linux2404-64 | -5.3% ❌ (6) [^pa-sp3] | -0.1% (6) | -1.1% ❌ (6) [^libpas-sp3] |
| speedometer3 (browsertime) | macosx1500-aarch64 | -3.3% ❌ (6) [^pa-sp3] | +0.7% ✅ (6) | +0.2% (6) |
| speedometer3 (browsertime) | windows11-64 | -7.8% ❌ (6) [^pa-sp3] | -2.7% ❌ (6) [^je5-win] | -2.5% ❌ (6) [^libpas-sp3] |
| damp (devtools) | linux2404-64 | +0.0% (18) | +0.0% (18) | +0.0% (18) |
| damp (devtools) | macosx1500-aarch64 | +0.0% (17) | +0.0% (17) | +0.0% (17) |
| damp (devtools) | windows11-64 | +0.0% (18) | +0.0% (18) | +0.0% (18) |
| a11yr (talos) | linux2404-64 | +9.9% ❌ (6) [^a11yr] | -10.3% ✅ (6) [^a11yr] | -6.4% ✅ (6) [^a11yr] |
| a11yr (talos) | macosx1500-aarch64 | +0.5% (6) | -3.5% ✅ (6) | -5.1% ✅ (6) |
| a11yr (talos) | windows11-64 | +13.9% ❌ (6) [^a11yr] | -5.1% ✅ (6) [^a11yr] | -5.4% ✅ (6) [^a11yr] |
| about_preferences_basic (talos) | linux2404-64 | +2.0% (6) | -0.1% (6) | +3.7% (6) |
| about_preferences_basic (talos) | macosx1500-aarch64 | -1.2% (6) | -0.7% (6) | -26.0% ✅ (6) [^noisy] |
| about_preferences_basic (talos) | windows11-64 | +1.3% (6) | -0.3% (6) | +0.3% (6) |
| cpstartup (talos) | linux2404-64 | +4.7% ❌ (6) [^pa-startup] | -1.9% ✅ (6) | +3.8% ❌ (6) [^cpstartup-quant] |
| cpstartup (talos) | macosx1500-aarch64 | +1.4% (6) | +0.0% ❌ (6) | +0.0% ✅ (6) |
| cpstartup (talos) | windows11-64 | +1.0% ❌ (6) [^pa-startup] | +1.0% (6) | +1.0% (6) |
| cross_origin_pageload (talos) | linux2404-64 | +1.9% ❌ (6) | -2.4% ✅ (6) | +0.6% (6) |
| cross_origin_pageload (talos) | macosx1500-aarch64 | -0.5% (6) | -2.1% ✅ (6) | -1.7% (6) |
| cross_origin_pageload (talos) | windows11-64 | +1.9% (6) | -1.4% (6) | -2.7% (6) |
| dromaeo_css (talos) | linux2404-64 | -1.1% (6) | -0.7% (6) | -3.7% ❌ (6) |
| dromaeo_css (talos) | macosx1500-aarch64 | +2.3% ✅ (6) | +2.6% ✅ (6) | -2.0% ❌ (6) |
| dromaeo_css (talos) | windows11-64 | +0.9% (6) | +1.0% (6) | +0.2% (6) |
| kraken (talos) | linux2404-64 | -1.0% (6) | -1.0% (6) | +0.3% (6) |
| kraken (talos) | macosx1500-aarch64 | -0.5% (6) | -0.1% (6) | -0.4% (6) |
| kraken (talos) | windows11-64 | +0.4% (6) | -0.4% (6) | -0.4% (6) |
| perf_reftest_singletons (talos) | linux2404-64 | +1.4% ❌ (6) | -5.4% ✅ (6) | -2.9% ✅ (6) |
| perf_reftest_singletons (talos) | macosx1500-aarch64 | +1.8% ❌ (6) | -1.1% ✅ (6) | -1.1% ✅ (6) |
| perf_reftest_singletons (talos) | windows11-64 | +4.3% ❌ (6) | -2.9% ✅ (6) | -1.2% ✅ (6) |
| sessionrestore (talos) | linux2404-64 | +3.7% ❌ (6) | -3.5% ✅ (6) | -2.5% ✅ (6) |
| sessionrestore (talos) | macosx1500-aarch64 | -0.1% (6) | -0.8% (6) | +1.9% ❌ (6) |
| sessionrestore (talos) | windows11-64 | +1.4% ❌ (6) | -0.9% (6) | +0.0% (6) |
| sessionrestore_many_windows (talos) | linux2404-64 | +3.1% ❌ (6) | -3.4% ✅ (6) | -4.0% ✅ (6) |
| sessionrestore_many_windows (talos) | macosx1500-aarch64 | -0.5% ✅ (6) | +0.3% (6) | +5.1% ❌ (6) |
| sessionrestore_many_windows (talos) | windows11-64 | +2.0% ❌ (6) | -1.3% ✅ (6) | -0.6% (6) |
| sessionrestore_no_auto_restore (talos) | linux2404-64 | +2.8% (2) [^few-jobs] | -3.2% (4) [^few-jobs] | -4.9% (2) [^few-jobs] |
| sessionrestore_no_auto_restore (talos) | windows11-64 | +3.4% ❌ (5) | +0.2% (5) | +1.3% (6) |
| startup_about_home_paint (talos) | linux2404-64 | +4.1% ❌ (6) | -2.9% ✅ (6) | -3.6% ✅ (6) |
| startup_about_home_paint (talos) | macosx1500-aarch64 | -2.9% ✅ (6) | +0.5% ❌ (6) | +3.8% ❌ (6) |
| startup_about_home_paint (talos) | windows11-64 | +1.7% ❌ (6) | -0.8% (6) | +0.2% ❌ (6) |
| startup_about_home_paint_cached (talos) | linux2404-64 | +3.6% ❌ (6) | -3.4% ✅ (6) | -3.8% ✅ (6) |
| startup_about_home_paint_cached (talos) | macosx1500-aarch64 | -1.0% (6) | +2.0% ❌ (6) | +5.7% ❌ (6) |
| startup_about_home_paint_cached (talos) | windows11-64 | +2.3% ❌ (6) | +0.3% (6) | +1.0% ❌ (6) |
| tabpaint (talos) | linux2404-64 | -0.3% (6) | +0.7% (6) | -1.1% (6) |
| tabpaint (talos) | macosx1500-aarch64 | +0.8% (6) | +0.8% (6) | +1.3% (6) |
| tabpaint (talos) | windows11-64 | +1.0% (6) | +2.6% (6) | +2.4% (6) |
| tart (talos) | linux2404-64 | +0.9% (6) | -1.3% (6) | -2.2% (6) |
| tart (talos) | macosx1500-aarch64 | +0.0% (6) | -1.8% ✅ (6) | -1.4% ✅ (6) |
| tart (talos) | windows11-64 | +0.0% (6) | +0.0% (6) | +0.0% (6) |
| tp5o (talos) | linux2404-64 | +3.0% ❌ (6) | -0.7% (6) | -0.4% (6) |
| tp5o (talos) | macosx1500-aarch64 | +0.9% (6) | -0.8% (6) | -0.8% (6) |
| tp5o (talos) | windows11-64 | +2.0% ❌ (6) | +0.7% (6) | +0.1% (6) |
| tp5o_webext (talos) | linux2404-64 | +1.7% (6) | -1.4% ✅ (6) | +0.2% (6) |
| tp5o_webext (talos) | macosx1500-aarch64 | +0.2% (6) | -1.2% ✅ (6) | -1.1% ✅ (6) |
| tp5o_webext (talos) | windows11-64 | +2.5% ❌ (6) | +0.7% (6) | +1.1% (6) |
| tresize (talos) | linux2404-64 | +0.9% (6) | +0.9% (6) | +3.9% ❌ (6) |
| tresize (talos) | macosx1500-aarch64 | -0.2% (6) | -1.0% ✅ (6) | -1.3% ✅ (6) |
| tresize (talos) | windows11-64 | -0.1% (6) | -0.3% (6) | -1.4% ✅ (6) |
| ts_paint (talos) | linux2404-64 | +3.0% ❌ (6) | -4.5% ✅ (6) | -4.4% ✅ (6) |
| ts_paint (talos) | macosx1500-aarch64 | +0.4% (6) | +0.4% (6) | +3.4% ❌ (6) |
| ts_paint (talos) | windows11-64 | +1.2% ❌ (6) | -1.4% (6) | -0.9% (6) |
| ts_paint_webext (talos) | linux2404-64 | +2.9% ❌ (6) | -3.7% ✅ (6) | -5.9% ✅ (6) |
| ts_paint_webext (talos) | macosx1500-aarch64 | +1.6% ❌ (6) | -0.7% ✅ (6) | +2.2% ❌ (6) |
| ts_paint_webext (talos) | windows11-64 | +3.6% ❌ (6) | +0.0% (6) | +0.7% (6) |
| tscrollx (talos) | linux2404-64 | -3.2% (6) | +0.0% (6) | -4.3% ✅ (6) |
| tscrollx (talos) | macosx1500-aarch64 | -5.9% ✅ (6) | +0.0% ✅ (6) | -5.9% ✅ (6) |
| tscrollx (talos) | windows11-64 | +2.1% (6) | +4.2% (6) | +4.2% (6) |
| tscrollx_paint_skip (talos) | linux2404-64 | +0.0% ✅ (6) | +0.0% (6) | -5.0% ✅ (6) |
| tscrollx_paint_skip (talos) | macosx1500-aarch64 | +0.0% ✅ (6) | +0.0% (6) | -33.3% ✅ (6) [^quantized] |
| tscrollx_paint_skip (talos) | windows11-64 | -4.8% (6) | +4.8% (6) | +0.0% (6) |
| tsvg_static (talos) | linux2404-64 | +7.1% (6) | +1.5% (6) | +7.7% ❌ (6) [^noisy] |
| tsvg_static (talos) | macosx1500-aarch64 | +0.3% (6) | +2.7% (6) | +4.7% (6) |
| tsvg_static (talos) | windows11-64 | -0.4% (6) | -0.2% (6) | -1.5% (6) |
| tsvgr_opacity (talos) | linux2404-64 | +15.8% ❌ (6) [^pa-tsvgr] | +0.0% (6) | +2.4% ❌ (6) |
| tsvgr_opacity (talos) | macosx1500-aarch64 | -1.4% (6) | -2.1% (6) | -1.6% (6) |
| tsvgr_opacity (talos) | windows11-64 | +0.4% (6) | +0.1% (6) | -0.6% (6) |
| tsvgx (talos) | linux2404-64 | +2.8% (6) | +1.6% (6) | +0.3% (6) |
| tsvgx (talos) | macosx1500-aarch64 | -1.0% (6) | -1.6% ✅ (6) | -2.4% ✅ (6) |
| tsvgx (talos) | windows11-64 | +2.7% (6) | +4.2% (6) | +1.4% (6) |
| twinopen (talos) | linux2404-64 | +8.7% ❌ (6) [^pa-twinopen] | -0.7% ✅ (6) | +0.3% (6) |
| twinopen (talos) | macosx1500-aarch64 | +0.9% ❌ (6) | -1.7% ✅ (6) | -1.3% ✅ (6) |
| twinopen (talos) | windows11-64 | +4.3% ❌ (6) [^pa-twinopen] | -0.5% ✅ (6) | +0.6% (6) |


## Footnotes

[^pa-sp3]: PartitionAlloc spends more of the content main thread in the allocator: 9.5-10.3% of Speedometer 3 samples on Windows and Linux vs 7.0% for mozjemalloc, and on Android 35.5 s vs 32 s of main-thread CPU for the same run. The extra cost is decoding its encoded free-list pointers (`EncodedPoolOffset`, `FreelistEntry::GetNextInternal`, ~3%, including `ThreadCache::ClearBucket` walking whole free lists), thread-cache lookups, and freeing emptied slot spans straight back to the OS (`madvise` on Linux and Android; `NtAllocateVirtualMemory`/`NtFreeVirtualMemory` on Windows). The encoding is a hardening feature, so this cost is inherent. Profiles are from an earlier build of the stack on an older Firefox base.
[^je5-win]: Committing memory. Windows doesn't overcommit, so jemalloc commits each new slab extent with its own `VirtualAlloc(MEM_COMMIT)`, and re-commits pages its decay or idle purge decommitted. (Before `retain:true`, which recovered 3.5%, every extent was also its own reservation.) The loss is in the DOM-heavy TodoMVC-jQuery, -JavaScript-ES5 and -ES6-Webpack-Complex-DOM subtests (+7 to +9% in profiles). Experiment `a3cd37214ed9` (decay and idle purge off) recovers only 0.6% here and leaves −2.1%. Its profiles (`51144024ff92`) show why: with nothing decommitted, the DOM arena's growth still goes `tcache_alloc_small_hard` → `arena_slab_alloc` → `ecache_alloc_grow` → `VirtualAlloc`, mostly from `innerHTML` parsing, at 3× the baseline's `ZwAllocateVirtualMemory` time (2.5% vs 0.9% of jQuery samples). Code writing to those pages for the first time (node constructors, `AttrArray`, `memcpy`) costs more too. jemalloc's own functions take less time than mozjemalloc's (6.2% vs 8.2%), though its slow paths (`mallocx_slow` for the DOM arena's explicit flags, `phn_merge_siblings`, the glue's `Lookup` on free) still show up. Linux has the same pattern but commits are free there, and jemalloc5 is neutral on Linux.
[^je5-android]: Mostly jemalloc's decay and idle purge returning pages (`madvise`) that the next DOM-heavy subtest faults back in, as with [^libpas-sp3]. With both off (experiment `a3cd37214ed9`), Android gains 1.5% and ends at −1.0% vs the baseline (not significant). The jQuery, ES5 and ES6 subtests gain 2-5%. Profiles of the regular build show the same first-touch signature as libpas (`nsINode::nsINode`, string buffers, `AttrArray`), plus jemalloc's slow-path functions (`Lookup`, `cache_bin_alloc_impl`, `phn_merge_siblings`, `rtree` lookups).
[^libpas-sp3]: libpas's scavenger. It wakes every 100 ms and decommits pages that have been empty for 300 ms (600 ms on macOS). Pages freed when one Speedometer 3 subtest tears down its DOM are returned to the OS before the next subtest rebuilds one, so that subtest faults them back in (Windows also recommits them, with a `VirtualQuery` per commit). mozjemalloc keeps them dirty. The loss is in the DOM-heavy TodoMVC-jQuery, -JavaScript-ES5 and -ES6-Webpack-Complex-DOM subtests (+8 to +10%). Profiles show the increase in first-touch code (`pas_page_base_construct`, node and string-buffer constructors, `memcpy`) and, on Windows, in `ZwQueryVirtualMemory`, while libpas's own allocator time is lower than mozjemalloc's. Confirmed by experiment `2f3a36f7912f` (scavenger off): +3.6% to +3.9% vs libpas on Linux, Windows and Android, ending 1-2% ahead of the baseline. Raising the 300 ms delay gives a dose-response: 1 s recovers +0.9% on Linux, +1.0% on Windows and +0.3% on Android (`da8f81c8b33c`); 5 s recovers +2.8%, +2.9% and +1.5% (`5e6dcfcdcdac`), which puts libpas level with or ahead of the baseline on Linux and Windows. The cost is moved, not removed: the scavenger is what returns libpas memory. macOS barely shows it, with a longer delay and 16 KB pages.
[^explicit]: Not a real saving. The baseline's explicit total includes PHC's metadata (`explicit/phc/metadata`, ~1.35 MB per content process on Linux and Windows, ~0.4 MB on macOS). The alternative builds have no PHC: `memory.configure` turns it off when an alternative allocator is selected. Without that entry the baseline matches all three within ~0.1 MB. Allocator overhead is reported under `heap/committed/*`, outside explicit, in every build. Resident unique memory is the fair comparison.
[^je5-rss]: Allocator bookkeeping and unused bin space. Each `moz_create_arena` becomes a jemalloc arena (~110 KB of metadata each), and freed pages stay dirty until the 10 s decay. On macOS, the AWSY memory reports for the 8 base content processes show jemalloc5's own overhead 2.9 MB above the baseline's per process: `heap/committed/bookkeeping` +1.8 MB and bin-unused +1.1 MB. After subtracting PHC's metadata and the slightly smaller heap, that roughly accounts for the +1.7 MB of resident-unique. Heap-unclassified matches the baseline on Linux (+0.4%), so this isn't untracked allocations.
[^libpas-rss]: Fragmentation. libpas leaves free space committed inside pages that still hold live objects, and its scavenger can only return wholly free pages. Measured locally on macOS, in an idle `example.com` content process:
    - **libpas:** 4.1 MB of live objects, plus 6.0 MB of free space in partly used pages (`waste`) and 0.25 MB of metadata. That's 10.3 MB committed, and vmmap shows 10.5 MB of dirty pages in its regions.
    - **mozjemalloc:** 4.4 MB live and 10.9 MB committed, but only 7.7 MB of it dirty. Its counters include run space it has never touched.

    So the same live data takes ~3 MB more touched memory with libpas. The compact and immortal metadata heaps are only ~0.5 MB resident, so it isn't unreported metadata. This also means comparing the allocators' `heap/committed` counters is misleading: mozjemalloc's include untouched memory and libpas's don't. Windows is in [^libpas-win-mem].
[^pa-rss]: PartitionAlloc returns emptied slot spans to the OS right away (the same `madvise`/decommit that costs it speed), and its metadata is compact, so content processes are smaller.
[^pa-startup]: PartitionAlloc does more work at process start: reserving its address-space pools, creating roots and the thread cache. This shows up in cpstartup and the Linux and Windows startup tests (ts_paint, sessionrestore, startup_about_home_paint, +1-4%). Not profiled.
[^pa-twinopen]: Same cause as [^pa-sp3]. In profiles of the parent main thread (`7cf9927343ee` vs `ec811b62e4bd`), PartitionAlloc's own functions (`EncodedPoolOffset`, `ThreadCache::GetFromCache`, `FreeInUnknownRoot`, slot-span free lists) add 3-4% of samples on Linux and Windows. The rest of the +8.7% Linux gap is spread across GC and window setup, within the run-to-run noise of 4 profiles.
[^pa-tsvgr]: Partly explained. The gap is in the `small-group-opacity-2500.svg` subtest on Linux. Part of it was content main-thread lock contention in PartitionAlloc's shared root; giving the main thread its own root (in the glue) cut the subtest time by 12%. Bigger thread caches gave a similar 12% but cost 1-3% content memory and weren't kept. Profiles (8 per build) show PartitionAlloc's allocator functions taking ~4% more of the content main thread than the baseline's, the same [^pa-sp3] cost, and the rest spread over layout and painting.
[^a11yr]: Mostly explained. a11yr builds and tears down accessibility trees, so it allocates and frees heavily on the content main thread. Gecko-profiled runs (`ec811b62e4bd`, `71b4be35fab9`, `7cf9927343ee`, `80da963f9255`, 8 profiles each) show:
    - mozjemalloc has no thread cache and takes the default arena's lock on every malloc and free (`MaybeMutex::Lock` from `arena_t::MallocSmall`). `MutexImpl::lock`/`unlock` alone are 3.8% of the baseline's a11yr main-thread samples on Linux and 5.3% on Windows.
    - The allocator's self time on Linux: baseline 11.0%, jemalloc5 8.5%, libpas 7.6% and PartitionAlloc 16.2%. jemalloc5 and libpas serve the same calls from lock-free thread caches; PartitionAlloc does too, but pays for free-list pointer decoding (`EncodedPoolOffset`, 4.6% alone) as in [^pa-sp3]. On Windows PartitionAlloc's allocator plus `ZwAllocateVirtualMemory` (commit/decommit) is ~4 points more than the baseline's.

    That explains the direction of all three and most of PartitionAlloc's gap. jemalloc5's −10.3% on Linux is larger than the ~2.5 points of allocator time it saves; the rest is not explained (cache locality is a guess, not checked).
[^noisy]: Noise. tsvg_static on Linux: libpas's six jobs are 44.1-48.5 ms plus one at 55.9 ms, against 42.6-46.6 ms for the baseline. The profiled runs show libpas using less content main-thread CPU than the baseline for this test. about:preferences on macOS is bimodal on every build, each job landing near ~95 ms or ~110-175 ms. libpas landed fast in 5 of 6 jobs and the baseline in about 2-3, which makes the −26%; PartitionAlloc and jemalloc5 jobs were spread the same way as the baseline's.
[^quantized]: The metric only has a few possible values, so one step is ±33%. Not meaningful.
[^mac-tp6-rss]: Partly noise. macOS tp6 resident memory has varied by ±10% between pushes of the same build, so the PartitionAlloc and jemalloc5 numbers may not be real. libpas's +14.3% is in line with the fragmentation in [^libpas-rss], which grows with heap size, but that hasn't been checked on these reports.
[^libpas-win-mem]: Explained (resident) / likely (heap-unclassified). tp6 on Windows, about 50 content processes per report. Resident-unique is +164 MB at the tabs-open checkpoint, ~3 MB per content process, though libpas reports less committed-but-unused memory than mozjemalloc there. Same as [^libpas-rss]: libpas's free space is in touched pages and part of mozjemalloc's committed memory isn't. Heap-unclassified is +31 MB (+0.6 MB per process) because heap-allocated is +52 MB. The glue subtracts the free objects that threads' local allocators hold, but outside macOS (where it can suspend threads and flush them) that is an estimate. That fits the pattern: libpas heap-unclassified is lower than the baseline on macOS (base −5.8%, tp6 −2.2%) and higher on Linux and Windows. Likely the residual of that estimate, not verified.
[^heapunc]: Small in absolute terms: +0.08 MB (jemalloc5) and +0.10 MB (libpas) per base content process on Windows, on ~2.1 MB. libpas is as in [^libpas-win-mem]. jemalloc5's glue already excludes objects in thread caches; the residual isn't explained.
[^cpstartup-quant]: Probably not meaningful. Each job reports a whole-millisecond value repeated across all 20 of its replicates: baseline jobs 52-55 ms, libpas 53-58 ms (one 58), so the median is +2 ms. perfcompare tests the 120 repeated replicates, which overstates the significance of 6 jobs. The profiles don't cover the measured startup because the content process is prelaunched.
[^few-jobs]: Perfherder only has 2-4 head jobs for this test, though all 6 ran; the data is inconsistent, so ignore this row.

## Open questions

1. Whether the Speedometer 3 gaps can be tuned away without costing memory: libpas's scavenger delay ([^libpas-sp3]; 5 s recovers most of it) and jemalloc5's decay times. Explained; the open part is the trade-off.
2. Why jemalloc5's a11yr gain on Linux (−10.3%) is larger than its allocator-time saving ([^a11yr]).
3. jemalloc5's small Windows base content heap-unclassified residual ([^heapunc]).

Data: profiles in `artifacts/prof7/` and `artifacts/prof8/` (Speedometer 3, with analysis and experiment comparisons in `artifacts/sp3inv/`); AWSY memory reports and local vmmap runs in `artifacts/awsy7/` and `artifacts/vm7/`.

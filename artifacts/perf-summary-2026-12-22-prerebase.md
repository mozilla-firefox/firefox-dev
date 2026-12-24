# Alt-allocator performance vs release-like mozjemalloc (2026-12-22)

Baseline: mozjemalloc built like release (no replace-malloc, PHC on, poison-on-free SOME), `db0baeeebd6d`.

| Allocator | Talos / browsertime push | AWSY push |
|---|---|---|
| PartitionAlloc | `6703022518ea` | `6703022518ea` |
| jemalloc5 | `1149786727de` | `1149786727de` |
| libpas | `544c62a84e25` | `ab6e04bc6369` (heap-accounting fix) |

Deltas are perfcompare-cli run medians (Mann-Whitney U). ✅ / ❌ mean perfcompare flagged a significant improvement / regression. A negative delta is better for memory and time, worse for speedometer3 and jetstream3. The number in parentheses is the job count on the smaller side: 3 jobs per platform, except Android Speedometer 3 (6-7). Rows without a mark are noise at this job count. Footnotes give the cause where we know it or have a good guess. "Hypothesis" means it hasn't been verified.

The previous table (2026-12-18, old baseline, before tuning and the heap-accounting fixes) is in `perf-summary-2026-12-18.md`.

| Suite | Platform | PartitionAlloc | jemalloc5 | libpas |
|---|---|---:|---:|---:|
| Base Content Explicit (awsy) | linux2404-64 | -18.5% (3) [^explicit] | -17.1% (3) [^explicit] | -16.1% (3) [^explicit] |
| Base Content Explicit (awsy) | macosx1500-aarch64 | -12.6% (3) | -8.4% (3) | -11.1% (3) |
| Base Content Explicit (awsy) | windows11-64 | -18.4% (3) | -17.2% (3) | -16.3% (3) |
| Base Content Heap Unclassified (awsy) | linux2404-64 | +0.2% (3) | +0.4% (3) | +3.9% (3) |
| Base Content Heap Unclassified (awsy) | macosx1500-aarch64 | -8.7% (3) | +1.8% (3) | -6.4% (3) |
| Base Content Heap Unclassified (awsy) | windows11-64 | +1.0% (3) | +4.0% (3) | +4.8% (3) |
| Base Content JS (awsy) | linux2404-64 | -1.2% ✅ (3) | -0.5% ✅ (3) | +1.2% ❌ (3) |
| Base Content JS (awsy) | macosx1500-aarch64 | -3.3% ✅ (3) | -3.3% ✅ (3) | -2.6% ✅ (3) |
| Base Content JS (awsy) | windows11-64 | -1.2% ✅ (3) | -0.5% ✅ (3) | +1.2% ❌ (3) |
| Base Content Resident Unique Memory (awsy) | linux2404-64 | -4.4% (3) [^pa-rss] | +14.5% (3) [^je5-rss] | +20.2% (3) [^libpas-rss] |
| Base Content Resident Unique Memory (awsy) | macosx1500-aarch64 | -7.3% (3) [^pa-rss] | +6.1% (3) | +7.3% (3) |
| Base Content Resident Unique Memory (awsy) | windows11-64 | -10.1% (3) [^pa-rss] | +1.4% (3) | +4.9% (3) |
| Explicit Memory tp6 (awsy) | linux2404-64 | -3.9% (3) | -2.9% (3) | -2.4% (3) |
| Explicit Memory tp6 (awsy) | macosx1500-aarch64 | -4.7% (3) | -2.8% (3) | -2.7% (3) |
| Explicit Memory tp6 (awsy) | windows11-64 | -7.5% (2) | -5.6% (3) | -3.6% (3) |
| Heap Unclassified tp6 (awsy) | linux2404-64 | +0.4% (3) | +3.0% (3) | +5.0% (3) |
| Heap Unclassified tp6 (awsy) | macosx1500-aarch64 | -8.1% (3) | -1.5% (3) | -2.8% (3) |
| Heap Unclassified tp6 (awsy) | windows11-64 | -1.4% (2) | -0.4% (3) | +6.2% (3) |
| Images tp6 (awsy) | linux2404-64 | -3.3% (3) | -1.7% (3) | +0.8% (3) |
| Images tp6 (awsy) | macosx1500-aarch64 | -3.0% (3) | -1.0% (3) | +1.0% (3) |
| Images tp6 (awsy) | windows11-64 | -3.2% (2) | -1.5% (3) | +1.8% (3) |
| JS tp6 (awsy) | linux2404-64 | -10.3% (3) [^js-tp6] | -9.4% (3) [^js-tp6] | -8.2% (3) [^js-tp6] |
| JS tp6 (awsy) | macosx1500-aarch64 | -0.9% (3) | -1.0% (3) | +0.7% (3) |
| JS tp6 (awsy) | windows11-64 | -1.2% (2) | -0.5% (3) | +1.4% (3) |
| Resident Memory tp6 (awsy) | linux2404-64 | -7.3% (3) | +0.6% (3) | +1.7% (3) |
| Resident Memory tp6 (awsy) | macosx1500-aarch64 | +1.2% (3) | -9.2% (3) [^mac-tp6-rss] | +11.6% (3) [^mac-tp6-rss] |
| Resident Memory tp6 (awsy) | windows11-64 | -1.8% (2) | +2.0% (3) | +5.9% (3) |
| jetstream3 (browsertime) | android-hw-a55-14-0-aarch64 | -2.5% (3) | -0.9% (3) | -2.6% (3) |
| jetstream3 (browsertime) | linux2404-64 | -2.1% (3) | +0.9% (3) | -1.6% (3) |
| jetstream3 (browsertime) | macosx1500-aarch64 | +0.3% (3) | +0.9% (3) | +0.7% (3) |
| jetstream3 (browsertime) | windows11-64 | -0.3% (3) | -0.8% (3) | +0.3% (3) |
| speedometer3 (browsertime) | android-hw-a55-14-0-aarch64 | -7.4% ❌ (6) [^pa-sp3] | -2.5% ❌ (6) [^je5-android] | -5.4% ❌ (6) [^libpas-madvise] |
| speedometer3 (browsertime) | linux2404-64 | -4.2% ❌ (3) [^pa-sp3] | +0.5% ✅ (3) | -3.0% ❌ (3) [^libpas-linux] |
| speedometer3 (browsertime) | macosx1500-aarch64 | -3.2% ❌ (3) [^pa-sp3] | +0.3% ✅ (3) | +0.7% ✅ (3) |
| speedometer3 (browsertime) | windows11-64 | -6.5% ❌ (3) [^pa-sp3] | -5.7% ❌ (3) [^je5-win] | -1.9% ❌ (3) |
| damp (devtools) | linux2404-64 | +0.0% (9) | +0.0% (9) | +0.0% (9) |
| damp (devtools) | macosx1500-aarch64 | +0.0% (8) | +0.0% (8) | +0.0% (8) |
| damp (devtools) | windows11-64 | +0.0% (9) | +0.0% (9) | +0.0% (9) |
| a11yr (talos) | linux2404-64 | +11.7% (3) [^a11yr] | -12.4% (3) [^a11yr] | -9.5% (3) |
| a11yr (talos) | macosx1500-aarch64 | +0.4% (3) | -2.8% (3) | -1.1% (3) |
| a11yr (talos) | windows11-64 | +14.3% (3) [^a11yr] | -4.3% (3) | -5.8% (3) |
| about_preferences_basic (talos) | linux2404-64 | +1.3% (3) | +0.9% (3) | +2.7% (3) |
| about_preferences_basic (talos) | macosx1500-aarch64 | +4.2% (3) | +0.3% (3) | +12.1% (3) |
| about_preferences_basic (talos) | windows11-64 | -9.3% (3) [^noisy] | -12.9% (3) [^noisy] | +8.0% (3) |
| cpstartup (talos) | linux2404-64 | +5.7% ❌ (3) [^pa-startup] | -3.8% ✅ (3) | +0.0% ✅ (3) |
| cpstartup (talos) | macosx1500-aarch64 | +0.0% ❌ (3) | +0.0% (3) | +1.5% ❌ (3) |
| cpstartup (talos) | windows11-64 | +6.1% ❌ (3) [^pa-startup] | +0.0% (3) | +2.0% (3) |
| cross_origin_pageload (talos) | linux2404-64 | +1.7% (3) | -2.7% ✅ (3) | +0.7% (3) |
| cross_origin_pageload (talos) | macosx1500-aarch64 | +0.3% (3) | -2.3% (3) | -3.5% (3) |
| cross_origin_pageload (talos) | windows11-64 | +10.7% ❌ (3) [^copl-win] | +7.8% ❌ (3) [^copl-win] | +3.2% ❌ (3) [^copl-win] |
| dromaeo_css (talos) | linux2404-64 | -0.2% (3) | -2.3% (3) | -2.7% (3) |
| dromaeo_css (talos) | macosx1500-aarch64 | +1.8% (3) | +2.9% (3) | -0.8% (3) |
| dromaeo_css (talos) | windows11-64 | +0.7% (3) | -1.6% (3) | -1.5% (3) |
| kraken (talos) | linux2404-64 | -1.0% (3) | +1.0% (3) | +0.1% (3) |
| kraken (talos) | macosx1500-aarch64 | -1.2% (3) | -0.2% (3) | +0.1% (3) |
| kraken (talos) | windows11-64 | +0.0% (3) | +0.1% (3) | -0.4% (3) |
| perf_reftest_singletons (talos) | linux2404-64 | +3.3% (3) | -5.9% (3) | +0.0% (3) |
| perf_reftest_singletons (talos) | macosx1500-aarch64 | +1.4% (3) | -1.0% (3) | -1.0% (3) |
| perf_reftest_singletons (talos) | windows11-64 | +3.1% (3) | -0.4% (3) | -1.5% (3) |
| sessionrestore (talos) | linux2404-64 | +3.1% ❌ (3) | -3.8% ✅ (3) | -6.7% ✅ (3) |
| sessionrestore (talos) | macosx1500-aarch64 | -0.4% (3) | -1.3% (3) | +4.9% ❌ (3) |
| sessionrestore (talos) | windows11-64 | +3.1% ❌ (3) | +0.6% ❌ (3) | -0.8% (3) |
| sessionrestore_many_windows (talos) | linux2404-64 | +4.3% ❌ (3) | -2.7% ✅ (3) | -3.6% ✅ (3) |
| sessionrestore_many_windows (talos) | macosx1500-aarch64 | +0.0% ✅ (3) | -1.1% (3) | +1.1% ❌ (3) |
| sessionrestore_many_windows (talos) | windows11-64 | +1.6% ❌ (3) | +0.2% (3) | -0.2% (3) |
| sessionrestore_no_auto_restore (talos) | linux2404-64 | +0.6% (3) | -4.7% (3) | -7.6% (2) |
| sessionrestore_no_auto_restore (talos) | windows11-64 | +0.8% (3) | -0.2% (3) | -1.7% (2) |
| startup_about_home_paint (talos) | linux2404-64 | +3.8% ❌ (3) | -3.4% ✅ (3) | -4.4% ✅ (3) |
| startup_about_home_paint (talos) | macosx1500-aarch64 | -0.4% ✅ (3) | -0.1% (3) | -0.1% ❌ (3) |
| startup_about_home_paint (talos) | windows11-64 | +2.7% ❌ (3) | +1.2% ❌ (3) | +0.6% (3) |
| startup_about_home_paint_cached (talos) | linux2404-64 | +3.1% ❌ (3) | -2.8% ✅ (3) | -4.8% ✅ (3) |
| startup_about_home_paint_cached (talos) | macosx1500-aarch64 | -0.6% (3) | -1.4% (3) | +0.3% ❌ (3) |
| startup_about_home_paint_cached (talos) | windows11-64 | +3.8% ❌ (3) | +1.5% ❌ (3) | +1.5% (3) |
| tabpaint (talos) | linux2404-64 | -0.5% (3) | +0.4% (3) | +0.2% (3) |
| tabpaint (talos) | macosx1500-aarch64 | +2.8% (3) | +1.4% (3) | +1.4% (3) |
| tabpaint (talos) | windows11-64 | -1.0% (3) | +0.5% (3) | -1.6% (3) |
| tart (talos) | linux2404-64 | +0.4% (3) | +0.4% (3) | -2.2% (3) |
| tart (talos) | macosx1500-aarch64 | -0.9% (3) | -1.8% (3) | -0.9% (3) |
| tart (talos) | windows11-64 | -1.3% (3) | +2.5% (3) | -1.9% (3) |
| tp5o (talos) | linux2404-64 | -0.4% (3) | -0.1% (3) | +0.1% (3) |
| tp5o (talos) | macosx1500-aarch64 | +0.8% (3) | +0.1% (3) | -1.1% (3) |
| tp5o (talos) | windows11-64 | +0.0% (3) | +0.0% (3) | +0.0% (3) |
| tp5o_webext (talos) | linux2404-64 | -0.2% (3) | +0.3% (3) | +0.3% (3) |
| tp5o_webext (talos) | macosx1500-aarch64 | -0.3% (3) | -1.3% (3) | -2.4% (3) |
| tp5o_webext (talos) | windows11-64 | +0.0% (3) | +0.0% (3) | +0.0% (3) |
| tresize (talos) | linux2404-64 | +0.7% (3) | -0.8% (3) | +1.5% ❌ (3) |
| tresize (talos) | macosx1500-aarch64 | -0.8% (3) | -2.1% ✅ (3) | -2.0% ✅ (3) |
| tresize (talos) | windows11-64 | +0.9% ❌ (3) | +2.4% ❌ (3) | -0.9% ✅ (3) |
| ts_paint (talos) | linux2404-64 | +3.1% ❌ (3) | -4.6% ✅ (3) | -5.4% ✅ (3) |
| ts_paint (talos) | macosx1500-aarch64 | -0.2% (3) | -0.8% (3) | +1.7% ❌ (3) |
| ts_paint (talos) | windows11-64 | +3.3% ❌ (3) | +0.7% (3) | -0.5% (3) |
| ts_paint_webext (talos) | linux2404-64 | +2.6% ❌ (3) | -1.1% (3) | -4.0% ✅ (3) |
| ts_paint_webext (talos) | macosx1500-aarch64 | -1.3% (3) | -1.7% ✅ (3) | -2.8% ✅ (3) |
| ts_paint_webext (talos) | windows11-64 | +3.7% ❌ (3) | +0.7% (3) | -0.2% (3) |
| tscrollx (talos) | linux2404-64 | -2.1% (3) | -2.1% (3) | -2.1% (3) |
| tscrollx (talos) | macosx1500-aarch64 | -5.9% (3) | +0.0% (3) | -5.9% (3) |
| tscrollx (talos) | windows11-64 | +0.0% (3) | -6.0% (3) | +0.0% (3) |
| tscrollx_paint_skip (talos) | linux2404-64 | +0.0% (3) | +0.0% (3) | +0.0% (3) |
| tscrollx_paint_skip (talos) | macosx1500-aarch64 | +0.0% (3) | +0.0% (3) | -33.3% (3) [^quantized] |
| tscrollx_paint_skip (talos) | windows11-64 | -9.1% (3) | -9.1% (3) | +9.1% (3) |
| tsvg_static (talos) | linux2404-64 | +12.3% (3) [^noisy] | -4.4% (3) | +52.5% (3) [^noisy] |
| tsvg_static (talos) | macosx1500-aarch64 | +4.0% (3) | -1.3% (3) | -7.7% (3) |
| tsvg_static (talos) | windows11-64 | +4.6% (3) | -1.2% (3) | -0.6% (3) |
| tsvgr_opacity (talos) | linux2404-64 | +7.8% (3) | -6.9% (3) | +8.2% (3) |
| tsvgr_opacity (talos) | macosx1500-aarch64 | -7.9% (3) | -2.7% (3) | -6.4% (3) |
| tsvgr_opacity (talos) | windows11-64 | -1.2% (3) | -0.8% (3) | -0.4% (3) |
| tsvgx (talos) | linux2404-64 | +4.5% (3) | +3.1% (3) | -0.5% (3) |
| tsvgx (talos) | macosx1500-aarch64 | -1.1% (3) | -1.0% (3) | -2.4% (3) |
| tsvgx (talos) | windows11-64 | +1.8% (3) | +3.5% (3) | +4.8% (3) |
| twinopen (talos) | linux2404-64 | +4.5% ❌ (3) | -1.2% ✅ (3) | +0.5% (3) |
| twinopen (talos) | macosx1500-aarch64 | -0.4% (3) | -1.0% ✅ (3) | -3.6% ✅ (3) |
| twinopen (talos) | windows11-64 | +0.7% (3) | +0.0% ✅ (3) | -1.7% ✅ (3) |

[^pa-sp3]: PartitionAlloc spends more of the content main thread in the allocator: 9.5-10.3% of Speedometer 3 samples on Windows and Linux vs 7.0% for mozjemalloc, and on Android 35.5 s vs 32 s of main-thread CPU for the same run. The extra cost is decoding its encoded free-list pointers (`EncodedPoolOffset`, `FreelistEntry::GetNextInternal`, ~3%, including `ThreadCache::ClearBucket` walking whole free lists), thread-cache lookups, and freeing emptied slot spans straight back to the OS (`madvise` on Linux and Android, about 1% on Android; `NtAllocateVirtualMemory`/`NtFreeVirtualMemory` on Windows). The encoding is a hardening feature, so this cost is inherent. A larger empty slot span ring or no `kDiscardUnusedSystemPages` might recover about 1%.
[^je5-win]: Mostly explained by jemalloc's `retain` option, which our Windows build had off and Linux, macOS and Android aarch64 have on. Without it, every slab and large extent is its own `VirtualAlloc` region that is never split or merged, and purging releases it, so memory is recommitted and page-faulted again more often. The profiles showed twice the baseline's `ZwAllocateVirtualMemory` time, with the slowdown spread across Gecko code. Turning `retain:true` on (`4c4648f99182`) improves Windows Speedometer 3 by 3.5%, from −5.7% to −2.4% vs baseline, with no significant memory change. The remaining ~2.4% is not explained.
[^je5-android]: With 6-7 jobs per side this is about one standard deviation between phones. Profiles show the same main-thread CPU as the baseline (within 1%), so this may be mostly noise. The earlier 2-vs-3 job comparison reported −4.8%.
[^libpas-madvise]: Mostly explained. libpas's page commit (`commit_impl`) makes an `madvise(MADV_DODUMP)` call and its decommit makes `madvise(MADV_DONTDUMP)`. That's ~1.6% of Android main-thread samples, mostly while allocating DOM nodes, against ~0.15% for the baseline. These calls only change whether pages go into core dumps, but they change kernel memory-map flags, which takes the address-space lock and splits mappings. Firefox uses minidumps, so they buy nothing. Dropping both (`1bd2b61a478d`) improves Android Speedometer 3 by 3.5%, from −5.4% to −2.0% vs baseline (3 jobs), with no memory change. The fix is a 2-line change in vendored libpas.
[^libpas-linux]: Explained; same cause as on Android. In the Linux Speedometer 3 profiles, `madvise` takes 382 main-thread samples per run vs 72 for the baseline, all from libpas's `commit_impl`. Dropping the dump-advice calls (`1bd2b61a478d`) improves Linux Speedometer 3 by 3.0%, which brings it level with the baseline (−0.1%).
[^explicit]: Not a real saving. The baseline's explicit total includes PHC's metadata (`explicit/phc/metadata`, ~1.35 MB per content process on Linux and Windows, ~0.4 MB on macOS). The alternative builds have no PHC: `memory.configure` turns it off when an alternative allocator is selected. Without that entry the baseline matches all three within ~0.1 MB (Linux: baseline 7.71 MB, minus 1.34 MB PHC, vs 6.28-6.47 MB). Allocator overhead (bin-unused, bookkeeping, waste) is reported under `heap/committed/*`, outside explicit, in every build. Resident unique memory is the fair comparison: there, jemalloc5 and libpas use 0.2-1.7 MB more than the baseline and PartitionAlloc 0.4-1.4 MB less. Checked against the about:memory reports the AWSY jobs upload.
[^je5-rss]: Likely mostly per-arena costs. Each `moz_create_arena` becomes a jemalloc arena (~110 KB of metadata each), and freed pages stay dirty until the 10 s decay. Heap-unclassified now matches the baseline, so this isn't untracked allocations.
[^libpas-rss]: About 6 MB of free memory that libpas keeps committed rather than returning to the OS (its scavenger is lazier than mozjemalloc's purging). Heap-unclassified now matches the baseline after the `LocalAllocatorFreeBytes` fix, so the memory is free, not leaked.
[^pa-rss]: PartitionAlloc returns emptied slot spans to the OS right away (the same `madvise`/decommit that costs it speed), and its metadata is compact, so content processes are smaller.
[^js-tp6]: Noise, not the allocators. Each AWSY tp6 run lands near either ~181 MB or ~200 MB. The ~200 MB runs have ~9 MB more JS runtime memory in the parent process (`js-main-runtime/runtime`: shared `script-data` 12 vs 4.7 MB, `temporary` 1.5 vs 0.02 MB) at the low-memory checkpoints. Two of the baseline's three Linux runs landed high, against one of three for PartitionAlloc and none for jemalloc5 and libpas. On Windows the pattern is reversed. Comparing only the ~181 MB runs, all four builds are within ±1.5%. Why a run lands high (probably when the parent's script data is captured relative to GC) is not known. Checked against the AWSY about:memory reports.
[^copl-win]: Unexplained. The test loads a page with cross-origin iframes, starting 33-52 content processes per cycle, and takes ~152 ms on the baseline. The alternative builds take 5-16 ms longer, and every one of their jobs was slower than every baseline job, but that's only 3 jobs per side. Profiles (`245ee1e0671c`, `b24c2f3fadc7`, `2f0b7c83fb52`) don't show the cause. In the new content processes the allocator's share of main-thread samples is the same as the baseline's (5.4-8.2% vs 6.4-9.9%). Windows memory commit/release calls are 2-3x the baseline's, but that's ~1 ms per process. `retain:true` didn't change jemalloc5's number (−1.3%, noise). The clean run with more jobs should confirm whether the gap is real.
[^pa-startup]: PartitionAlloc does more work at process start: reserving its address-space pools, creating roots and the thread cache. This shows up in cpstartup and the Linux and Windows startup tests (ts_paint, sessionrestore, startup_about_home_paint, +2-4%). Not profiled.
[^a11yr]: a11yr has large run-to-run variation at 3 jobs (none of these deltas is marked significant). PartitionAlloc's direction matches its Speedometer 3 cost in DOM-heavy code.
[^noisy]: A single-value test with large variation at 3 jobs, not marked significant. Some of these flipped sign since the 2026-12-18 run.
[^quantized]: The metric only has a few possible values, so one step is ±33%. Not meaningful.
[^mac-tp6-rss]: The macOS tp6 resident numbers move ±10% between pushes of the same build (the `-vms` workers). Not significant.

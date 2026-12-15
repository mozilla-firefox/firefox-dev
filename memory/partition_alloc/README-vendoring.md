Chromium's PartitionAlloc, vendored for
`--enable-alt-allocator=partition_alloc` (glue in
`memory/build/alt/partition_alloc_glue.cpp`).

Upstream: https://chromium.googlesource.com/chromium/src at
804eadebdc1c030e562a88891ae17ac56454da32
(`base/allocator/partition_allocator/`).

`src/partition_alloc/` is copied unmodified, minus tests, perftests, the
`pointers/` (raw_ptr) and `shim/` directories and GN files. `LICENSE` is
Chromium's top-level LICENSE, which the sources refer to.

The buildflags and the source lists in `memory/build/moz.build` come from
PartitionAlloc's standalone GN build (`gn/BUILDCONFIG.gn`), first generated on
macOS arm64 with:

    gn gen out --args='is_debug=false is_official_build=true
        dcheck_always_on=false use_allocator_shim=true
        use_partition_alloc_as_malloc=true enable_backup_ref_ptr_support=false'

after removing the Linux-only assert in `gn/BUILDCONFIG.gn`, stubbing
`//testing/gtest` and dropping the ARC config line from the shim target (all
in a scratch copy). `buildflags.h` is the output of the
`//src/partition_alloc:buildflags` action (`write_buildflag_header.py`); the
sources are those of the `allocator_base` and `allocator_core` targets. The
shim itself is not built: Firefox's Zone.c and the glue take its place.

There is one `gen/<target_os>-<target_cpu>/partition_alloc/buildflags.h` per
target (`mac-arm64`, `mac-x64`, `linux-x64`, `linux-arm64`, `win-x64`,
`win-x86`, `win-arm64`, `android-arm`, `android-arm64`, `android-x64`), which
`memory/build/moz.build` picks from `OS_TARGET` and `TARGET_CPU`. `gn` was not
available for them, so `gen/gen_buildflags.py` transcribes, for the arguments
above, what `partition_alloc.gni` and the `buildflags` declaration in
`src/partition_alloc/BUILD.gn` compute for each `target_os`/`target_cpu`, and
runs upstream's `write_buildflag_header.py` on that, as GN's action does:

    python3 memory/partition_alloc/gen/gen_buildflags.py \
        <chromium>/base/allocator/partition_allocator

Its `mac-arm64` output is identical to the `gn gen` one. The arguments are
those of Chromium's `build_overrides/partition_alloc.gni` for an official
release build on every one of these targets (PartitionAlloc as malloc through
the shim), minus BackupRefPtr; what differs per target comes from
`partition_alloc.gni` itself: 64-bit pointers (GigaCage, zero segment,
out-of-GigaCage metadata, checked span), memory tagging on Linux and Android
arm64, pkeys (thread isolation) on Linux x64 and priority-inheritance locks on
64-bit Android. `SHIM_SUPPORTS_SIZED_DEALLOC` and
`CAN_UNWIND_WITH_FRAME_POINTERS` keep the standalone build's 0 (Chromium
derives them from its own toolchain config; neither matters without the shim
or debug stack traces). The user-space zero segment is off on Windows: it
reserves the low 4 GiB, where Firefox's DLL interceptor puts the trampolines
for its 10-byte patches on x64.

The per-target source lists follow `allocator_base` and `allocator_core` in
`src/partition_alloc/BUILD.gn`: the `is_win`, `is_posix`, `is_linux`,
`is_android`, `is_apple`/`is_mac` blocks, `stack/asm/<cpu>/`, the Apple
frameworks and Windows' `winmm.lib`, `HAVE_DLADDR` on Apple, `HAS_PR_MTE_MACROS`
on Android and the `memory_tagging` config (`+mte`) on Linux and Android arm64.

The updates since then were made without `gn`: new buildflags and source
list changes were read off the `buildflags` declaration and the two targets in
`src/partition_alloc/BUILD.gn` and the argument defaults in
`partition_alloc.gni`, for the same arguments, and added to
`gen/gen_buildflags.py`. `CAN_USE_ANDROID_FAST_TLS` is 1 on Android arm, arm64
and x64 as in Chromium, but `PA_CONFIG(CAN_USE_ANDROID_FAST_TLS)` also needs
`__ANDROID_API__ >= 29` (Firefox builds for 26), and the slot is only used once
`EnableAndroidFastTls()` is called, which the glue doesn't do.

This is Chromium's configuration for PartitionAlloc as malloc, except
BackupRefPtr, which only protects Chromium's raw_ptr<T>.

`ENABLE_AUTO_PARTITIONING` is set to 1 by hand in every
`gen/*/partition_alloc/buildflags.h`, only for the four thread cache slots it
allows per thread (`kMaxThreadCacheIndex`; Chromium ships with 1).
The alloc-token partitioning it drives lives in the shim, which is not built;
the glue gives slots 2 and 3 to SpiderMonkey's "JS malloc" arenas instead.

With more than one thread cache slot, `ThreadCache::GetEnclosingTls()`
upstream falls back to `GetTls()`, which returns the tombstone while
`TlsDestructor()` tears the caches down, so thread exit crashes.
`internal/thread_cache_internal.h` and `thread_cache.cc` are patched so each
`ThreadCache` records its slot (`index_`, in existing padding) and computes
its `PartitionTls` from it, as the single-slot case does.

On Windows, MSVC's STL declares `std::atomic<size_t>` `alignas(8)`, which
overrides the `#pragma pack(1)` on `PartitionPageMetadata` and makes it 40
bytes instead of 32 (36 on x86). Chromium builds with libc++ and doesn't hit
this. Under `_MSC_VER`, `partition_page.h` makes
`SubsequentPageMetadata::raw_size` a plain `size_t` read and written with
relaxed `__atomic` builtins.

These two are the only changes to the vendored sources.

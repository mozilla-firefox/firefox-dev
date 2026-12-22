WebKit's libpas (the allocator behind bmalloc), vendored for
`--enable-alt-allocator=libpas` (glue in `memory/build/alt/libpas_glue.cpp`).

Upstream: https://github.com/WebKit/WebKit at
3658e50f1c3e532df0fe4442daa3a7fd08571575.

Copied unmodified, except as noted at the end:
- `src/libpas/`: every `.c`, `.h` and `.def` from
  `Source/bmalloc/libpas/src/libpas/`.
- `src/bmalloc/`: `BPlatform.h`, `BExport.h` and `BCompiler.h` from
  `Source/bmalloc/bmalloc/`, which libpas includes when built as part of
  bmalloc. None of WebKit's C++ bmalloc layer is used.

Each file carries its own BSD-2-Clause license header.

The build mirrors `Source/bmalloc/CMakeLists.txt`: `PAS_BMALLOC=1`,
`PAS_BMALLOC_HIDDEN=1` and `_GNU_SOURCE`, with the same fifteen `.c` files
compiled as C++. The glue provides what WebKit's bmalloc otherwise does
(`g_config` and the `pas_system_heap_*` hooks).

The same sources and defines build on every target WebKit builds libpas for
(64-bit x86_64 and arm64; `BENABLE_LIBPAS` in `BPlatform.h`): its GTK, WPE and
Windows CMake ports use the same `CMakeLists.txt` and, on these CPUs, libpas as
bmalloc (`WebKitFeatures.cmake`). Per platform, as WebKit does:

- Windows: built with clang-cl; the C++-compiled files get `-TP` and C++23
  (WebKit's `CMAKE_CXX_STANDARD`), and x86_64 gets `-mcx16`
  (`Source/bmalloc/CMakeLists.txt`). `pas_futex.c` needs `synchronization.lib`
  for `WaitOnAddress`.
- Linux x86_64 also gets `-mcx16`, where WebKit would link libatomic for
  libpas' 16-byte atomics.
- Android is not a WebKit port; libpas treats it as Linux. Its thread-local
  cache is a `__thread` variable, which below API 29 is emulated TLS that calls
  malloc on first use in each thread, so configure requires
  `--with-android-version=29` or later.

Beyond WebKit's flags: `BUILDING_bmalloc` is defined as WebKit's framework
build does, so `BEXPORT` is not `dllimport` on Windows; libpas sources build
without `-Werror` (Firefox's warning set is wider than WebKit's); and on Linux
`pas_probabilistic_guard_malloc_allocator.c` gets `MADV_FREE=8`, which the
build sysroot's glibc headers predate.

`pas_lock.h` calls `os_unfair_lock_lock_with_flags`, as WebKit does with the
public SDK, so the macOS build runs on macOS 15 or later only.

Compared with shipping Safari on macOS, which is arm64e and built with Apple's
internal SDK, this arm64 build gets what WebKit's own headers choose for it:
`PAS_ENABLE_ASSERT` is 0 (`pas_config.h`, arm64 Darwin release builds), MTE is
compiled out (`PAS_ENABLE_MTE` needs the internal SDK and arm64e), and
probabilistic guard malloc stays off, as in Safari unless JSC's
`libpasForcePGMWithRate` option forces it. Scavenger timings are libpas'
defaults, which WebKit does not override outside mini mode.

On Windows, libpas commits each mapping in full when it maps it, so the
compact heap reservation (128 MB) counts against the commit limit in every
process, though an idle process uses about 20 MB of it, and test runs with many
processes run out of commit. `pas_compact_heap_reservation.c` is patched to use
its PlayStation path on Windows too: reserve the range with `MEM_RESERVE` and
commit pages as the bottom and top bump fronts reach them.

On Linux and Android, `pas_page_malloc.c` no longer calls
`madvise(MADV_DODUMP)` when it commits pages and `madvise(MADV_DONTDUMP)` when
it decommits them. Those calls only choose what goes into core dumps, which
Firefox does not use (crash reports are minidumps), but each one changes the
mapping's flags, so it takes the kernel's address-space lock for writing and
splits mappings. Commits happen on the allocation path, and the calls cost
~1.6% of the content main thread on Android in Speedometer 3; dropping them
improved Speedometer 3 by about 3% on Linux and Android.

These two patches are the only changes to the vendored sources.

Upstream jemalloc, vendored for `--enable-alt-allocator=jemalloc5` (glue in
`memory/build/alt/jemalloc5_glue.cpp` and `jemalloc5_helpers.c`).

Upstream: https://github.com/jemalloc/jemalloc at
ce1d5ef708a4f374d48e7c6dc7a6fc262bfa5284 (5.4.0-161).

`src/*.c` (the sources upstream builds on every platform, minus the macOS
`zone.c`), `include/jemalloc/internal/` (minus the generated headers),
`include/msvc_compat/` (used on Windows) and `COPYING` (as `LICENSE`) are
copied unmodified.

## Generated headers

`gen/<OS_TARGET>-<TARGET_CPU>/` holds, per target, the headers upstream's
configure and make generate: `include/jemalloc/*.h` and, from
`include/jemalloc/internal/`, `jemalloc_internal_defs.h`,
`jemalloc_preamble.h`, `private_namespace.h`, `private_namespace.gen.h`,
`public_namespace.h` and `public_unnamespace.h`. `memory/build/moz.build`
puts the directory for the build's target ahead of `include/`.

Each comes from an out-of-tree, cross-compiling configure of a clean
checkout (autoconf already run), always with

    $SRC/configure --with-jemalloc-prefix=je_ --without-export \
        --disable-zone-allocator --disable-cxx --with-private-namespace=moz_je_ \
        --disable-doc --with-version=$(git -C $SRC describe --long --abbrev=40) \
        --build=aarch64-apple-darwin --host=<host> <extra>
    make include/jemalloc/internal/private_namespace.h

(`make build_lib_static` gives the same headers). `--build` differs from
`--host` everywhere so that configure never runs test programs on the
machine doing the generation: LG_PAGE, LG_VADDR and the other run-time
probes take upstream's cross-compiling answers, or the values below. CC, NM
and AR are the target's clang (with its sysroot) and llvm-nm/llvm-ar; for
the configure link tests, `LDFLAGS=-fuse-ld=lld`.

| directory          | CC                                       | `--host`                  | extra                                              |
|--------------------|------------------------------------------|---------------------------|----------------------------------------------------|
| `Darwin-aarch64`   | `clang` (native, no `--build`/`--host`)   |                           |                                                    |
| `Darwin-x86_64`    | `clang -arch x86_64`                     | `x86_64-apple-darwin`     | `--with-lg-vaddr=48`                               |
| `Android-aarch64`  | NDK r30 `aarch64-linux-android26-clang`  | `aarch64-linux-android`   |                                                    |
| `Android-arm`      | NDK r30 `armv7a-linux-androideabi26-clang` | `arm-linux-androideabi` |                                                    |
| `Android-x86_64`   | NDK r30 `x86_64-linux-android26-clang`   | `x86_64-linux-android`    | `--with-lg-vaddr=48`                               |
| `Android-x86`      | NDK r30 `i686-linux-android26-clang`     | `i686-linux-android`      |                                                    |
| `Linux-x86_64`     | Firefox CI clang + x86_64 sysroot        | `x86_64-pc-linux-gnu`     | `--with-lg-vaddr=48`                               |
| `Linux-aarch64`    | Firefox CI clang + aarch64 sysroot       | `aarch64-unknown-linux-gnu` |                                                  |
| `WINNT-x86_64`     | Firefox CI clang-cl (+ its winsysroot)   | `x86_64-w64-mingw32`      | `--with-lg-vaddr=48`, Windows options below        |
| `WINNT-x86`        | Firefox CI clang-cl (+ its winsysroot)   | `i686-w64-mingw32`        | Windows options below                              |
| `WINNT-aarch64`    | Firefox CI clang-cl (+ its winsysroot)   | `aarch64-w64-mingw32`     | Windows options below                              |

On Windows, `--with-jemalloc-prefix=je5_` replaces `je_` and
`--with-malloc-conf=narenas:4,tcache:false` is added (with `,retain:true` on
64-bit Windows, see below), and configure runs with
`je_cv_pause_msvc=yes` in the environment (it only matters for x86 and
x86_64).

On macOS, configure runs with `ac_cv_func_pthread_atfork=no` in the
environment, so that jemalloc does not register pthread_atfork handlers:
`memory/build/Zone.c` drives its fork handlers from the malloc zone's
force_lock and force_unlock instead, as mozjemalloc's are (see
`memory/build/alt/jemalloc5_glue.cpp`).

`Darwin-aarch64` is the original native macOS arm64 output, unchanged
otherwise. The
Linux and Windows headers were generated inside Firefox's CI build tasks
(build-linux64, build-linux64-aarch64, build-win64, build-win32,
build-win64-aarch64), which have those sysroots, with the compiler command
Firefox's configure chose for the target.

The update to ce1d5ef708a4 did not regenerate every target: upstream's
configure was run natively on macOS arm64 at the old and new revisions, and
the difference (version, the `JEMALLOC_HAVE_ATTR_ALLOC_SIZE` guard in
`jemalloc.h` and `jemalloc_macros.h`, and the private symbol list) was applied
to every target's headers. `JEMALLOC_HAVE_PROCESS_MADVISE`, whose check no
longer needs `sys/pidfd.h` and would now pass on Linux and Android, stays
undefined: only HPA, which is off, uses it.

Choices that matter:

- LG_PAGE (compile-time, must be at least the run-time page size) is
  upstream's default for each host: 14 on macOS arm64 (16 KiB pages), 12 on
  macOS x86_64 (Rosetta also uses 4 KiB pages for x86_64), 16 on aarch64
  Linux (covers 4, 16 and 64 KiB kernels), 12 on x86 and x86_64 Linux and on
  Windows. On Android upstream picks 12 where the NDK declares `PAGE_SIZE`
  (arm, x86) and 14 where it does not (aarch64, x86_64), so the 64-bit builds
  run on 16 KiB-page devices (Android 15+) and the 16 KiB x86_64 emulator.
- LG_VADDR: on x86_64 upstream reads it from CPUID on the build machine and
  uses 57 when cross compiling. `--with-lg-vaddr=48` pins the value CPUID
  gives on most machines, which is also the user address space on macOS,
  Windows, and Linux without an explicit high mmap hint; 57 would add a third
  rtree level to every lookup. aarch64 uses upstream's fixed 48; 32-bit
  targets 32 (Windows: computed from LG_SIZEOF_PTR_WIN).
- TLS: upstream disables `__thread` on macOS, Android and Windows (pthread
  keys; `__declspec(thread)` and a TLS callback on Windows), so the Android mozglue
  shared library uses no initial-exec TLS. On Linux it uses initial-exec
  TLS, which is fine there because mozglue is linked into each executable.
- Windows has no weak symbols, so jemalloc's `je_malloc_conf` cannot be
  overridden by the glue there; `--with-malloc-conf=narenas:4,tcache:false` compiles the
  glue's setting in instead.
- `retain:true` on 64-bit Windows: upstream turns `retain` on by default only
  where it defines `JEMALLOC_RETAIN`: the 64-bit Linux, Android and macOS
  headers here. Without it on Windows, every slab and large
  extent is its own `VirtualAlloc` region that is never split or merged, and
  purging releases it with `MEM_RELEASE`, so freed memory is mapped, committed
  and page-faulted in again. With it, jemalloc splits and merges extents
  within each reservation and decommits with `MEM_DECOMMIT`. That improved
  Windows Speedometer 3 by 3.5% with no significant memory change. 32-bit
  Windows keeps the default, since retained address space is never given back.
- Windows prefix: mozmemory_wrap.h already names mozglue's Windows malloc
  entry points `je_malloc` etc., so jemalloc's public functions are `je5_*`
  there and the glue calls them by that name. (Its options environment variable is
  then `JE5_MALLOC_CONF`.)
- `je_cv_pause_msvc=yes`: upstream's probe compiles `_mm_pause()` without a
  header, which MSVC accepts as an intrinsic but clang-cl rejects, leaving
  CPU_SPINWAIT empty. The cache variable gives the answer MSVC gets.
- WINNT-x86: upstream's private symbol extraction does not strip the `_`
  that 32-bit Windows prefixes to C symbols, so its `private_namespace.h` /
  `private_namespace.gen.h` would name `_foo`. Those two files are the
  WINNT-x86_64 ones instead (the same set of jemalloc globals).
- Windows builds jemalloc and the glue with `-DJEMALLOC_EXPORT=`, as
  upstream's static-library msvc projects do; the generated default is
  `__declspec(dllimport)`, which broke calls into jemalloc inside mozglue.

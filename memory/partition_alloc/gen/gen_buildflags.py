# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at http://mozilla.org/MPL/2.0/.

# Writes gen/<target_os>-<target_cpu>/partition_alloc/buildflags.h with
# PartitionAlloc's own write_buildflag_header.py, from the flags the
# //src/partition_alloc:buildflags target of its standalone GN build would pass
# for these gn args (see README-vendoring.md):
#
#   is_debug=false is_official_build=true dcheck_always_on=false
#   use_allocator_shim=true use_partition_alloc_as_malloc=true
#   enable_backup_ref_ptr_support=false
#
# The values are transcribed from partition_alloc.gni and
# src/partition_alloc/BUILD.gn, in the order of the `flags` list there.
#
# Usage: gen_buildflags.py <partition_allocator checkout dir>

import os
import subprocess
import sys
import tempfile

TARGETS = [
    ("mac", "arm64"),
    ("mac", "x64"),
    ("linux", "x64"),
    ("linux", "arm64"),
    ("win", "x64"),
    ("win", "x86"),
    ("win", "arm64"),
    ("android", "arm"),
    ("android", "arm64"),
    ("android", "x64"),
]


def flags(target_os, target_cpu):
    is_android = target_os == "android"
    is_linux = target_os == "linux"
    is_mac = target_os == "mac"
    is_win = target_os == "win"
    has_64_bit_pointers = target_cpu in ("x64", "arm64")
    # partition_alloc.gni
    has_memory_tagging = target_cpu == "arm64" and (is_linux or is_android)
    # Not on Windows, unlike partition_alloc.gni: the zero segment reserves
    # [0, 4 GiB + 1 MiB), and Firefox's DLL interceptor needs trampolines below
    # 2 GiB for its 10-byte patches on x64 (the DLL blocklist's
    # NtMapViewOfSection hook among them), which then fail.
    enable_user_space_zero_segment = has_64_bit_pointers and (
        is_mac or is_linux or is_android
    )
    move_metadata_outside_gigacage = has_64_bit_pointers
    enable_pkeys = is_linux and target_cpu == "x64"
    enable_partition_lock_priority_inheritance = is_android and target_cpu in (
        "x64",
        "arm64",
    )
    use_checked_span = has_64_bit_pointers
    can_use_android_fast_tls = is_android and target_cpu in ("arm", "arm64", "x64")
    # BUILD.gn
    stack_scan_supported = target_cpu in ("x64", "x86", "arm", "arm64")
    return [
        ("ENABLE_USER_SPACE_ZERO_SEGMENT", enable_user_space_zero_segment),
        ("USER_SPACE_ZERO_SEGMENT_SIZE_MB", 4097),
        ("BACKUP_REF_PTR_EXTRA_OOB_CHECKS", False),
        ("BACKUP_REF_PTR_POISON_OOB_PTR", False),
        ("CAN_UNWIND_WITH_FRAME_POINTERS", False),
        ("CAN_USE_ANDROID_FAST_TLS", can_use_android_fast_tls),
        ("CHECKED_SPAN", use_checked_span),
        ("CHECKED_SPAN_HAS_METADATA_SUPPORT", False),
        ("DCHECKS_ARE_ON", False),
        ("DCHECK_IS_CONFIGURABLE", False),
        ("ENABLE_AUTO_PARTITIONING", False),
        ("ENABLE_BACKUP_REF_PTR_FEATURE_FLAG", False),
        ("ENABLE_BACKUP_REF_PTR_INSTANCE_TRACER", False),
        ("ENABLE_BACKUP_REF_PTR_SLOW_CHECKS", False),
        ("ENABLE_BACKUP_REF_PTR_SUPPORT", False),
        ("ENABLE_BRP_FOR_UNPROTECTED_IN_RELEASE_RAW_PTR", False),
        ("ENABLE_DANGLING_RAW_PTR_CHECKS", False),
        ("ENABLE_DANGLING_RAW_PTR_FEATURE_FLAG", False),
        ("ENABLE_GWP_ASAN_SUPPORT", False),
        ("ENABLE_PARTITION_LOCK_REENTRANCY_CHECK", False),
        (
            "ENABLE_PARTITION_LOCK_PRIORITY_INHERITANCE",
            enable_partition_lock_priority_inheritance,
        ),
        ("ENABLE_PKEYS", enable_pkeys),
        ("ENABLE_POINTER_ARITHMETIC_TRAIT_CHECK", True),
        ("ENABLE_POINTER_COMPRESSION", False),
        ("ENABLE_POINTER_SUBTRACTION_CHECK", False),
        ("ENABLE_SYSTEM_FREE_FALLBACK", False),
        (
            "MOVE_METADATA_OUT_OF_GIGACAGE_FOR_64_BITS_POINTERS",
            move_metadata_outside_gigacage,
        ),
        (
            "ENABLE_MOVE_METADATA_OUT_OF_GIGACAGE_TRIAL",
            move_metadata_outside_gigacage,
        ),
        ("ENABLE_THREAD_ISOLATION", enable_pkeys),
        ("EXPENSIVE_DCHECKS_ARE_ON", False),
        ("FORCE_DISABLE_BACKUP_REF_PTR_FEATURE", False),
        ("FORCE_ENABLE_RAW_PTR_EXCLUSION", False),
        ("FORWARD_THROUGH_MALLOC", False),
        ("HAS_64_BIT_POINTERS", has_64_bit_pointers),
        ("HAS_MEMORY_TAGGING", has_memory_tagging),
        ("IS_ANDROID", is_android),
        ("IS_ASAN", False),
        ("IS_CHROMEOS", False),
        ("IS_COMPONENT_BUILD", False),
        ("IS_DEBUG", False),
        ("IS_HWASAN", False),
        ("MEMORY_TOOL_REPLACES_ALLOCATOR", False),
        ("OFFICIAL", True),
        ("RAW_PTR_ZERO_ON_CONSTRUCT", True),
        ("RAW_PTR_ZERO_ON_DESTRUCT", False),
        ("RAW_PTR_ZERO_ON_MOVE", True),
        ("REALLOC_GROWTH_FACTOR_MITIGATION", False),
        ("REMOVE_UNPROTECTED_IN_RELEASE_TRAIT", True),
        ("RECORD_ALLOC_INFO", False),
        ("SHIM_SUPPORTS_ALLOC_TOKEN", False),
        ("SHIM_SUPPORTS_SIZED_DEALLOC", False),
        ("SMALLER_PARTITION_COOKIE", False),
        ("STACK_SCAN_SUPPORTED", stack_scan_supported),
        ("USE_ALLOCATOR_SHIM", True),
        ("USE_ASAN_BACKUP_REF_PTR", False),
        ("USE_ASAN_BACKUP_REF_PTR_V2", False),
        ("USE_FULL_MTE", False),
        ("USE_LARGE_EMPTY_SLOT_SPAN_RING", True),
        ("USE_PARTITION_ALLOC", True),
        ("USE_PARTITION_ALLOC_AS_MALLOC", True),
        ("USE_PARTITION_COOKIE", False),
        ("USE_RAW_PTR_ASAN_UNOWNED_IMPL", False),
        ("USE_RAW_PTR_BACKUP_REF_IMPL", False),
        ("USE_RAW_PTR_HOOKABLE_IMPL", False),
    ]


def gn_value(value):
    if value is True:
        return "true"
    if value is False:
        return "false"
    return str(value)


def main(checkout):
    script = os.path.join(
        checkout, "src", "partition_alloc", "write_buildflag_header.py"
    )
    gen = os.path.dirname(os.path.abspath(__file__))
    for target_os, target_cpu in TARGETS:
        out_dir = os.path.join(gen, "%s-%s" % (target_os, target_cpu))
        os.makedirs(os.path.join(out_dir, "src", "partition_alloc"), exist_ok=True)
        with tempfile.NamedTemporaryFile("w", suffix=".rsp", delete=False) as rsp:
            rsp.write(
                " ".join(
                    ["--flags"]
                    + [
                        "%s=%s" % (k, gn_value(v))
                        for k, v in flags(target_os, target_cpu)
                    ]
                )
            )
        subprocess.check_call([
            sys.executable,
            script,
            "--output",
            "src/partition_alloc/buildflags.h",
            "--rulename",
            "//src/partition_alloc:buildflags",
            "--gen-dir",
            out_dir,
            "--definitions",
            rsp.name,
        ])
        os.unlink(rsp.name)
        os.makedirs(os.path.join(out_dir, "partition_alloc"), exist_ok=True)
        os.replace(
            os.path.join(out_dir, "src", "partition_alloc", "buildflags.h"),
            os.path.join(out_dir, "partition_alloc", "buildflags.h"),
        )
        os.removedirs(os.path.join(out_dir, "src", "partition_alloc"))


if __name__ == "__main__":
    main(sys.argv[1])

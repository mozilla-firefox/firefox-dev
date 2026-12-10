# Any copyright is dedicated to the Public Domain.
# http://creativecommons.org/publicdomain/zero/1.0/

import importlib.util
import json
import unittest
from pathlib import Path
from shutil import rmtree
from tempfile import mkdtemp
from unittest import mock

import buildconfig
import mozunit
from mozpack.manifests import InstallManifest

with mock.patch.object(
    buildconfig,
    "substs",
    {"BIN_SUFFIX": "", "DLL_PREFIX": "lib", "DLL_SUFFIX": ".so"},
):
    from mozbuild.action import test_archive

FILES = {
    "mochitest/runtests.py": "",
    "mochitest/tests/SimpleTest/SimpleTest.js": "",
    "mochitest/tests/dom/other/test_unrelated.html": "",
    "mochitest/tests/dom/shared/helper.js": "",
    "mochitest/tests/dom/shared/unused.js": "",
    "mochitest/tests/dom/perf/test_perf.html": "",
    "mochitest/tests/dom/perf/perftest.toml": (
        '[DEFAULT]\nsupport-files = ["!/dom/shared/helper.js"]\n\n["test_perf.html"]\n'
    ),
    "mochitest/browser/comp/perf/head.js": "",
    "mochitest/browser/comp/perf/browser_perf.js": "",
    "mochitest/browser/comp/perf/perftest.toml": (
        "[DEFAULT]\n"
        'support-files = ["head.js", "!/toolkit/shared/*.sys.mjs"]\n\n'
        '["browser_perf.js"]\n'
        'disabled = "Only runs as a perftest"\n'
    ),
    "mochitest/browser/toolkit/shared/a.sys.mjs": "",
    "mochitest/browser/toolkit/shared/b.sys.mjs": "",
    "mochitest/browser/toolkit/shared/c.js": "",
    "mochitest/browser/other/browser_unrelated.js": "",
}


class TestMochitestPerftestArchive(unittest.TestCase):
    def setUp(self):
        self.objdir = mkdtemp()
        for name, content in FILES.items():
            path = Path(self.objdir, "_tests", "testing", name)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
        patcher = mock.patch.object(test_archive.buildconfig, "topobjdir", self.objdir)
        patcher.start()
        self.addCleanup(patcher.stop)

    def tearDown(self):
        rmtree(self.objdir)

    def test_entry_patterns(self):
        entry = test_archive.mochitest_perftest_entry()
        roots = test_archive.MOCHITEST_TEST_ROOTS
        expected = {"mochitest/tests/dom/perf/**", "mochitest/browser/comp/perf/**"}
        expected.update(f"mochitest/{r}/dom/shared/helper.js" for r in roots)
        expected.update(f"mochitest/{r}/toolkit/shared/*.sys.mjs" for r in roots)
        self.assertEqual(entry["source"], self.objdir)
        self.assertEqual(entry["base"], "_tests/testing")
        self.assertEqual(set(entry["patterns"]), expected)

    def test_archive_contents(self):
        harness = [
            dict(e, source=self.objdir)
            for e in test_archive.ARCHIVE_FILES["mochitest-perftest"]
            if e.get("base") == "_tests/testing"
        ]
        with mock.patch.dict(
            test_archive.ARCHIVE_FILES, {"mochitest-perftest": harness}
        ), mock.patch.object(
            test_archive, "find_generated_harness_files", return_value=[]
        ):
            files = {p for p, _ in test_archive.find_files("mochitest-perftest")}
        self.assertEqual(
            files,
            {
                "mochitest/runtests.py",
                "mochitest/tests/SimpleTest/SimpleTest.js",
                "mochitest/tests/dom/shared/helper.js",
                "mochitest/tests/dom/perf/test_perf.html",
                "mochitest/tests/dom/perf/perftest.toml",
                "mochitest/browser/comp/perf/head.js",
                "mochitest/browser/comp/perf/browser_perf.js",
                "mochitest/browser/comp/perf/perftest.toml",
                "mochitest/browser/toolkit/shared/a.sys.mjs",
                "mochitest/browser/toolkit/shared/b.sys.mjs",
            },
        )


class TestCompiledTestArchive(unittest.TestCase):
    def test_partition(self):
        for bin_suffix, dll_prefix, dll_suffix in (
            ("", "lib", ".so"),
            (".exe", "", ".dll"),
            ("", "lib", ".dylib"),
        ):
            with self.subTest(platform=dll_suffix):
                self.check_partition(bin_suffix, dll_prefix, dll_suffix)

    def check_partition(self, bin_suffix, dll_prefix, dll_suffix):
        objdir = mkdtemp()
        self.addCleanup(rmtree, objdir)

        compiled = {
            f"bin/xpcshell{bin_suffix}": f"dist/bin/xpcshell{bin_suffix}",
            "bin/dmd.py": "dist/bin/dmd.py",
            f"bin/plugins/gmp-fake/1.0/{dll_prefix}fake{dll_suffix}": f"dist/bin/gmp-fake/1.0/{dll_prefix}fake{dll_suffix}",
            f"xpcshell/http3server/http3server{bin_suffix}": f"dist/bin/http3server{bin_suffix}",
            f"bin/http3server{bin_suffix}": f"dist/bin/http3server{bin_suffix}",
        }
        helpers = [
            f"xpcshell/toolkit/components/ctypes/tests/unit/{dll_prefix}jsctypes-test{dll_suffix}",
            f"xpcshell/modules/libmar/tests/unit/signmar{bin_suffix}",
            f"xpcshell/xpcom/tests/unit/TestArguments{bin_suffix}",
            f"xpcshell/toolkit/mozapps/update/tests/data/TestAUSHelper{bin_suffix}",
            f"xpcshell/toolkit/mozapps/update/tests/updater-xpcshell{bin_suffix}",
            "testing/mochitest/chrome/toolkit/components/ctypes/tests/chrome/"
            f"{dll_prefix}jsctypes-test{dll_suffix}",
        ]
        generated = [f"_tests/{p}" for p in helpers]
        helpers += [
            f"xpcshell/toolkit/mozapps/update/tests/data/updater{bin_suffix}",
            "testing/mochitest/browser/toolkit/mozapps/update/tests/browser/"
            f"updater{bin_suffix}",
        ]
        compiled_test_files = list(helpers)
        if dll_suffix == ".dylib":
            helpers.append(
                "xpcshell/toolkit/mozapps/update/tests/UpdateSettings-xpcshell"
            )
            compiled_test_files.append(helpers[-1])
            bundles = [
                "xpcshell/toolkit/mozapps/update/tests/data/updater.app",
                "testing/mochitest/browser/toolkit/mozapps/update/tests/browser/updater.app",
            ]
            helpers += [
                f"{bundles[0]}/Contents/MacOS/org.mozilla.updater",
                f"{bundles[1]}/Contents/Frameworks/UpdateSettings.framework/UpdateSettings",
            ]
            compiled_test_files += [f"{b}/**" for b in bundles]
        if dll_suffix == ".dll":
            compiled["mochitest/IA2Marshal.dll"] = "dist/bin/IA2Marshal.dll"
            compiled["mochitest/IA2Typelib.tlb"] = (
                "accessible/interfaces/ia2/IA2Typelib.tlb"
            )
        for relative in helpers:
            destination = relative.replace("xpcshell/", "xpcshell/tests/", 1)
            destination = destination.removeprefix("testing/")
            compiled[destination] = f"_tests/{relative}"
        compiled[f"updater-dep/updater-dep{bin_suffix}"] = (
            f"_tests/updater-dep/updater-dep{bin_suffix}"
        )
        generated.append(compiled[f"updater-dep/updater-dep{bin_suffix}"])
        compiled_test_files.append(f"updater-dep/updater-dep{bin_suffix}")
        Path(objdir, "compiled-test-files.json").write_text(
            json.dumps(compiled_test_files)
        )

        spec = importlib.util.spec_from_file_location(
            "test_archive_platform", test_archive.__file__
        )
        archive = importlib.util.module_from_spec(spec)
        substs = {
            "BIN_SUFFIX": bin_suffix,
            "DLL_PREFIX": dll_prefix,
            "DLL_SUFFIX": dll_suffix,
        }
        for patcher in (
            mock.patch.object(buildconfig, "topobjdir", objdir),
            mock.patch.object(buildconfig, "substs", substs),
        ):
            patcher.start()
            self.addCleanup(patcher.stop)
        spec.loader.exec_module(archive)
        source = {
            "mochitest/tests/layout/style/test/css_properties.js": "_tests/testing/mochitest/tests/layout/style/test/css_properties.js",
            "mochitest/browser/toolkit/mozapps/update/tests/browser/simple.mar": "_tests/testing/mochitest/browser/toolkit/mozapps/update/tests/browser/simple.mar",
            "xpcshell/tests/toolkit/mozapps/update/tests/data/complete.exe": "_tests/xpcshell/toolkit/mozapps/update/tests/data/complete.exe",
            "xpcshell/tests/security/fixture.dll": "_tests/xpcshell/security/fixture.dll",
            "bin/fix_stacks.py": "dist/bin/fix_stacks.py",
        }
        generated.append(source["mochitest/tests/layout/style/test/css_properties.js"])
        manifest = InstallManifest()
        for relative in generated:
            manifest.add_optional_exists(relative.removeprefix("_tests/"))
        manifest_path = Path(objdir, "_build_manifests/install/_tests")
        manifest_path.parent.mkdir(parents=True)
        manifest.write(str(manifest_path))
        for relative in [*compiled.values(), *source.values()]:
            path = Path(objdir, relative)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(relative)

        for name in ("common", "mochitest", "xpcshell"):
            archive.ARCHIVE_FILES[name] = [
                e for e in archive.ARCHIVE_FILES[name] if e["source"] == objdir
            ]
        before = {k: dict(v) for k, v in archive.OBJDIR_TEST_FILES.items()}
        result = {p for p, _ in archive.find_files("compiled")}
        self.assertEqual(result, set(compiled))
        source_result = set()
        for name in ("common", "mochitest", "xpcshell"):
            paths = {p for p, _ in archive.find_files(name)}
            self.assertFalse(paths & result, name)
            source_result.update(paths)
        self.assertTrue(set(source) <= source_result)
        self.assertEqual(archive.OBJDIR_TEST_FILES, before)
        self.assertEqual({p for p, _ in archive.find_files("compiled")}, result)


class TestTestPackagesManifest(unittest.TestCase):
    def test_shared_packages(self):
        spec = importlib.util.spec_from_file_location(
            "gen_test_packages_manifest",
            Path(buildconfig.topsrcdir, "build", "gen_test_packages_manifest.py"),
        )
        manifest = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(manifest)
        for compiled in ([], ["--compiled", "compiled.tar.zst"]):
            with self.subTest(compiled=compiled), mock.patch(
                "sys.argv",
                [
                    "gen_test_packages_manifest.py",
                    "--common",
                    "common.tar.zst",
                    "--jsshell",
                    "jsshell.zip",
                    "--dest-file",
                    "unused.json",
                    "--xpcshell",
                    "xpcshell.tar.zst",
                    *compiled,
                ],
            ):
                packages = manifest.generate_package_data(manifest.parse_args())
                shared = ["common.tar.zst"] + (["compiled.tar.zst"] if compiled else [])
                self.assertEqual(packages["xpcshell"], shared + ["xpcshell.tar.zst"])
                for harness, archives in packages.items():
                    self.assertEqual(archives[: len(shared)], shared, harness)
                    self.assertEqual(len(archives), len(set(archives)), harness)


if __name__ == "__main__":
    mozunit.main()

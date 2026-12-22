/* Any copyright is dedicated to the Public Domain.
   http://creativecommons.org/publicdomain/zero/1.0/ */

"use strict";

// Tests that crash reports are written when the paths of their files exceed
// MAX_PATH on Windows.

const MAX_PATH = 260;

add_task(async function test_crash_long_path() {
  // One directory only exceeds the limit with the file name appended.
  for (let lengths of [[230], [250, 200]]) {
    let dir = do_get_tempdir();
    let parentLength = dir.path.length + 1;
    dir.append("a".repeat(Math.max(1, lengths[0] - parentLength)));
    for (let length of lengths.slice(1)) {
      dir.append("b".repeat(length));
    }
    dir.create(Ci.nsIFile.DIRECTORY_TYPE, 0o700);
    let eventsDir = dir.clone();
    eventsDir.append("events");

    let find = suffix => {
      let files = Array.from(dir.directoryEntries, f => f.leafName);
      return files.find(name => name.endsWith(suffix));
    };

    let bin = Services.dirsvc.get("XREExeF", Ci.nsIFile);
    let process = Cc["@mozilla.org/process/util;1"].createInstance(
      Ci.nsIProcess
    );
    process.init(bin);
    let setup = `
      let dir = Cc["@mozilla.org/file/local;1"].createInstance(Ci.nsIFile);
      dir.initWithPath(${JSON.stringify(dir.path)});
      crashReporter.minidumpPath = dir;
      Services.env.set("CRASHES_EVENTS_DIR", ${JSON.stringify(eventsDir.path)});
      crashReporter.UpdateCrashEventsDir();
      if (crashReporter.minidumpPath.path != dir.path) {
        quit(0);
      }
      crashType = CrashTestUtils.CRASH_MOZ_CRASH;
    `;
    let args = [
      "-g",
      Services.dirsvc.get("GreD", Ci.nsIFile).path,
      "-f",
      do_get_file("crasher_subprocess_head.js").path,
      "-e",
      setup,
      "-f",
      do_get_file("crasher_subprocess_tail.js").path,
    ];
    try {
      process.run(true, args, args.length);
    } catch (e) {
      // The exit status is -1 after a crash.
    }
    Assert.notEqual(process.exitValue, 0, "The process crashed");

    Assert.ok(find(".dmp"), "The minidump is in the directory");
    let dump = dir.clone();
    dump.append(find(".dmp"));
    Assert.greater(dump.path.length, MAX_PATH);
    Assert.greater(dump.fileSize, 0);

    let extra = dir.clone();
    extra.append(find(".extra"));
    let annotations = await IOUtils.readJSON(extra.path);
    Assert.ok(checkUUID(annotations.CrashEventID));

    Assert.equal(Array.from(eventsDir.directoryEntries).length, 1);
    dir.remove(true);
  }
});

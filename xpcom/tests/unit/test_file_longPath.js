/* Any copyright is dedicated to the Public Domain.
   http://creativecommons.org/publicdomain/zero/1.0/ */

"use strict";

const MAX_PATH = 260;

const { FileUtils } = ChromeUtils.importESModule(
  "resource://gre/modules/FileUtils.sys.mjs"
);

function child(dir, ...names) {
  let file = dir.clone();
  for (let name of names) {
    file.append(name);
  }
  return file;
}

function makeDir(name) {
  let dir = child(do_get_profile(), name);
  dir.create(Ci.nsIFile.DIRECTORY_TYPE, 0o700);
  return dir;
}

function childNames(dir) {
  return Array.from(dir.directoryEntries, f => f.leafName).sort();
}

const LONG_NAME = "a".repeat(200);

// Creates a tree with a file after the long paths in enumeration order.
async function makeTree(name) {
  let root = makeDir(name);
  let deep = child(root, LONG_NAME, LONG_NAME, "file.txt");
  Assert.greater(deep.path.length, MAX_PATH);
  deep.create(Ci.nsIFile.NORMAL_FILE_TYPE, 0o600);
  await IOUtils.writeUTF8(deep.path, "deep");
  await IOUtils.writeUTF8(child(root, "zzz.txt").path, "last");
  return root;
}

async function checkTree(root) {
  Assert.deepEqual(childNames(root), [LONG_NAME, "zzz.txt"]);
  let deep = child(root, LONG_NAME, LONG_NAME, "file.txt");
  Assert.ok(deep.exists());
  Assert.equal(await IOUtils.readUTF8(deep.path), "deep");
  Assert.equal(await IOUtils.readUTF8(child(root, "zzz.txt").path), "last");
}

add_task(async function test_attributes() {
  let root = await makeTree("attributes");
  let file = child(root, LONG_NAME, LONG_NAME, "file.txt");

  Assert.ok(!file.path.startsWith("\\\\?\\"), "The path has no prefix");
  Assert.ok(file.isFile());
  Assert.ok(file.parent.isDirectory());
  Assert.ok(file.isWritable());
  Assert.equal(file.fileSize, 4);
  Assert.greater(file.diskSpaceAvailable, 0);
  Assert.ok(file.equals(new FileUtils.File(file.path.toUpperCase())));
  Assert.ok(root.contains(file));

  let time = Date.now() - 86400000;
  file.lastModifiedTime = time;
  Assert.less(Math.abs(file.lastModifiedTime - time), 2500);

  file.permissions = 0o400;
  Assert.ok(!file.isWritable());
  file.permissions = 0o600;
  Assert.ok(file.isWritable());

  file.QueryInterface(Ci.nsILocalFileWin);
  file.readOnly = true;
  Assert.ok(file.readOnly);
  file.readOnly = false;

  root.remove(true);
  Assert.ok(!root.exists());
});

add_task(async function test_copy() {
  let root = await makeTree("copy");
  let dest = makeDir("copyDest");

  root.copyTo(dest, "copied");
  await checkTree(child(dest, "copied"));
  await checkTree(root);

  dest.remove(true);
  root.remove(true);
});

add_task(async function test_move() {
  let root = await makeTree("move");
  let dest = makeDir("moveDest");

  root.clone().moveTo(dest, "moved");
  Assert.ok(!root.exists());
  await checkTree(child(dest, "moved"));

  let file = child(dest, "moved", LONG_NAME, LONG_NAME, "file.txt");
  file.renameTo(null, "renamed.txt");
  Assert.deepEqual(childNames(child(dest, "moved", LONG_NAME, LONG_NAME)), [
    "renamed.txt",
  ]);

  dest.remove(true);
});

add_task(function test_createUnique() {
  let root = makeDir("unique");

  // Paths are kept usable by other applications if possible.
  let file = child(root, "b".repeat(250) + ".txt");
  file.createUnique(Ci.nsIFile.NORMAL_FILE_TYPE, 0o600);
  Assert.less(file.path.length, MAX_PATH);
  Assert.ok(file.exists());

  let dir = child(root, LONG_NAME, LONG_NAME);
  for (let expected of ["file.txt", "file-1.txt"]) {
    file = child(dir, "file.txt");
    file.createUnique(Ci.nsIFile.NORMAL_FILE_TYPE, 0o600);
    Assert.equal(file.leafName, expected);
    Assert.ok(file.exists());
  }

  root.remove(true);
});

add_task(function test_specialPaths() {
  let root = new FileUtils.File("C:\\");
  let path = `C:\\${LONG_NAME}\\..\\${LONG_NAME}\\..\\$MFT`;
  Assert.greater(path.length, MAX_PATH);
  Assert.throws(
    () => root.initWithPath(path),
    /NS_ERROR_FILE_UNRECOGNIZED_PATH/,
    "Special files are blocked in long paths"
  );
});

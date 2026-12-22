/* Any copyright is dedicated to the Public Domain.
   http://creativecommons.org/publicdomain/zero/1.0/ */

"use strict";

// Tests that databases can be used when their path exceeds MAX_PATH on Windows.

const MAX_PATH = 260;

function getLongDir() {
  let dir = do_get_profile();
  dir.append("a".repeat(200));
  dir.append("b".repeat(200));
  if (!dir.exists()) {
    dir.create(Ci.nsIFile.DIRECTORY_TYPE, 0o700);
  }
  return dir;
}

function getLongFile(name) {
  let file = getLongDir();
  file.append(name);
  Assert.greater(file.path.length, MAX_PATH);
  return file;
}

function readValue(conn, table) {
  let stmt = conn.createStatement(`SELECT value FROM ${table}`);
  try {
    Assert.ok(stmt.executeStep());
    return stmt.row.value;
  } finally {
    stmt.finalize();
  }
}

function populate(conn, value) {
  conn.executeSimpleSQL("CREATE TABLE test (value INTEGER)");
  conn.executeSimpleSQL(`INSERT INTO test VALUES (${value})`);
}

add_task(function test_journal_modes() {
  for (let mode of ["delete", "wal"]) {
    let file = getLongFile(`${mode}.sqlite`);
    let conn = Services.storage.openUnsharedDatabase(file);
    let stmt = conn.createStatement(`PRAGMA journal_mode = ${mode}`);
    Assert.ok(stmt.executeStep());
    Assert.equal(stmt.getString(0), mode);
    stmt.finalize();
    populate(conn, 1);
    if (mode == "wal") {
      Assert.ok(getLongFile("wal.sqlite-wal").exists());
    }
    conn.close();
    Assert.ok(file.exists());

    conn = Services.storage.openUnsharedDatabase(file);
    Assert.equal(readValue(conn, "test"), 1);
    conn.close();
  }
});

add_task(function test_file_url() {
  let url = Services.io
    .newFileURI(getLongFile("url.sqlite"))
    .QueryInterface(Ci.nsIFileURL);
  let conn = Services.storage.openDatabaseWithFileURL(url);
  populate(conn, 2);
  conn.close();
  Assert.ok(getLongFile("url.sqlite").exists());
});

add_task(function test_attach() {
  let attached = getLongFile("attached.sqlite");
  let conn = Services.storage.openUnsharedDatabase(attached);
  populate(conn, 3);
  conn.close();

  conn = Services.storage.openUnsharedDatabase(getLongFile("main.sqlite"));
  let stmt = conn.createStatement("ATTACH DATABASE :path AS other");
  stmt.params.path = attached.path;
  stmt.execute();
  stmt.finalize();
  Assert.equal(readValue(conn, "other.test"), 3);
  conn.close();
});

add_task(async function test_backup() {
  let conn = await openAsyncDatabase(getLongFile("source.sqlite"));
  await executeSimpleSQLAsync(conn, "CREATE TABLE test (value INTEGER)");
  await executeSimpleSQLAsync(conn, "INSERT INTO test VALUES (4)");

  let backup = getLongFile("backup.sqlite");
  await new Promise((resolve, reject) => {
    conn.backupToFileAsync(backup, status => {
      if (Components.isSuccessCode(status)) {
        resolve();
      } else {
        reject(new Error(`Backup failed: ${status}`));
      }
    });
  });
  await asyncClose(conn);

  let copy = Services.storage.openUnsharedDatabase(backup);
  Assert.equal(readValue(copy, "test"), 4);
  copy.close();
});

// SQLite would truncate these paths if they reached it.
add_task(function test_path_too_long_for_sqlite() {
  let file = getLongDir();
  for (let i = 0; i < 4; i++) {
    file.append("c".repeat(200));
  }
  file.create(Ci.nsIFile.DIRECTORY_TYPE, 0o700);
  file.append("test.sqlite");
  Assert.throws(
    () => Services.storage.openUnsharedDatabase(file),
    /NS_ERROR_/,
    "Opening should fail"
  );
  Assert.deepEqual(Array.from(file.parent.directoryEntries), []);
});

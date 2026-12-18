/* Any copyright is dedicated to the Public Domain.
 * http://creativecommons.org/publicdomain/zero/1.0/ */

/**
 * Tests downloads whose target file was already written by some other component.
 */

"use strict";

const TEST_SOURCE_URL = "https://example.com/document.html";
const TEST_DATA = "Some PDF data";

async function createExternalDownload() {
  let { path } = getTempFile(TEST_TARGET_FILE_NAME);
  await IOUtils.writeUTF8(path, TEST_DATA);
  let download = await Downloads.createDownload({
    source: TEST_SOURCE_URL,
    target: path,
    saver: { type: "external" },
  });
  return { download, path };
}

function assertSucceeded(download) {
  Assert.ok(download.stopped, "Download should be stopped");
  Assert.ok(download.succeeded, "Download should have succeeded");
  Assert.ok(!download.canceled, "Download should not be canceled");
  Assert.ok(!download.error, "Download should not have an error");
  Assert.equal(download.progress, 100);
}

add_task(async function test_external_success() {
  let { download, path } = await createExternalDownload();
  await download.start();

  assertSucceeded(download);
  Assert.ok(download.target.exists, "Target should exist");
  Assert.equal(download.target.size, TEST_DATA.length);
  Assert.equal(await IOUtils.readUTF8(path), TEST_DATA);
});

add_task(async function test_external_same_source_and_target() {
  let { path } = getTempFile(TEST_TARGET_FILE_NAME);
  await IOUtils.writeUTF8(path, TEST_DATA);
  let download = await Downloads.createDownload({
    source: PathUtils.toFileURI(path),
    target: path,
    saver: { type: "external" },
  });
  Assert.ok(download.downloadingToSameFile(), "Source and target should match");
  await download.start();

  assertSucceeded(download);
  Assert.equal(await IOUtils.readUTF8(path), TEST_DATA);
});

add_task(async function test_external_cancel_after_success() {
  let { download, path } = await createExternalDownload();
  await download.start();
  await download.cancel();

  assertSucceeded(download);
  Assert.equal(await IOUtils.readUTF8(path), TEST_DATA);
});

add_task(async function test_external_cancel_and_restart() {
  let { download, path } = await createExternalDownload();
  let started = download.start();
  let canceled = download.cancel();
  await Assert.rejects(started, ex => ex instanceof Downloads.Error);
  await canceled;

  Assert.ok(download.stopped, "Download should be stopped");
  Assert.ok(download.canceled, "Download should be canceled");
  Assert.ok(!download.succeeded, "Download should not have succeeded");
  Assert.equal(
    await IOUtils.readUTF8(path),
    TEST_DATA,
    "Target file should not be removed"
  );

  await download.start();
  assertSucceeded(download);
  Assert.ok(download.target.exists, "Target should exist");
});

add_task(async function test_external_serialization() {
  let { download, path } = await createExternalDownload();
  await download.start();
  let serializable = download.toSerializable();
  Assert.equal(serializable.saver, "external");

  let restored = await Downloads.createDownload(
    JSON.parse(JSON.stringify(serializable))
  );
  Assert.ok(restored.saver.isExternal, "Restored download should be external");
  Assert.ok(restored.succeeded, "Restored download should have succeeded");
  Assert.equal(restored.source.url, TEST_SOURCE_URL);
  Assert.equal(restored.target.path, path);

  await restored.refresh();
  Assert.ok(restored.target.exists, "Target should exist");
  Assert.equal(restored.target.size, TEST_DATA.length);
});

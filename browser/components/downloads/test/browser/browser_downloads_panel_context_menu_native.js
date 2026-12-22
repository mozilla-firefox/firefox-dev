/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

add_setup(async function () {
  await task_resetState();
  await setDownloadDir();
});

add_task(async function test_context_menu_keeps_panel_open_and_copies_link() {
  await task_addDownloads([{ state: DownloadsCommon.DOWNLOAD_FINISHED }]);
  await task_openPanel();

  let listBox = document.getElementById("downloadsListBox");
  await TestUtils.waitForCondition(() => listBox.childElementCount == 1);
  let itemTarget = listBox.querySelector("richlistitem .downloadMainArea");

  let contextMenu = await openContextMenu(itemTarget);
  is(DownloadsPanel.panel.state, "open", "Panel stays open with context menu");

  let item = contextMenu.querySelector('[command="downloadsCmd_copyLocation"]');
  ok(BrowserTestUtils.isVisible(item), "Copy Download Link is visible");

  await SimpleTest.promiseClipboardChange(
    "https://www.example.com/test-download.txt",
    () => contextMenu.activateItem(item)
  );
  ok(true, "Download link was copied to the clipboard");

  let hiddenPromise = BrowserTestUtils.waitForEvent(
    DownloadsPanel.panel,
    "popuphidden"
  );
  DownloadsPanel.hidePanel();
  await hiddenPromise;
  await task_resetState();
});

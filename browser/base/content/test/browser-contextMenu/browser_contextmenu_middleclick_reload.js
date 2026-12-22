/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

add_task(async function test_middle_click_reload_opens_one_tab() {
  const URL = "https://example.com/";
  await BrowserTestUtils.withNewTab(URL, async browser => {
    let originalTab = gBrowser.selectedTab;
    let tabCount = gBrowser.tabs.length;

    let contextMenu = document.getElementById("contentAreaContextMenu");
    let shownPromise = BrowserTestUtils.waitForPopupEvent(contextMenu, "shown");
    await BrowserTestUtils.synthesizeMouse(
      "body",
      5,
      5,
      { type: "contextmenu", button: 2 },
      browser
    );
    await shownPromise;
    ok(
      BrowserTestUtils.isVisible(document.getElementById("context-reload")),
      "Reload is visible"
    );

    let newTabPromise = BrowserTestUtils.waitForNewTab(gBrowser, URL, true);
    let hiddenPromise = BrowserTestUtils.waitForPopupEvent(
      contextMenu,
      "hidden"
    );
    contextMenu.activateItem(document.getElementById("context-reload"), {
      button: 1,
    });
    let newTab = await newTabPromise;
    await hiddenPromise;

    is(gBrowser.tabs.length, tabCount + 1, "Exactly one new tab opened");
    ok(originalTab.linkedBrowser, "Original tab still exists");
    is(newTab.linkedBrowser.currentURI.spec, URL, "New tab has the same URL");
    BrowserTestUtils.removeTab(newTab);
  });
});

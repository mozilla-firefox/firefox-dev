/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

add_task(async function test_removeFromToolbar() {
  registerCleanupFunction(() => CustomizableUI.reset());
  CustomizableUI.addWidgetToArea("home-button", "nav-bar");
  is(
    CustomizableUI.getPlacementOfWidget("home-button")?.area,
    "nav-bar",
    "Home button is in the nav bar"
  );

  let contextMenu = document.getElementById("toolbar-context-menu");
  let shownPromise = popupShown(contextMenu);
  EventUtils.synthesizeMouseAtCenter(document.getElementById("home-button"), {
    type: "contextmenu",
    button: 2,
  });
  await shownPromise;

  let item = contextMenu.querySelector(".customize-context-removeFromToolbar");
  ok(BrowserTestUtils.isVisible(item), "Remove from Toolbar is visible");
  ok(!item.disabled, "Remove from Toolbar is enabled");
  let hiddenPromise = popupHidden(contextMenu);
  contextMenu.activateItem(item);
  await hiddenPromise;

  await TestUtils.waitForCondition(
    () => !CustomizableUI.getPlacementOfWidget("home-button"),
    "Waiting for the home button to be removed"
  );
  ok(
    !document
      .getElementById("nav-bar")
      .contains(document.getElementById("home-button")),
    "Home button is no longer in the nav bar"
  );
  CustomizableUI.reset();
});

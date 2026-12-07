/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

Services.scriptloader.loadSubScript(
  "chrome://mochitests/content/browser/accessible/tests/browser/shared-head.js",
  this
);
loadScripts(
  { name: "common.js", dir: MOCHITESTS_DIR },
  { name: "events.js", dir: MOCHITESTS_DIR }
);

// Metrics a document reports to Glean when its accessibility tree shuts down.
const DOC_METRICS = [
  "perfDoInitialUpdate",
  "perfProcessQueuedCacheUpdate",
  "perfSendCache",
  "perfRecvCache",
  "perfWillRefresh",
  "perfContentRemovedNode",
  "perfContentRemovedAcc",
  "perfPruneOrInsertSubtree",
  "perfShowEvent",
  "perfProcessShowEvent",
  "perfCoalesceMutationEvents",
  "perfProcessHideEvent",
  "perfCoalesceEvents",
  "perfShutdownChildrenInSubtree",
  "perfPlatformShowHideEvent",
];

const MARKUP = `<p id="p">hello</p>
  <div id="check" role="checkbox" aria-checked="false">check</div>
`;

/**
 * A document reports its timings when its accessibility tree shuts down, which
 * happens here when the browser navigates away.
 */
addAccessibleTask(MARKUP, async function (browser) {
  // Service init runs before this task starts, so it is not tested here.
  Services.fog.testResetFOG();

  info("Mutating the tree");
  const shown = waitForEvent(EVENT_SHOW, "added");
  await SpecialPowers.spawn(browser, [], () => {
    const button = content.document.createElement("button");
    button.id = "added";
    button.textContent = "added";
    content.document.body.append(button);
  });
  const { accessible } = await shown;
  const hidden = waitForEvent(EVENT_HIDE, accessible);
  await SpecialPowers.spawn(browser, [], () => {
    content.document.getElementById("added").remove();
  });
  await hidden;

  info("Coalescing state changes");
  // CoalesceEvents is only timed when the queue holds an event to coalesce.
  await SpecialPowers.spawn(browser, [], () => {
    const check = content.document.getElementById("check");
    check.setAttribute("aria-checked", "true");
    check.setAttribute("aria-checked", "false");
  });

  // Other documents can report at any time, so compare sample counts.
  const counts = async () => {
    await Services.fog.testFlushAllChildren();
    return DOC_METRICS.map(m => Glean.a11y[m].testGetValue()?.count ?? 0);
  };
  const before = await counts();

  const loaded = waitForEvent(EVENT_DOCUMENT_LOAD_COMPLETE);
  BrowserTestUtils.startLoadingURIString(browser, "data:text/html,<p>next</p>");
  await loaded;

  // The submission runs from an idle task, which may wait up to 5 seconds.
  await TestUtils.waitForCondition(
    async () => (await counts()).every((count, i) => count > before[i]),
    "Every metric gets a sample when the document shuts down",
    500,
    40
  );
});

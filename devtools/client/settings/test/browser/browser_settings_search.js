/* Any copyright is dedicated to the Public Domain.
 * http://creativecommons.org/publicdomain/zero/1.0/ */

"use strict";

const { LocalModeMappings } = ChromeUtils.importESModule(
  "resource://devtools/client/framework/LocalModeMappings.sys.mjs"
);
const { LOCAL_MODE_MAPPINGS_PREF_PREFIX } = LocalModeMappings;
const TEST_WEBEXT_PREF = "devtools.webextensions.fakeExtId.enabled";

add_task(test_search);
add_task(test_search_new_settings);

async function test_search() {
  const mappingPrefix = LOCAL_MODE_MAPPINGS_PREF_PREFIX + "0.";
  await pushPref(mappingPrefix + "origin", "searchable.localhost");
  await pushPref(mappingPrefix + "path", PathUtils.tempDir);
  await pushPref(mappingPrefix + "disabled", false);
  const { root } = await openSettings();
  const searchElement = root.shadowRoot.querySelector(
    "devtools-settings-search"
  );
  const shownIds = selector =>
    [...root.shadowRoot.querySelectorAll(selector)]
      .filter(element => element.checkVisibility())
      .map(element => element.id);
  const shownSettings = () => shownIds("moz-fieldset [id]");
  const shownSections = () => shownIds("moz-fieldset");
  const isMessageShown = () =>
    Boolean(searchElement.shadowRoot.querySelector("#no-results"));

  search(root, "browser styles");
  Assert.deepEqual(
    shownSettings(),
    ["settings-inspector-user-agent-styles"],
    "Only the setting whose label matches is shown"
  );
  Assert.deepEqual(
    shownSections(),
    ["settings-inspector"],
    "Only the section of the matching setting is shown"
  );

  search(root, "comment nodes");
  Assert.deepEqual(
    shownSettings(),
    ["settings-inspector-show-comments"],
    "Only the setting whose tooltip matches is shown"
  );

  const buttonSettingIds = [
    ...root.shadowRoot.querySelectorAll("#settings-toolbox-buttons [id]"),
  ].map(item => item.id);
  search(root, "toolbox buttons");
  Assert.deepEqual(
    shownSettings(),
    buttonSettingIds,
    "A matching section heading shows all of its settings and nothing else"
  );

  search(root, "dark");
  Assert.deepEqual(
    shownSettings(),
    ["settings-theme"],
    "Only the custom element whose text matches is shown"
  );

  search(root, "searchable.localhost");
  Assert.deepEqual(
    shownSettings(),
    ["settings-local-mode-mappings"],
    "Only the setting whose input value matches is shown"
  );

  search(root, "no setting has this text");
  await searchElement.updateComplete;
  ok(isMessageShown(), "No matches shows a message");
  Assert.deepEqual(shownSections(), [], "No matches hides every section");

  search(root, "");
  await searchElement.updateComplete;
  ok(!isMessageShown(), "Clearing the search hides the message");
  const settingIds = [
    ...root.shadowRoot.querySelectorAll("moz-fieldset [id]"),
  ].map(item => item.id);
  Assert.deepEqual(
    shownSettings(),
    settingIds,
    "Clearing the search shows every setting"
  );

  await closeTabAndToolbox();
}

async function test_search_new_settings() {
  await pushPref(TEST_WEBEXT_PREF, true);
  const { toolbox, root } = await openSettings();

  search(root, "browser styles");
  toolbox.registerWebExtension("fakeUUID", {
    name: "Fake WebExtension",
    pref: TEST_WEBEXT_PREF,
  });
  const webext = await waitFor(() =>
    root.shadowRoot.querySelector("#settings-webext-fakeUUID")
  );
  ok(!webext.checkVisibility(), "A setting added during a search is hidden");

  await closeTabAndToolbox();
}

/**
 * Replace the search box's text by typing, as a user would.
 *
 * @param {DevToolsSettings} root The settings panel's root element
 * @param {string} query The text to type
 */
function search(root, query) {
  const input = root.shadowRoot
    .querySelector("devtools-settings-search")
    .shadowRoot.querySelector("#search");
  input.focus();
  input.inputEl.select();
  if (query) {
    EventUtils.sendString(query, root.ownerGlobal);
  } else {
    EventUtils.synthesizeKey("KEY_Backspace", {}, root.ownerGlobal);
  }
}

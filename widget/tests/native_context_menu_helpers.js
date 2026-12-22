/* Any copyright is dedicated to the Public Domain.
   http://creativecommons.org/publicdomain/zero/1.0/ */

"use strict";

/* exported XUL_NS, createXULElement, waitForEvent, openNativeContextMenu,
   closeNativeMenu, activateNativeMenuItem, openNativeSubmenu, recordEvents,
   nativeInfo, assertThrows, waitForNextTask */

const XUL_NS = "http://www.mozilla.org/keymaster/gatekeeper/there.is.only.xul";

function createXULElement(aTagName, aAttributes = {}) {
  const element = document.createElementNS(XUL_NS, aTagName);
  for (const [name, value] of Object.entries(aAttributes)) {
    element.setAttribute(name, value);
  }
  return element;
}

// Resolves on the next aType event whose target is aTarget itself, ignoring
// events that bubble up from submenus.
function waitForEvent(aTarget, aType) {
  return new Promise(resolve => {
    aTarget.addEventListener(aType, function listener(e) {
      if (e.target == aTarget) {
        aTarget.removeEventListener(aType, listener);
        resolve(e);
      }
    });
  });
}

// The popup manager updates the state of a native menu right after its
// popuphidden event, so wait for the current task to finish.
function waitForNextTask() {
  return new Promise(resolve => setTimeout(resolve, 0));
}

async function openNativeContextMenu(aPopup, aX = 100, aY = 100) {
  const shown = waitForEvent(aPopup, "popupshown");
  aPopup.openPopupAtScreen(aX, aY, true);
  await shown;
  is(aPopup.state, "open", `${aPopup.id} is open`);
}

async function closeNativeMenu(aPopup) {
  const hidden = waitForEvent(aPopup, "popuphidden");
  aPopup.hidePopup();
  await hidden;
  await waitForNextTask();
  is(aPopup.state, "closed", `${aPopup.id} is closed`);
}

// Activates aItem in the open native menu aRootPopup and resolves once the root
// menu has fired popuphidden.
async function activateNativeMenuItem(aRootPopup, aItem, aOptions) {
  const hidden = waitForEvent(aRootPopup, "popuphidden");
  aItem.closest("menupopup").activateItem(aItem, aOptions);
  await hidden;
  await waitForNextTask();
  is(aRootPopup.state, "closed", `${aRootPopup.id} is closed`);
}

async function openNativeSubmenu(aMenu) {
  const shown = waitForEvent(aMenu.menupopup, "popupshown");
  aMenu.openMenu(true);
  await shown;
  return aMenu.menupopup;
}

// Records popup and command events below aRoot. Each entry is
// "<type> <id of the event target>". The popup's state is recorded with the
// popupshowing and popupshown events.
function recordEvents(aRoot) {
  const log = [];
  const types = [
    "popupshowing",
    "popupshown",
    "popuphiding",
    "popuphidden",
    "command",
  ];
  const listener = e => {
    let entry = `${e.type} ${e.target.id}`;
    if (e.type == "popupshowing" || e.type == "popupshown") {
      entry += ` (${e.target.state})`;
    }
    log.push(entry);
  };
  for (const type of types) {
    aRoot.addEventListener(type, listener, true);
  }
  log.stop = () => {
    for (const type of types) {
      aRoot.removeEventListener(type, listener, true);
    }
  };
  return log;
}

function nativeInfo(aElement) {
  return window.windowUtils.getOpenNativeMenuItemInfo(aElement);
}

function assertThrows(aFunc, aPattern, aMessage) {
  let error = null;
  try {
    aFunc();
  } catch (e) {
    error = e;
  }
  ok(error, `${aMessage}: throws`);
  if (error) {
    ok(aPattern.test(String(error)), `${aMessage}: ${error}`);
  }
}

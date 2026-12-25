/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this file,
 * You can obtain one at http://mozilla.org/MPL/2.0/.
 */

interface nsIController;

[ChromeOnly, Exposed=Window]
interface WindowRoot : EventTarget {
  [BinaryName="innerWindow"]
  readonly attribute Window? window;

  // The focused element and window in this window or any of its in-process
  // descendants.
  readonly attribute Element? focusedElement;
  readonly attribute WindowProxy? focusedWindow;

  // Moves focus forward (relative to subtree if provided).
  [Throws]
  undefined advanceFocus(optional Element? subtree = null);
  [Throws]
  undefined rewindFocus();

  [Throws]
  nsIController? getControllerForCommand(UTF8String command);

  [Throws]
  undefined addCommandUpdater(Element updater, DOMString events);
  undefined removeCommandUpdater(Element updater);

  // While locked, command updates are batched until unlocked.
  undefined lockCommandUpdates();
  undefined unlockCommandUpdates();
};

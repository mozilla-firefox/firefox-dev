/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

// This is loaded into chrome windows with the subscript loader. Wrap in
// a block to prevent accidentally leaking globals onto `window`.
{
  class MozCommandSet extends MozXULElement {
    connectedCallback() {
      if (this.getAttribute("commandupdater") === "true") {
        const events = this.getAttribute("events") || "*";
        const targets = this.getAttribute("targets") || "*";
        document.commandDispatcher.addCommandUpdater(this, events, targets);
      }
    }

    disconnectedCallback() {
      if (this.getAttribute("commandupdater") === "true") {
        document.commandDispatcher.removeCommandUpdater(this);
      }
    }
  }

  customElements.define("commandset", MozCommandSet);

  // Forwards state from the <command> element to the elements that point to it
  // via their command attribute (see MozElements.CommandUserMixin).
  //
  // FIXME(emilio, bug 2109529): <menuitem> has bespoke code to do this on menu
  // open.
  class MozCommand extends MozXULElement {
    static get observedAttributes() {
      return ["checked", "disabled", "hidden"];
    }

    #users = new Set();

    userAttached(element) {
      this.#users.add(element);
      for (let name of MozCommand.observedAttributes) {
        let value = this.getAttribute(name);
        if (value !== null) {
          element.setAttribute(name, value);
        }
      }
    }

    userDetached(element) {
      this.#users.delete(element);
    }

    attributeChangedCallback(name, oldValue, newValue) {
      if (oldValue === newValue) {
        return;
      }
      for (let element of this.#users) {
        if (newValue === null) {
          element.removeAttribute(name);
        } else {
          element.setAttribute(name, newValue);
        }
      }
    }
  }

  customElements.define("command", MozCommand);
}

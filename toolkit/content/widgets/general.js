/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

// This is loaded into chrome windows with the subscript loader. Wrap in
// a block to prevent accidentally leaking globals onto `window`.
{
  class MozCommandSet extends MozXULElement {
    #root = null;

    #unregister = () => {
      this.#root?.removeCommandUpdater(this);
      this.#root = null;
      window.removeEventListener("unload", this.#unregister);
    };

    connectedCallback() {
      if (this.getAttribute("commandupdater") === "true") {
        const events = this.getAttribute("events") || "*";
        // The root can outlive this document, and it holds a strong reference
        // to us.
        this.#root = window.windowRoot;
        this.#root.addCommandUpdater(this, events);
        window.addEventListener("unload", this.#unregister);
      }
    }

    disconnectedCallback() {
      this.#unregister();
    }
  }

  customElements.define("commandset", MozCommandSet);
}

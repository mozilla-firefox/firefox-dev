/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

/// <reference path="./devtools-settings-search.tagmap.d.ts" />

import { html, nothing } from "chrome://global/content/vendor/lit.all.mjs";
import { MozLitElement } from "chrome://global/content/lit-utils.mjs";
import { MozInputSearch } from "chrome://global/content/elements/moz-input-search.mjs";

/** @import { PropertyDeclarations } from "chrome://global/content/vendor/lit.all.mjs" */

/** Filters the settings sections inside its `target`. */
export class DevToolsSettingsSearch extends MozLitElement {
  /** @satisfies {PropertyDeclarations} */
  static properties = {
    target: { type: String },
    _hasResults: { type: Boolean, state: true },
  };

  #query = "";

  constructor() {
    super();
    this.target = "";
    this._hasResults = true;
  }

  /** @param {Event} event */
  #searchInput(event) {
    if (!(event.currentTarget instanceof MozInputSearch)) {
      return;
    }
    this.#query = event.currentTarget.value.trim().toLocaleLowerCase();
    this.#applySearch();
  }

  #applySearch() {
    const root = this.getRootNode();
    if (!ShadowRoot.isInstance(root) && !Document.isInstance(root)) {
      return;
    }
    const container = root.getElementById(this.target);
    if (!container) {
      return;
    }
    container.toggleAttribute("data-search-active", Boolean(this.#query));
    const sections = container.querySelectorAll("moz-fieldset");
    let anySectionShown = false;
    for (const section of sections) {
      const sectionMatches = this.#matches(section.getAttribute("label"));
      let sectionShown = sectionMatches;
      for (const item of section.children) {
        const itemShown =
          sectionMatches ||
          getSearchText(item).some(text => this.#matches(text));
        item.toggleAttribute("data-search-shown", itemShown);
        sectionShown ||= itemShown;
      }
      section.toggleAttribute("data-search-shown", sectionShown);
      anySectionShown ||= sectionShown;
    }
    this._hasResults = anySectionShown;
  }

  /** @param {string | null} text */
  #matches(text) {
    if (!this.#query) {
      return true;
    }
    if (!text) {
      return false;
    }
    return text.toLocaleLowerCase().includes(this.#query);
  }

  render() {
    return html`
      <moz-input-search
        id="search"
        data-l10n-id="devtools-settings-search"
        @input=${this.#searchInput}
      ></moz-input-search>
      ${this._hasResults
        ? nothing
        : html`<p
            id="no-results"
            role="status"
            data-l10n-id="devtools-settings-search-no-results"
          ></p>`}
    `;
  }
}

/**
 * Collects the text, tooltips and input values of an element and its
 * descendants, including inside shadow roots.
 *
 * @param {Element} element
 * @returns {Generator<string>}
 * @yields {string}
 */
function* getSearchText(element) {
  const title = element.getAttribute("title");
  if (title) {
    yield title;
  }
  if (HTMLInputElement.isInstance(element) && element.type != "checkbox") {
    yield element.value;
  }
  const children = Iterator.concat(
    element.childNodes,
    element.shadowRoot?.childNodes ?? []
  );
  for (const child of children) {
    if (Text.isInstance(child)) {
      yield child.data;
    } else if (Element.isInstance(child)) {
      yield* getSearchText(child);
    }
  }
}

customElements.define("devtools-settings-search", DevToolsSettingsSearch);

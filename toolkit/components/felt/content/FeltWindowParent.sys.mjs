/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

const lazy = {};

ChromeUtils.defineESModuleGetters(lazy, {
  ConsoleClient:
    "moz-src:///toolkit/components/enterprise/modules/ConsoleClient.sys.mjs",
  createEnterpriseLogger:
    "moz-src:///toolkit/components/enterprise/modules/EnterpriseCommon.sys.mjs",
});

ChromeUtils.defineLazyGetter(lazy, "log", () => {
  return lazy.createEnterpriseLogger("FeltWindowParent");
});

const FELT_WINDOW_URI = "chrome://felt/content/felt.xhtml";
const SSO_BROWSER_ID = "browser";

/**
 * Parent-side actor for the SSO callback page.
 *
 * Receives the one-time token from FeltWindowChild, checks the sender and
 * forwards it to FeltProcess.
 *
 * Also needed by the webProgress fallback in window.js: getActor() fails
 * without a registered parent class.
 */
export class FeltWindowParent extends JSWindowActorParent {
  async receiveMessage(message) {
    if (message.name !== "FeltChild:StartFirefox") {
      return;
    }

    const embedder = this.browsingContext.top.embedderElement;
    if (!(await this.#isFromConsoleInFeltBrowser(embedder))) {
      return;
    }

    // Only forward what login needs, content must not set isUnlock.
    const { one_time_token, user_id, email, posture } = message.data ?? {};
    if (typeof one_time_token !== "string" || !one_time_token) {
      lazy.log.error(
        "Rejecting FeltChild:StartFirefox: missing one-time token"
      );
      return;
    }

    const processActor =
      this.browsingContext.top.embedderWindowGlobal.domProcess.getActor(
        "FeltProcess"
      );
    await processActor.receiveMessage({
      name: "FeltChild:StartFirefox",
      data: { one_time_token, user_id, email, posture },
    });
  }

  /**
   * Check the sender is the console, loaded in the Felt SSO browser.
   * Use the principal and not the document URI: the content process can lie
   * about the URI.
   *
   * @param {Element|null} embedder
   * @returns {Promise<boolean>}
   */
  async #isFromConsoleInFeltBrowser(embedder) {
    // Drop the query string, see Felt._openFeltWindow()
    const feltWindowURI = embedder?.ownerDocument?.documentURI.split(/[?#]/)[0];
    if (embedder?.id !== SSO_BROWSER_ID || feltWindowURI !== FELT_WINDOW_URI) {
      lazy.log.error(
        "Rejecting FeltChild:StartFirefox: not from the Felt SSO browser"
      );
      return false;
    }

    const principal = this.manager.documentPrincipal;
    let consoleURI;
    try {
      consoleURI = Services.io.newURI(
        (await lazy.ConsoleClient.consoleBaseURI).href
      );
    } catch (e) {
      lazy.log.error(`Rejecting FeltChild:StartFirefox: no console URI: ${e}`);
      return false;
    }
    if (!principal?.isContentPrincipal || !principal.isSameOrigin(consoleURI)) {
      lazy.log.error(
        "Rejecting FeltChild:StartFirefox: sender is not the console origin"
      );
      return false;
    }
    return true;
  }
}

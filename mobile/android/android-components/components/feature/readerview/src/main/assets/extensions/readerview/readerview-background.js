/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this file,
 * You can obtain one at http://mozilla.org/MPL/2.0/. */

/* global JSDOMParser */
/* import-globals-from readerview-parser.js */

// This background script is needed to update the current tab
// and activate reader view.

// Articles which are not in storage.session, either not yet or because they
// exceed its quota. Unlike storage.session, this map is lost when the event page
// is unloaded.
const unstoredArticles = new Map();

async function storeArticle(id, article) {
  unstoredArticles.set(id, article);
  try {
    await browser.storage.session.set({ [id]: article });
    unstoredArticles.delete(id);
  } catch (e) {
    console.warn("Keeping the article in memory", e);
  }
}

browser.runtime.onMessage.addListener(message => {
  switch (message.action) {
    case "addSerializedDoc": {
      // Parsing before returning means a later "getArticle" sees the result.
      let doc = new JSDOMParser().parse(message.doc, message.url);
      let article = parseArticle(doc);
      if (article) {
        storeArticle(message.id, article);
      }
      return Promise.resolve();
    }
    case "getArticle":
      return (async () => {
        let article =
          unstoredArticles.get(message.id) ??
          (await browser.storage.session.get(message.id))[message.id];
        unstoredArticles.delete(message.id);
        browser.storage.session.remove(message.id);
        return article;
      })();
    default:
      console.error(`Received unsupported action ${message.action}`);
      return false;
  }
});

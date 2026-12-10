/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this file,
 * You can obtain one at http://mozilla.org/MPL/2.0/. */

/* import-globals-from readability/readability-0.4.2.js */
/* exported parseArticle */

// Class names to preserve in the readerized output. We preserve these class
// names so that rules in readerview.css can match them. This list is taken from Fennec:
// https://dxr.mozilla.org/mozilla-central/rev/7d47e7fa2489550ffa83aae67715c5497048923f/toolkit/components/reader/ReaderMode.jsm#21
const preservedClasses = [
  "caption",
  "emoji",
  "hidden",
  "invisible",
  "sr-only",
  "visually-hidden",
  "visuallyhidden",
  "wp-caption",
  "wp-caption-text",
  "wp-smiley",
];

// Returns the parts of the article which reader view shows, or null if there is
// no article.
function parseArticle(doc) {
  let result = new Readability(doc, {
    classesToPreserve: preservedClasses,
  }).parse();
  if (!result) {
    return null;
  }
  let { title, byline, dir, content, length } = result;
  let language = doc.documentElement.getAttribute("lang") || "";
  return { title, byline, dir, content, length, language };
}

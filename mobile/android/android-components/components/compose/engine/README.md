# [Android Components](../../../README.md) > Compose > Engine

A component for integrating a `concept-engine` implementation into Jetpack Compose UI.

## Usage

### Setting up the dependency

Use Gradle to download the library from [maven.mozilla.org](https://maven.mozilla.org/) ([Setup repository](../../../README.md#maven-repository)):

```Groovy
implementation "org.mozilla.components:compose-engine:{latest-version}"
```

### Following and configuring the web content from a parent

```kotlin
val webContentState = rememberWebContentState(engine)
WebContent(
    engineState = webContentState,
    store = store,
    target = Target.SelectedTab,
)
// webContentState.verticalScrollDelta, webContentState.setDynamicToolbarMaxHeight(height), ...
```

### Showing composables for internal pages

Map URLs such as `about:home` to composables that are shown instead of the web content. The engine keeps the page and
its session history underneath:

```kotlin
WebContent(
    engineState = webContentState,
    store = store,
    target = Target.SelectedTab,
    internalPages =
        mapOf(
            ABOUT_HOME_URL to
                { tab ->
                    Homepage(tab, onLoaded = this::onContentReady)
                }
        ),
)
```

Pages call `onContentReady()` once their content is loaded, and again when it changes. `WebContentState.contentReady`
emits when what `WebContent` shows is ready, and `WebContentState.captureThumbnail` captures it. Pages should draw an
opaque background.

Parents following the scrolling of the web content (browser chrome hosts) should stop following scrolling and turn off
pull to refresh while an internal page is shown, because the web content then gets no input.

### Thumbnails

Keep the thumbnails of the tabs shown by a `WebContent`, internal pages included, by remembering the thumbnails next to
it. Add `ThumbnailsMiddleware` to the store to store them:

```kotlin
val thumbnails = rememberWebContentThumbnails(webContentState, store)
WebContent(engineState = webContentState, store = store, target = Target.SelectedTab)
// thumbnails.requestScreenshot(BrowserThumbnailsFacts.CaptureAttemptedTriggers.TAB_COUNTER_CLICK), ...
```

It captures what `WebContent` shows each time it is ready (while the lifecycle is at least `STARTED`). When a page
becomes ready more than once, its captures can still be stored out of order by `ThumbnailStorage`. The `trigger`
constants are in `BrowserThumbnailsFacts.CaptureAttemptedTriggers` of `browser-thumbnails`, which apps using
`ThumbnailsMiddleware` already depend on.

## License

    This Source Code Form is subject to the terms of the Mozilla Public
    License, v. 2.0. If a copy of the MPL was not distributed with this
    file, You can obtain one at http://mozilla.org/MPL/2.0/

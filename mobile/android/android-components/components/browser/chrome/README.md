# [Android Components](../../../README.md) > Browser > Chrome

A Jetpack Compose host for the browser chrome (toolbars and other bars) around the web content.

## Usage

### Setting up the dependency

Use Gradle to download the library from [maven.mozilla.org](https://maven.mozilla.org/) ([Setup repository](../../../README.md#maven-repository)):

```Groovy
implementation "org.mozilla.components:browser-chrome:{latest-version}"
```

### Hosting browser bars around `WebContent`

```kotlin
val contentState = rememberWebContentState(engine)
val chromeState = rememberBrowserChromeState()
val snackbarHostState = remember { SnackbarHostState() }
BrowserChromeHost(
    contentState = contentState,
    chromeState = chromeState,
    bottomBars = { BrowserToolbar(toolbarStore) },
    snackbarHost = { SnackbarHost(snackbarHostState) },
) {
    WebContent(contentState, store, Target.SelectedTab)
}
// Fullscreen: chromeState.isVisible = !tab.content.fullScreen
```

- The host must end at the top of the navigation bar unless `hideSystemBarsOnScroll` is set.
- The content slot consumes the keyboard inset it already removed from the content height, so `imePadding()` or IME `windowInsetsPadding` inside it only pads by what the keyboard still covers.
- Use `BrowserChromeState.contentOverlapsBottomBars` to know whether content anchored to its bottom must also pad by the bottom bars' height.
- Put snackbars in the `snackbarHost` slot: the host places it above the bottom bars and moves it with them, so it needs no padding.
- Known limitation: an edge flick is not recognised when Gecko's input result for the touch arrives after the finger lifts (pages with non-passive touch listeners).

## License

    This Source Code Form is subject to the terms of the Mozilla Public
    License, v. 2.0. If a copy of the MPL was not distributed with this
    file, You can obtain one at http://mozilla.org/MPL/2.0/

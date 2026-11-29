/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.samples.compose.browser.browser

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import mozilla.components.browser.chrome.BrowserChromeHost
import mozilla.components.browser.chrome.rememberBrowserChromeState
import mozilla.components.browser.state.helper.Target
import mozilla.components.browser.state.selector.selectedTab
import mozilla.components.compose.base.button.FilledButton
import mozilla.components.compose.base.theme.AcornTheme
import mozilla.components.compose.browser.awesomebar.AwesomeBar
import mozilla.components.compose.browser.awesomebar.AwesomeBarOrientation
import mozilla.components.compose.browser.toolbar.BrowserToolbar
import mozilla.components.compose.browser.toolbar.store.BrowserDisplayToolbarAction
import mozilla.components.compose.browser.toolbar.store.BrowserEditToolbarAction
import mozilla.components.compose.browser.toolbar.store.BrowserToolbarAction
import mozilla.components.compose.browser.toolbar.store.BrowserToolbarState
import mozilla.components.compose.browser.toolbar.store.BrowserToolbarStore
import mozilla.components.compose.browser.toolbar.store.ProgressBarConfig
import mozilla.components.compose.browser.toolbar.store.ToolbarGravity.Bottom
import mozilla.components.compose.browser.toolbar.ui.BrowserToolbarQuery
import mozilla.components.compose.engine.WebContent
import mozilla.components.compose.engine.rememberWebContentState
import mozilla.components.compose.tabstray.TabList
import mozilla.components.concept.awesomebar.AwesomeBar
import mozilla.components.concept.awesomebar.AwesomeBar.GroupedSuggestion
import mozilla.components.feature.awesomebar.R as awesomebarR
import mozilla.components.feature.awesomebar.provider.ClipboardSuggestionProvider
import mozilla.components.feature.awesomebar.provider.SearchActionProvider
import mozilla.components.feature.awesomebar.provider.SearchSuggestionProvider
import mozilla.components.feature.awesomebar.provider.SessionSuggestionProvider
import mozilla.components.feature.fxsuggest.FxSuggestSuggestionProvider
import mozilla.components.feature.fxsuggest.R as fxsuggestR
import mozilla.components.lib.state.Store
import mozilla.components.lib.state.ext.observeAsComposableState
import mozilla.components.lib.state.helpers.StoreProvider.Companion.composableStore
import mozilla.components.support.ktx.android.content.isEdgeToEdgeDisabled
import mozilla.components.support.ktx.android.view.enterImmersiveMode
import mozilla.components.support.ktx.android.view.exitImmersiveMode
import org.mozilla.samples.compose.browser.browser.BrowserToolbarMiddleware.Companion.Dependencies
import org.mozilla.samples.compose.browser.components

/** The main browser screen. */
@Suppress("LongMethod")
@Composable
fun BrowserScreen(navController: NavController) {
    val context = LocalContext.current
    val appComponents = components()

    val store by
        composableStore(BrowserScreenState()) { restoredState ->
            BrowserScreenStore(restoredState)
        }
    val toolbarStore by
        composableStore(BrowserToolbarState(gravity = Bottom)) { restoredState ->
            BrowserToolbarStore(
                initialState = restoredState,
                middleware =
                    listOf(
                        BrowserToolbarMiddleware(
                            initialDependencies =
                                Dependencies(
                                    context = context,
                                    navController = navController,
                                    browserScreenStore = store,
                                )
                        )
                    ),
            )
        }

    val toolbarState by toolbarStore.stateFlow.collectAsState()
    val isEditMode by remember { derivedStateOf { toolbarState.isEditMode() } }
    val suggestionsQuery by remember {
        derivedStateOf {
            toolbarState.editState.query.current.takeIf { toolbarState.isEditMode() && it.isNotEmpty() }
        }
    }
    val showTabs = store.observeAsComposableState { state -> state.showTabs }
    val webContentState = rememberWebContentState(appComponents.engine)
    val chromeState = rememberBrowserChromeState()
    val isFullScreen = appComponents.store.observeAsComposableState { it.selectedTab?.content?.fullScreen == true }
    var toolbarHeight by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current

    val selectedUrl by appComponents.store.observeAsComposableState { it.selectedTab?.content?.url }
    val loadingProgress by
        appComponents.store.observeAsComposableState { state ->
            state.selectedTab?.content?.takeIf { it.loading }?.progress
        }
    LaunchedEffect(selectedUrl) {
        val pageOrigin = toolbarStore.state.displayState.pageOrigin.copy(url = selectedUrl)
        toolbarStore.dispatch(BrowserDisplayToolbarAction.PageOriginUpdated(pageOrigin))
    }
    LaunchedEffect(loadingProgress) {
        toolbarStore.dispatch(
            BrowserDisplayToolbarAction.UpdateProgressBarConfig(loadingProgress?.let { ProgressBarConfig(it) })
        )
    }

    LaunchedEffect(isFullScreen.value) { chromeState.isVisible = isFullScreen.value != true }
    LaunchedEffect(isEditMode) {
        if (isEditMode) {
            chromeState.expand()
            chromeState.disableScrolling()
        } else {
            chromeState.enableScrolling()
        }
    }

    ImmersiveModeEffect(enabled = isFullScreen.value)
    BackHandler(enabled = isFullScreen.value) {
        appComponents.sessionUseCases.exitFullscreen()
    }
    BackHandler(enabled = isEditMode) {
        toolbarStore.dispatch(BrowserToolbarAction.ExitEditMode)
    }
    AcornTheme {
        Box {
            BrowserChromeHost(
                contentState = webContentState,
                chromeState = chromeState,
                hideSystemBarsOnScroll = !context.isEdgeToEdgeDisabled(),
                bottomBars = {
                    Box(Modifier.onSizeChanged { toolbarHeight = with(density) { it.height.toDp() } }) {
                        BrowserToolbar(store = toolbarStore)
                    }
                },
            ) {
                Box {
                    WebContent(webContentState, appComponents.store, Target.SelectedTab)

                    suggestionsQuery?.let { query ->
                        val bottomBarPadding =
                            if (chromeState.contentOverlapsBottomBars) {
                                Modifier.padding(bottom = toolbarHeight)
                            } else {
                                Modifier
                            }
                        Box(
                            Modifier.fillMaxSize()
                                .windowInsetsPadding(
                                    WindowInsets.ime
                                        .exclude(WindowInsets.navigationBarsIgnoringVisibility)
                                        .only(WindowInsetsSides.Bottom)
                                )
                                .then(bottomBarPadding),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Suggestions(
                                query,
                                onSuggestionClicked = { suggestion ->
                                    toolbarStore.dispatch(BrowserToolbarAction.ExitEditMode)
                                    suggestion.onSuggestionClicked?.invoke()
                                },
                                onAutoComplete = { suggestion ->
                                    toolbarStore.dispatch(
                                        BrowserEditToolbarAction.SearchQueryUpdated(
                                            BrowserToolbarQuery(suggestion.editSuggestion!!)
                                        )
                                    )
                                },
                            )
                        }
                    }
                }
            }

            if (showTabs.value == true) {
                TabsTray(
                    store = store,
                    toolbarStore = toolbarStore,
                )
            }
        }
    }
}

/**
 * Hides the system status and navigation bars while [enabled], letting a swipe from the screen edge show them briefly,
 * and shows them again once disabled or removed from composition.
 */
@Composable
private fun ImmersiveModeEffect(enabled: Boolean) {
    val activity = LocalActivity.current
    DisposableEffect(enabled, activity) {
        if (activity == null || !enabled) return@DisposableEffect onDispose {}
        activity.enterImmersiveMode()
        onDispose { activity.exitImmersiveMode() }
    }
}

/** Shows the list of tabs. */
@Composable
fun TabsTray(
    store: Store<BrowserScreenState, BrowserScreenAction>,
    toolbarStore: BrowserToolbarStore,
) {
    val components = components()

    BackHandler(onBack = { store.dispatch(BrowserScreenAction.HideTabs) })

    Box(
        modifier =
            Modifier.fillMaxWidth()
                .fillMaxHeight()
                .background(color = MaterialTheme.colorScheme.onSurfaceVariant)
                .clickable {
                    store.dispatch(BrowserScreenAction.HideTabs)
                }
    ) {
        Column(
            modifier = Modifier.fillMaxHeight(fraction = 0.8f).align(Alignment.BottomStart).navigationBarsPadding()
        ) {
            TabList(
                store = components().store,
                onTabSelected = { tab ->
                    components.tabsUseCases.selectTab(tab.id)
                    store.dispatch(BrowserScreenAction.HideTabs)
                },
                onTabClosed = { tab ->
                    components.tabsUseCases.removeTab(tab.id)
                },
                modifier = Modifier.weight(1f),
            )

            FilledButton(
                text = "+",
                onClick = {
                    components.tabsUseCases.addTab(
                        url = "about:blank",
                        selectTab = true,
                    )
                    store.dispatch(BrowserScreenAction.HideTabs)
                    toolbarStore.dispatch(BrowserToolbarAction.EnterEditMode(false))
                },
            )
        }
    }
}

@Composable
private fun Suggestions(
    url: String,
    onSuggestionClicked: (AwesomeBar.SuggestionItem) -> Unit,
    onAutoComplete: (AwesomeBar.Suggestion) -> Unit,
) {
    val context = LocalContext.current
    val components = components()
    val keyboardController = LocalSoftwareKeyboardController.current
    val switchToTabDescription = stringResource(awesomebarR.string.switch_to_tab_description)
    val sponsoredSuggestionDescription = stringResource(fxsuggestR.string.sponsored_suggestion_description)
    var hiddenSuggestions by remember { mutableStateOf(emptySet<GroupedSuggestion>()) }

    val sessionSuggestionProvider =
        remember(
            components.store,
            components.tabsUseCases.selectTab,
            switchToTabDescription,
        ) {
            SessionSuggestionProvider(
                components.store,
                components.tabsUseCases.selectTab,
                switchToTabDescription = switchToTabDescription,
            )
        }

    val searchActionProvider =
        remember(components.store, components.searchUseCases.defaultSearch) {
            SearchActionProvider(components.store, components.searchUseCases.defaultSearch)
        }

    val fxSuggestSuggestionProvider =
        remember(components.sessionUseCases.loadUrl, sponsoredSuggestionDescription) {
            FxSuggestSuggestionProvider(
                loadUrlUseCase = components.sessionUseCases.loadUrl,
                includeSponsoredSuggestions = false,
                includeNonSponsoredSuggestions = true,
                sponsoredSuggestionDescription = sponsoredSuggestionDescription,
            )
        }

    val searchSuggestionProvider =
        remember(
            components.store,
            components.searchUseCases.defaultSearch,
            components.client,
            components.engine,
        ) {
            SearchSuggestionProvider(
                components.store,
                components.searchUseCases.defaultSearch,
                components.client,
                mode = SearchSuggestionProvider.Mode.MULTIPLE_SUGGESTIONS,
                engine = components.engine,
                filterExactMatch = true,
            )
        }

    val clipboardSuggestionProvider =
        remember(context, components.sessionUseCases.loadUrl) {
            ClipboardSuggestionProvider(
                context,
                components.sessionUseCases.loadUrl,
            )
        }

    AwesomeBar(
        url,
        providers =
            listOf(
                sessionSuggestionProvider,
                searchActionProvider,
                fxSuggestSuggestionProvider,
                searchSuggestionProvider,
                clipboardSuggestionProvider,
            ),
        hiddenSuggestions = hiddenSuggestions,
        orientation = AwesomeBarOrientation.BOTTOM,
        onSuggestionClicked = { suggestion -> onSuggestionClicked(suggestion) },
        onAutoComplete = { suggestion -> onAutoComplete(suggestion) },
        onRemoveClicked = { suggestion -> hiddenSuggestions = hiddenSuggestions + suggestion },
        onScroll = { keyboardController?.hide() },
    )
}

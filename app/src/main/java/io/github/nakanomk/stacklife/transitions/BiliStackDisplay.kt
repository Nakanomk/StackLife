// SPDX-License-Identifier: GPL-3.0-only
// Adapted from BiliPai navigation3/BiliPaiAndroidXNavDisplay.kt, c7f835b34d8323358be57be298f86f29fecb53c8.
// Page swipe registration: BiliPaiNavDisplayHost.kt:1103–1115 and BiliPaiNavEntryProvider.kt:26–99
// at 81c03b24fec75a0b07fafc6e9809fd191c117021. The vendored NavMotionLayout owns the gesture.
package io.github.nakanomk.stacklife.transitions

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.fastRoundToInt
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState as rememberBackState
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.rememberNavigationEventState
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import io.github.nakanomk.stacklife.appearance.LocalAppearance
import top.yukonga.miuix.kmp.nav.core.NAV_SWIPE_DISMISS_METADATA_KEY
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavEntryBuilder
import top.yukonga.miuix.kmp.nav.core.NavMotionLayout
import top.yukonga.miuix.kmp.nav.core.rememberNavEntryDispatcherOwner
import top.yukonga.miuix.kmp.nav.core.NAV_TRANSITION_METADATA_KEY
import top.yukonga.miuix.kmp.nav.core.NavEntry as MotionEntry
import top.yukonga.miuix.kmp.nav.transition.NavMotion
import top.yukonga.miuix.kmp.nav.transition.NavSettleSpec
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransition
import top.yukonga.miuix.kmp.nav.transition.NavTransitionScope
import top.yukonga.miuix.kmp.nav.transition.navGraphicsTransition

/** BiliPai's per-entry allowlist: never inherit full-screen swipe on an unclassified route. */
internal interface PageSwipeBackRoute : NavKey

private val LocalPageSwipeBlockers = compositionLocalOf<MutableIntState?> { null }

/** Separate dialog windows already own touch. A child in the same window must opt its parent out. */
@Composable
internal fun ChildOwnsPageSwipeBack() {
    val blockers = LocalPageSwipeBlockers.current ?: return
    if (LocalFrontEntry.current) DisposableEffect(blockers) {
        blockers.intValue++
        onDispose { blockers.intValue-- }
    }
}

private val LocalStackSceneContent = compositionLocalOf<@Composable (() -> Unit) -> Unit> {
    error("The stack scene requires its display")
}

private class BiliStackScene(
    override val entries: List<NavEntry<NavKey>>,
    onBack: () -> Unit,
) : Scene<NavKey> {
    override val key: Any get() = BiliStackScene::class
    override val previousEntries: List<NavEntry<NavKey>> get() = entries.subList(0, entries.lastIndex)
    override val content: @Composable () -> Unit = { LocalStackSceneContent.current(onBack) }

    override fun equals(other: Any?) = other is BiliStackScene && entries == other.entries
    override fun hashCode() = entries.hashCode()
}

// The entering/leaving half of NavTransitions.MiuixDefault. Unlike that preset's covered
// treatment, the live parent neither shifts nor dims. Per-route container motion takes precedence.
private val StackEdgeTransition = navGraphicsTransition { scope ->
    val depth = scope.relativeDepth
    if (depth <= 0f) {
        val sign = if (scope.layoutDirection == LayoutDirection.Rtl) -1f else 1f
        translationX = (sign * (-depth).coerceIn(0f, 1f) * scope.layoutSize.width).fastRoundToInt().toFloat()
    }
}
private val StackEffects = NavDisplayEffects(enableCornerClip = false, dimAmount = 0f)

// SettingsSharedContainerTransition.navigationControlFallback at BiliPai 3f719310:
// critically damped opening, slightly firmer return, short recovery after a cancelled seek.
private val landing = NavSettleSpec.Spring(dampingRatio = 1f, stiffness = 390f, visibilityThreshold = .002f)
private val cancel = NavSettleSpec.Spring(dampingRatio = 1f, stiffness = 520f, visibilityThreshold = .002f)
private val enterMotion = NavMotion(programmatic = NavSettleSpec.Spring(dampingRatio = 1f, stiffness = 310f,
    visibilityThreshold = .002f), commit = landing, cancel = cancel)
private val returnMotion = NavMotion(programmatic = landing, commit = landing, cancel = cancel)

/** The aperture is applied inside the entry, where its real launcher and final-size content live. */
private class ContainerBoundary(private val leaving: () -> Boolean) : NavTransition {
    override val opaqueDepth get() = 2f
    override val handlesOwnClipping get() = true
    override val preparesEnterFrame get() = true
    override val motion get() = if (leaving()) returnMotion else enterMotion
    override fun Modifier.transformEntry(scope: NavTransitionScope) = this
    override fun scrimFraction(scope: NavTransitionScope) = 0f
}

@Composable
internal fun <K : Any> ContainerMotionLayout(
    routes: List<K>, live: List<K>, back: () -> Unit, modifier: Modifier,
    entryContent: (Any) -> (@Composable (Any) -> Unit),
    swipeBackDirection: NavSwipeDirection = NavSwipeDirection.None,
) {
    val latestLive = rememberUpdatedState(live)
    val boundaries = remember(routes) { HashMap<Any, ContainerBoundary>(routes.size) }
    for (route in routes) boundaries[route] = key(route) { remember { ContainerBoundary { route !in latestLive.value } } }
    val registration: NavEntryBuilder.() -> Unit = remember(routes, entryContent, swipeBackDirection) { {
        for (route in routes) register(route::class) { k ->
            MotionEntry(k, k, mapOf(
                NAV_TRANSITION_METADATA_KEY to boundaries.getValue(k),
                NAV_SWIPE_DISMISS_METADATA_KEY to if (k is PageSwipeBackRoute) swipeBackDirection else NavSwipeDirection.None,
            ), entryContent(k))
        }
    } }
    NavMotionLayout(routes = routes, liveBackStack = live, modifier = modifier, onBack = back,
        onBackStarted = {}, onBackCancelled = {}, transition = StackEdgeTransition, effects = StackEffects,
        backCompletionPolicy = null, motion = registration, entryContent = entryContent)
}

@Composable
internal fun BiliStackDisplay(
    backStack: NavBackStack<NavKey>,
    onBack: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (NavKey) -> Unit,
) {
    val latestContent = rememberUpdatedState(content)
    val entryContent: @Composable (NavKey) -> Unit = remember { { route -> latestContent.value(route) } }
    val routes = backStack.toList()
    val swipeBlockers = if (enabled && routes.last() is PageSwipeBackRoute && LocalAppearance.current.fullScreenSwipeBack)
        remember { mutableIntStateOf(0) } else null
    val swipeBackDirection = if (swipeBlockers?.intValue == 0) when (LocalLayoutDirection.current) {
        LayoutDirection.Ltr -> NavSwipeDirection.LeftToRight
        LayoutDirection.Rtl -> NavSwipeDirection.RightToLeft
    } else NavSwipeDirection.None
    // The AndroidX saveable owner belongs to the entry, not to the selected motion mode.
    val decorator = rememberSaveableStateHolderNavEntryDecorator<NavKey>()
    val entries = rememberDecoratedNavEntries(routes, remember(decorator) { listOf(decorator) }) { route ->
        NavEntry(route, content = entryContent)
    }
    val windowLifecycleOwner = LocalLifecycleOwner.current
    val sceneStrategies = remember {
        listOf(SceneStrategy<NavKey> { sceneEntries -> BiliStackScene(sceneEntries, this.onBack) })
    }
    val sceneState = rememberSceneState(entries, sceneStrategies, onBack = onBack)
    val eventState = rememberNavigationEventState(sceneState)
    val sceneEntries = sceneState.currentScene.entries
    val dispatcher = rememberNavEntryDispatcherOwner(LocalFrontEntry.current, checkNotNull(LocalNavigationEventDispatcherOwner.current))
    val sceneContent: @Composable (() -> Unit) -> Unit = { sceneOnBack ->
        if (!enabled) {
            // As in BiliPai's ProvideBiliPaiMotionEntry, consume completion without seeking
            // NavDisplay. Replacing the initiating entry cancels its in-flight gesture.
            key(routes) {
                NavigationBackHandler(rememberBackState(NavigationEventInfo.None), isBackEnabled = routes.size > 1) {
                    if (routes == backStack) sceneOnBack()
                }
            }
            sceneEntries.last().Content()
        } else {
            // adoptFrom compares the content function by identity. Rebuilding every wrapper when
            // a task leaves would invalidate the already composed Home in the first return frame.
            val byRoute = remember(routes, sceneEntries) { HashMap<Any, @Composable (Any) -> Unit>(routes.size) }
            sceneEntries.forEachIndexed { index, entry ->
                val route = routes[index]
                byRoute[route] = key(route) { remember(entry) {
                    val render: @Composable (Any) -> Unit = { entry.Content() }
                    render
                } }
            }
            val pageContent: (Any) -> (@Composable (Any) -> Unit) = remember(routes, sceneEntries) {
                { route: Any -> byRoute.getValue(route) }
            }
            // Each retained page owns its lifecycle ceiling and back scope. The fixed scene's
            // transient lifecycle must not stall them when the logical stack changes.
            CompositionLocalProvider(LocalLifecycleOwner provides windowLifecycleOwner) {
                ContainerMotionLayout(routes, backStack, sceneOnBack, Modifier.fillMaxSize(), pageContent, swipeBackDirection)
            }
        }
    }
    // With motion enabled, only NavMotionLayout registers a handler for this stack.
    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides dispatcher, LocalStackSceneContent provides sceneContent,
        LocalPageSwipeBlockers provides swipeBlockers) {
        NavDisplay(
            sceneState = sceneState,
            navigationEventState = eventState,
            modifier = modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
            popTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
            predictivePopTransitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
        )
    }
}

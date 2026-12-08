// SPDX-License-Identifier: GPL-3.0-only
// Adapted from BiliPai AppSheetComponents.kt::appModalSheetBackModifier, 6f33ca1e.
package io.github.nakanomk.stacklife.transitions

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.NavigationEventState
import io.github.nakanomk.stacklife.appearance.LocalMotionEnabled

/** The sheet window owns its seek. Nested panes and busy forms never deform the outer sheet. */
@Composable
internal fun sheetBackMotion(state: NavigationEventState<*>, enabled: Boolean): Modifier {
    val motion = LocalMotionEnabled.current
    val seek = state.transitionState as? NavigationEventTransitionState.InProgress
    val progress = animateFloatAsState(
        targetValue = if (motion && enabled && seek?.direction == NavigationEventTransitionState.TRANSITIONING_BACK)
            seek.latestEvent.progress.coerceIn(0f, 1f) else 0f,
        animationSpec = if (seek != null || !motion) snap() else spring(dampingRatio = .85f, stiffness = 500f),
        label = "bottom_sheet_predictive_back",
    )
    return Modifier.graphicsLayer {
        val p = progress.value
        if (p > .0001f) {
            transformOrigin = TransformOrigin(.5f, 1f)
            scaleX = 1f - .05f * p
            scaleY = 1f - .06f * p
            translationY = 24.dp.toPx() * p
        }
    }
}

package com.devlyon.oaflixanalyst

import android.graphics.RectF
import android.view.ViewGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView

internal data class WalkthroughUi(val session: WalkthroughSession, val revision: Int, val mandatory: Boolean)
internal val LocalWalkthrough = compositionLocalOf<WalkthroughUi?> { null }

/** Attach to the real actionable native control. No fake click or completion. */
@Composable
internal fun Modifier.walkthroughSpotlight(step: String, title: String, instruction: String,
    accent: Int, visible: Boolean = true): Modifier {
    val guide = LocalWalkthrough.current
    val active = visible && guide?.session?.current == step
    if (!active) return this
    val root = LocalView.current.rootView as? ViewGroup
    var bounds by remember { mutableStateOf<RectF?>(null) }
    val targetAvailable = bounds?.let { !it.isEmpty } == true
    var overlay by remember { mutableStateOf<FeatureSpotlight?>(null) }
    DisposableEffect(active, root, targetAvailable, title, instruction) {
        val session = guide?.session
        if (active && root != null && targetAvailable && session != null) {
            val layer = FeatureSpotlight(root, { bounds }, "${session.number} of ${session.total} · $title", instruction, accent,
                mandatory = guide?.mandatory == true, onSkip = if (guide?.mandatory == true) null else ({ session.skip() })) { session.advance() }
            layer.install(); overlay = layer
            onDispose { layer.remove(); overlay = null }
        } else onDispose {}
    }
    LaunchedEffect(guide?.revision, overlay) { if (guide?.session?.complete == true) overlay?.finishAction() }
    return this.onGloballyPositioned { point ->
        val rect = point.boundsInWindow()
        bounds = RectF(rect.left, rect.top, rect.right, rect.bottom)
    }
}

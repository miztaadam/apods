package com.fenix.apods.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.fenix.apods.ui.theme.LocalReducedMotion
import kotlinx.coroutines.delay

/**
 * Counts the cards, headers and labels of one screen in the order they first appear, so they can
 * rise into place one after another. One lives in each navigation destination.
 */
class EntranceStagger : ViewModel() {
    private val startedAtMs = SystemClock.uptimeMillis()
    private var next = 0

    fun elapsedMs(): Long = SystemClock.uptimeMillis() - startedAtMs

    fun nextOrder(): Int = next++
}

/** Long enough for the first screenful; anything composed later (by scrolling) just appears. */
private const val ENTRANCE_WINDOW_MS = 600L
private const val STAGGER_STEP_MS = 40L
private const val MAX_STAGGER_STEPS = 8
private const val ENTRANCE_DURATION_MS = 360
private val ENTRANCE_RISE = 14.dp

/** Decelerates hard at the end, so things settle rather than stop. */
private val EntranceEasing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/**
 * Fades and lifts this element into place the first time its screen is shown, a beat after the
 * element above it. It does nothing when reduced motion is on, when shown again after returning to
 * the screen, or outside a navigation destination.
 */
@Composable
fun Modifier.apodsEntrance(): Modifier {
    val owner: ViewModelStoreOwner = LocalViewModelStoreOwner.current ?: return this
    val reducedMotion = LocalReducedMotion.current
    var entered by rememberSaveable { mutableStateOf(reducedMotion) }
    if (entered) return this

    val stagger: EntranceStagger = viewModel(viewModelStoreOwner = owner)
    val order = remember { if (stagger.elapsedMs() > ENTRANCE_WINDOW_MS) -1 else stagger.nextOrder() }
    if (order < 0) return this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(order.coerceAtMost(MAX_STAGGER_STEPS) * STAGGER_STEP_MS)
        progress.animateTo(1f, tween(ENTRANCE_DURATION_MS, easing = EntranceEasing))
        entered = true
    }
    val risePx = with(LocalDensity.current) { ENTRANCE_RISE.toPx() }
    return graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * risePx
    }
}

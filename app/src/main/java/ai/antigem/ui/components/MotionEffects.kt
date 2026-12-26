package ai.antigem.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Draw-phase spring press scale (zero relayout, 60-120 fps safe) inspired by 21st.dev spring buttons.
 */
fun Modifier.bouncyPress(pressed: Boolean, scaleDown: Float = 0.95f): Modifier = composed {
    val scale by animateFloatAsState(
        targetValue = if (pressed) scaleDown else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
        label = "bouncy_press_scale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Lightweight sweeping linear-gradient brush for active "Thinking..." / running tool labels.
 * Distinct from [shimmerBrush] (box skeletons). Only compose while actively running.
 */
@Composable
fun textShimmerBrush(
    baseColor: Color,
    highlightColor: Color,
    durationMs: Int = 1400
): Brush {
    val transition = rememberInfiniteTransition(label = "text_shimmer")
    val progress by transition.animateFloat(
        initialValue = -0.5f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMs, easing = LinearEasing)
        ),
        label = "text_shimmer_progress"
    )
    val colors = remember(baseColor, highlightColor) { listOf(baseColor, highlightColor, baseColor) }
    val startX = progress * 360f
    return Brush.linearGradient(
        colors = colors,
        start = Offset(startX - 120f, 0f),
        end = Offset(startX + 120f, 0f)
    )
}

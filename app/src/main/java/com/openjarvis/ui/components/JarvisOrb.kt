package com.openjarvis.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openjarvis.ui.theme.VoidColor

@Composable
fun JarvisOrb(size: Dp = 44.dp, active: Boolean = false, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "orb")
    val s by t.animateFloat(
        initialValue = 1f,
        targetValue = if (active) 1.2f else 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (active) 600 else 2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbScale"
    )
    Box(
        modifier = modifier
            .size(size)
            .scale(s)
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(VoidColor.Cyan, VoidColor.Violet, VoidColor.VioletDim)))
    )
}

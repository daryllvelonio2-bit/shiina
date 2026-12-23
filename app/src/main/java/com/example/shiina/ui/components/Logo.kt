package com.example.shiina.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.shiina.ui.theme.LocalShiinaColors

/**
 * Black squircle with a white "S" (inverted ink in dark mode).
 * IMP-074: the glyph size is capped at the dp-equivalent (fontScale
 * ignored) so a 200% system font scale cannot clip the "S" inside the
 * fixed-size box.
 */
@Composable
fun ShiinaLogo(size: Dp = 28.dp, radius: Dp = 8.dp) {
    val c = LocalShiinaColors.current
    val fontScale = LocalDensity.current.fontScale
    val glyphSp = (size.value * 0.55f) / fontScale
    BoxWithConstraints(
        modifier = Modifier.size(size).shadow(2.dp, RoundedCornerShape(radius))
            .clip(RoundedCornerShape(radius)).background(c.ink),
    ) {
        Text(
            "S", color = c.surface, fontSize = glyphSp.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

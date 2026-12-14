package com.example.shiina.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.shiina.ui.theme.LocalShiinaColors

/** Black squircle with a white "S" (inverted ink in dark mode). */
@Composable
fun ShiinaLogo(size: Dp = 28.dp, radius: Dp = 8.dp) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size(size).shadow(2.dp, RoundedCornerShape(radius))
            .clip(RoundedCornerShape(radius)).background(c.ink),
        contentAlignment = Alignment.Center,
    ) {
        Text("S", color = c.surface, fontSize = (size.value * 0.55f).sp, fontWeight = FontWeight.Bold)
    }
}

package com.ryu.traininfo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 브랜드 색 — 기차 나우 (LiveFeed/G) */
object Brand {
    val Accent = Color(0xFF2E7D5B)      // 코레일 그린 톤
    val Bg = Color(0xFF0F1115)          // 다크 배경
    val Surface = Color(0xFF1A1E27)     // 카드 표면
    val SurfaceVariant = Color(0xFF272D3A)
    val OnSurface = Color(0xFFE6EAF2)
    val OnSurfaceVariant = Color(0xFF9AA4B5)
}

private val Dark = darkColorScheme(
    primary = Brand.Accent,
    background = Brand.Bg,
    surface = Brand.Surface,
    surfaceVariant = Brand.SurfaceVariant,
    onSurface = Brand.OnSurface,
    onSurfaceVariant = Brand.OnSurfaceVariant
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    // 다크 테마 고정
    MaterialTheme(colorScheme = Dark, content = content)
}

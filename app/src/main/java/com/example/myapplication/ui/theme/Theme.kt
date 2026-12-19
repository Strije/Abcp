package com.example.myapplication.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Цвета логотипа «Автодруг»: тёмно-синий + оранжевый акцент
val BrandNavy = Color(0xFF1C3A6E)
val BrandNavyLight = Color(0xFF9DB8EC)
val BrandOrange = Color(0xFFF08A24)

/** Акценты выдачи ABCP: жёлтая кнопка «В корзину»/«Показать ещё» и звезда частых замен. */
object AccentColors {
    val yellow = Color(0xFFFFC52E)
    val onYellow = Color(0xFF1B1B1B)
    val star = Color(0xFFF2B01E)
    /** Оранжевая плашка гарантии: белый текст на ней давал ~2.3:1, тёмный — больше 7:1 */
    val warranty = Color(0xFFF7941D)
}

/**
 * Срок поставки цветом: сегодня в магазине / 1–3 дня / дольше.
 * Светлая и тёмная темы — разные оттенки: каждый даёт контраст ≥ 4.5:1 к своему фону
 * (проверено по WCAG; прежний #1E8A3C на белом давал 4.42, #B86E00 — 3.99).
 */
object DeliveryColors {
    private val LightToday = Color(0xFF177A33)
    private val LightSoon = Color(0xFF9A5B00)
    private val LightLater = Color(0xFF5F6773)
    private val DarkToday = Color(0xFF6FD08C)
    private val DarkSoon = Color(0xFFE0A34A)
    private val DarkLater = Color(0xFF9AA3B2)

    private val isDark: Boolean @Composable
        get() = MaterialTheme.colorScheme.background.luminance() < 0.5f

    val today: Color @Composable get() = if (isDark) DarkToday else LightToday
    val soon: Color @Composable get() = if (isDark) DarkSoon else LightSoon
    /** «Скоро» на фоне известной яркости (например, цвет поставщика строки): тёмный вариант — на светлом фоне, светлый — на тёмном */
    fun soonOnDark(darkBg: Boolean): Color = if (darkBg) DarkSoon else LightSoon
    val later: Color @Composable get() = if (isDark) DarkLater else LightLater
}

private val Light = lightColorScheme(
    primary = BrandNavy,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6FA),
    onPrimaryContainer = Color(0xFF0E2248),
    secondary = BrandOrange,
    onSecondary = Color(0xFF2B1500),
    secondaryContainer = Color(0xFFFFE3C8),
    onSecondaryContainer = Color(0xFF4A2600),
    background = Color(0xFFF5F6F9),
    onBackground = Color(0xFF141821),
    surface = Color.White,
    onSurface = Color(0xFF141821),
    // Явно задаём поверхности и текст: стоковые значения Material уходят в сиреневый оттенок
    surfaceContainerLow = Color(0xFFFEFEFF),
    surfaceContainer = Color(0xFFF0F2F6),
    surfaceContainerHigh = Color(0xFFE9ECF2),
    surfaceContainerHighest = Color(0xFFE2E6ED),
    surfaceVariant = Color(0xFFE9ECF2),
    onSurfaceVariant = Color(0xFF5B6373),
    outline = Color(0xFFC4C9D4),
    outlineVariant = Color(0xFFD5DAE3),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFCE8E6),
    onErrorContainer = Color(0xFF5F1410)
)

private val Dark = darkColorScheme(
    primary = BrandNavyLight,
    onPrimary = Color(0xFF0E2248),
    primaryContainer = Color(0xFF26467D),
    onPrimaryContainer = Color(0xFFDCE6FA),
    secondary = BrandOrange,
    onSecondary = Color(0xFF2B1500),
    secondaryContainer = Color(0xFF6B3A00),
    onSecondaryContainer = Color(0xFFFFE3C8),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFF2F4F8),
    surface = Color(0xFF171A20),
    onSurface = Color(0xFFF2F4F8),
    surfaceContainerLow = Color(0xFF1B1F26),
    surfaceContainer = Color(0xFF1F242C),
    surfaceContainerHigh = Color(0xFF262B34),
    surfaceContainerHighest = Color(0xFF2D333D),
    surfaceVariant = Color(0xFF23272F),
    onSurfaceVariant = Color(0xFFAEB6C4),
    outline = Color(0xFF444B57),
    outlineVariant = Color(0xFF3A414D),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF5C1A1A),
    onErrorContainer = Color(0xFFFFDAD6)
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp)
)

/**
 * Единая типошкала: заголовки плотнее и жирнее стоковых, тело — 14–16sp с межстрочным 1.4–1.5.
 * Размеры в sp, поэтому системный масштаб шрифта продолжает работать.
 */
private val AppTypography = Typography(
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp)
)

/** Шкала отступов: 4 → 8 → 12 → 16 → 24. Новые экраны собираем только из неё. */
object AppSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
}

/** Фирменная тема: светлая/тёмная по системе, без «динамических» цветов обоев — бренд важнее. */
@Composable
fun AvtodrugTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) Dark else Light,
        shapes = AppShapes,
        typography = AppTypography,
        content = content
    )
}

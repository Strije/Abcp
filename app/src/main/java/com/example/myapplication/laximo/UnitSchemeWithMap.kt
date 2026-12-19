package com.example.myapplication.laximo

import com.example.myapplication.AppConfig

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size
import com.example.myapplication.laximo.model.LaximoImageMapItem
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Схема узла + "горячие" зоны из listImageMapByUnit.
 *
 * ✅ pinch-zoom + pan
 * ✅ подсветка выбранного кода
 * ✅ тап по зоне -> onSelectCode(code)
 * ✅ номера поверх схемы (опционально)
 * ✅ auto-focus при выборе детали
 * ✅ double tap -> reset zoom
 * ✅ адаптивный размер номеров при зуме
 *
 * Важно: Координаты Laximo (x1..y2) считаются в системе координат исходного изображения.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalTextApi::class)
@Composable
fun UnitSchemeWithMap(
    imageUrl: String?,
    mapItems: List<LaximoImageMapItem>,
    selectedCode: String? = null,
    showNumbers: Boolean = true,
    onSelectCode: (String) -> Unit = {},
    onInteractingChange: (Boolean) -> Unit = {},
    // В двухпанельном режиме планшета схема может быть выше, чем на телефоне
    heightCap: Dp = 420.dp,
    heightFraction: Float = 0.45f
) {
    if (imageUrl.isNullOrBlank()) return

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    // Не выше heightFraction экрана: на небольшом телефоне под схемой должен быть виден список деталей
    val schemeHeight = min(heightCap.value, LocalConfiguration.current.screenHeightDp * heightFraction).dp

    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    // Загрузка картинки: идёт / готово / ошибка; retry — номер попытки («Повторить» грузит заново)
    var imageLoading by remember(imageUrl) { mutableStateOf(true) }
    var imageFailed by remember(imageUrl) { mutableStateOf(false) }
    var retry by remember(imageUrl) { mutableIntStateOf(0) }

    // Сдвиг не дальше краёв увеличенной картинки: без приближения она стоит на месте
    fun clampPan(p: Offset, s: Float): Offset {
        val maxX = boxSize.width * (s - 1f).coerceAtLeast(0f) / 2f
        val maxY = boxSize.height * (s - 1f).coerceAtLeast(0f) / 2f
        return Offset(p.x.coerceIn(-maxX, maxX), p.y.coerceIn(-maxY, maxY))
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val newScale = (scale * zoomChange).coerceIn(1f, 4.5f)
        scale = newScale
        pan = clampPan(pan + panChange, newScale)
    }

    // Исходные размеры изображения (от Coil или по координатам)
    var imageSize by remember { mutableStateOf<IntSize?>(null) }
    val srcW = remember(mapItems, imageSize) {
        imageSize?.width?.toFloat() ?: max(1f, mapItems.maxOfOrNull { it.x2 }?.toFloat() ?: 1000f)
    }
    val srcH = remember(mapItems, imageSize) {
        imageSize?.height?.toFloat() ?: max(1f, mapItems.maxOfOrNull { it.y2 }?.toFloat() ?: 1000f)
    }

    suspend fun animateTransform(targetScale: Float, targetPan: Offset) {
        val startScale = scale
        val startPan = pan
        animate(0f, 1f) { fraction, _ ->
            scale = startScale + (targetScale - startScale) * fraction
            pan = Offset(
                startPan.x + (targetPan.x - startPan.x) * fraction,
                startPan.y + (targetPan.y - startPan.y) * fraction
            )
        }
    }

    LaunchedEffect(selectedCode, boxSize) {
        if (!selectedCode.isNullOrBlank() && boxSize.width > 0 && boxSize.height > 0) {
            // Номер бывает на схеме в нескольких местах — приближаем первое (середина между ними — чужая деталь)
            val zone = mapItems.firstOrNull { it.code == selectedCode } ?: return@LaunchedEffect

            val minX = zone.x1
            val maxX = zone.x2
            val minY = zone.y1
            val maxY = zone.y2

            val dstW = boxSize.width.toFloat()
            val dstH = boxSize.height.toFloat()
            val fitScale = min(dstW / srcW, dstH / srcH)
            val offsetX = (dstW - srcW * fitScale) / 2f
            val offsetY = (dstH - srcH * fitScale) / 2f

            val centerX = ((minX + maxX) / 2f) * fitScale + offsetX
            val centerY = ((minY + maxY) / 2f) * fitScale + offsetY

            val targetScale = 2.2f
            val targetPan = Offset(
                (dstW / 2f - centerX) * targetScale,
                (dstH / 2f - centerY) * targetScale
            )
            animateTransform(targetScale, clampPan(targetPan, targetScale))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(schemeHeight)
            .clip(RectangleShape)
            // Белая подложка: схемы с прозрачным фоном в тёмной теме не читаются
            .background(Color.White)
            .onSizeChanged { boxSize = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { scope.launch { animateTransform(1f, Offset.Zero) } })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    // Список под схемой замирает, только когда схему двигают: она приближена или на ней два пальца.
                    // Обычное касание без приближения — вертикальный жест уходит списку.
                    var interacting = scale > 1.01f
                    if (interacting) onInteractingChange(true)
                    do {
                        val event = awaitPointerEvent()
                        if (!interacting && event.changes.count { it.pressed } >= 2) {
                            interacting = true
                            onInteractingChange(true)
                        }
                    } while (event.changes.any { it.pressed })
                    if (interacting) onInteractingChange(false)
                }
            }
            // Одним пальцем двигаем только приближенную схему; без приближения жест не перехватываем
            .transformable(transformState, canPan = { scale > 1.01f })
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = pan.x
                    translationY = pan.y
                    scaleX = scale
                    scaleY = scale
                }
        ) {
            // key(retry): «Повторить» создаёт картинку заново — и она грузится ещё раз
            key(retry) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(imageUrl)
                        .size(Size.ORIGINAL)
                        .build(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    onLoading = {
                        imageLoading = true
                        imageFailed = false
                    },
                    onSuccess = { state ->
                        val d = state.result.drawable
                        if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                            imageSize = IntSize(d.intrinsicWidth, d.intrinsicHeight)
                        }
                        imageLoading = false
                        imageFailed = false
                    },
                    onError = {
                        imageLoading = false
                        imageFailed = true
                    }
                )
            }

            // Номера и зоны — только поверх загруженной схемы
            if (imageLoading || imageFailed) return@Box
            if (boxSize.width <= 0 || boxSize.height <= 0) return@Box

            val dstW = boxSize.width.toFloat()
            val dstH = boxSize.height.toFloat()
            val fitScale = min(dstW / srcW, dstH / srcH)

            // Смещения для центрирования изображения (ContentScale.Fit)
            val offsetX = (dstW - srcW * fitScale) / 2f
            val offsetY = (dstH - srcH * fitScale) / 2f

            // 1. Зоны клика
            mapItems.forEach { item ->
                val code = item.code.orEmpty()
                if (code.isBlank()) return@forEach

                val isSelected = !selectedCode.isNullOrBlank() && code == selectedCode

                // Преобразование координат из Laximo в экранные
                val l = item.x1 * fitScale + offsetX
                val t = item.y1 * fitScale + offsetY
                val r = item.x2 * fitScale + offsetX
                val b = item.y2 * fitScale + offsetY

                val wPx = (r - l).coerceAtLeast(1f)
                val hPx = (b - t).coerceAtLeast(1f)

                Box(
                    modifier = Modifier
                        .offset { IntOffset(l.roundToInt(), t.roundToInt()) }
                        .size(width = with(density) { wPx.toDp() }, height = with(density) { hPx.toDp() })
                        .background(if (isSelected) Color(0x33F08A24) else Color.Transparent)
                        // Зоны на схеме — для пальца; TalkBack не должен проходить по десяткам безымянных зон:
                        // те же номера есть в доступных чипах «Номера на схеме» под схемой
                        .clickableNoRipple { onSelectCode(code) }
                        .clearAndSetSemantics {}
                )
            }

            // 2. Номера — одним слоем Canvas: раньше у каждого номера был свой graphicsLayer,
            // и при пинч-зуме перерисовывались десятки отдельных слоёв за кадр.
            if (showNumbers) {
                // На схемах VAG номера бывают напечатаны вплотную в ряд («8 10 11 13 15 17») — значки обычного размера
                // слипались в одно пятно (телефон 13.11). Тесным значкам уменьшаем размер; при приближении они расходятся.
                val badgePx = with(density) { 26.dp.toPx() }
                val minPx = with(density) { 24.dp.toPx() }
                val padH = with(density) { 4.dp.toPx() }
                val padV = with(density) { 2.dp.toPx() }
                val shiftPx = with(density) { 2.dp.toPx() }
                val labelStyle = MaterialTheme.typography.labelSmall
                val measurer = rememberTextMeasurer()
                val badges = remember(mapItems, fitScale, offsetX, offsetY, labelStyle, density) {
                    val raw = mapItems.filter { !it.code.isNullOrBlank() }.map { item ->
                        val code = item.code.orEmpty()
                        Triple(
                            code,
                            (item.x1 + item.x2) / 2f * fitScale + offsetX - shiftPx,
                            (item.y1 + item.y2) / 2f * fitScale + offsetY - shiftPx
                        )
                    }
                    // Расстояние до ближайшего соседнего значка считаем один раз, а не O(n²) в композиции
                    raw.map { (code, cx, cy) ->
                        val near = raw.asSequence()
                            .map { (_, ox, oy) -> hypot(ox - cx, oy - cy) }
                            .filter { it > 0.5f }
                            .minOrNull()
                        val layout = measurer.measure(
                            text = code,
                            style = labelStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                        SchemeBadge(
                            code = code,
                            x = cx,
                            y = cy,
                            near = near,
                            layout = layout,
                            width = max(minPx, layout.size.width + padH * 2),
                            height = max(minPx, layout.size.height + padV * 2)
                        )
                    }
                }
                Canvas(Modifier.fillMaxSize()) {
                    val s = scale
                    val inverse = (1f / s).coerceIn(0.6f, 1f)
                    badges.forEach { b ->
                        // Теснота считается в экранных пикселях (near * s), поэтому при приближении значки расходятся
                        val crowd = if (b.near == null) 1f else (b.near * s / badgePx).coerceIn(0.55f, 1f)
                        val badgeScale = inverse * crowd
                        val selected = !selectedCode.isNullOrBlank() && b.code == selectedCode
                        val bg = if (selected) Color(0xFFF08A24) else Color(0xFF1C3A6E)
                        val fg = if (selected) Color(0xFF1B1F27) else Color.White
                        val left = b.x - b.width / 2f
                        val top = b.y - b.height / 2f
                        withTransform({ scale(badgeScale, badgeScale, pivot = Offset(b.x, b.y)) }) {
                            drawRoundRect(
                                color = bg,
                                topLeft = Offset(left, top),
                                size = ComposeSize(b.width, b.height),
                                cornerRadius = CornerRadius(b.height / 2f)
                            )
                            drawText(
                                textLayoutResult = b.layout,
                                color = fg,
                                topLeft = Offset(b.x - b.layout.size.width / 2f, b.y - b.layout.size.height / 2f)
                            )
                        }
                    }
                }
            }
        }

        // Состояние загрузки — поверх схемы, вне слоя приближения
        if (imageLoading && !imageFailed) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        if (imageFailed) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Подложка всегда белая — цвет текста задаём сами, а не из темы
                Text(AppConfig.text("laximo.scheme_error", "Не удалось загрузить схему"), color = Color(0xFF1B1F27))
                Button(onClick = {
                    imageFailed = false
                    imageLoading = true
                    retry++
                }) { Text(AppConfig.text("common.retry", "Повторить")) }
            }
        }
    }
}

/**
 * Готовый к отрисовке значок номера на схеме: текст измерен заранее, позиция и теснота посчитаны
 * при изменении схемы — в фазе отрисовки остаётся только масштаб от текущего зума.
 */
private data class SchemeBadge(
    val code: String,
    val x: Float,
    val y: Float,
    val near: Float?,
    val layout: TextLayoutResult,
    val width: Float,
    val height: Float
)

@Composable
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.clickable(
    indication = null,
    interactionSource = remember { MutableInteractionSource() },
    onClick = onClick
)

package com.example.myapplication.laximo

import com.example.myapplication.AppConfig

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.example.myapplication.laximo.model.LaximoImageMapItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private const val MIN_SCHEME_SCALE = 1f
private const val MAX_SCHEME_SCALE = 4.5f
private const val FOCUS_SCHEME_SCALE = 2.2f

private val SelectedZoneFill = Color(0x33F08A24)
private val SelectedBadgeBg = Color(0xFFF08A24)
private val DefaultBadgeBg = Color(0xFF1C3A6E)
private val SelectedBadgeFg = Color(0xFF1B1F27)
private val DefaultBadgeFg = Color.White

/**
 * Схема узла + "горячие" зоны из listImageMapByUnit.
 *
 * Все зоны подсветки и номера рисуются в одном [Canvas] поверх отдельного аппаратного слоя картинки —
 * внутри схемы нет десятков отдельных Box/clickable-узлов, а жесты (пинч вокруг точки между пальцами,
 * сдвиг приближенной схемы, мгновенный тап по номеру и двойной тап для сброса зума) обрабатываются
 * в едином pointerInput без пересоздания скролла у родительского списка.
 *
 * Важно: координаты Laximo (x1..y2) считаются в системе координат исходного файла изображения
 * ([LaximoSchemeSizes]), поэтому ограничение битмапа до [MAX_SCHEME_BITMAP_PX] не сдвигает зоны.
 */
@OptIn(ExperimentalTextApi::class)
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

    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    // Не выше heightFraction экрана: на небольшом телефоне под схемой должен быть виден список деталей
    val schemeHeight = min(heightCap.value, LocalConfiguration.current.screenHeightDp * heightFraction).dp

    var scale by remember(imageUrl) { mutableFloatStateOf(MIN_SCHEME_SCALE) }
    var pan by remember(imageUrl) { mutableStateOf(Offset.Zero) }
    var animJob by remember { mutableStateOf<Job?>(null) }

    // Загрузка картинки: идёт / готово / ошибка; retry — номер попытки («Повторить» грузит заново)
    var imageLoading by remember(imageUrl) { mutableStateOf(true) }
    var imageFailed by remember(imageUrl) { mutableStateOf(false) }
    var retry by remember(imageUrl) { mutableIntStateOf(0) }

    // Исходные размеры оригинального файла схемы (из сниффера заголовка до downsample, иначе — intrinsic drawable)
    var imageSize by remember(imageUrl) { mutableStateOf(LaximoSchemeSizes[imageUrl]) }
    val srcW = remember(mapItems, imageSize) {
        imageSize?.width?.toFloat() ?: max(1f, mapItems.maxOfOrNull { it.x2 }?.toFloat() ?: 1000f)
    }
    val srcH = remember(mapItems, imageSize) {
        imageSize?.height?.toFloat() ?: max(1f, mapItems.maxOfOrNull { it.y2 }?.toFloat() ?: 1000f)
    }

    val dstW = boxSize.width.toFloat()
    val dstH = boxSize.height.toFloat()
    val hasLayout = boxSize.width > 0 && boxSize.height > 0 && !imageLoading && !imageFailed
    val fitScale = if (hasLayout) min(dstW / srcW, dstH / srcH) else 1f
    val offsetX = if (hasLayout) (dstW - srcW * fitScale) / 2f else 0f
    val offsetY = if (hasLayout) (dstH - srcH * fitScale) / 2f else 0f

    val zones = remember(hasLayout, mapItems, fitScale, offsetX, offsetY) {
        if (!hasLayout) emptyList() else buildSchemeZones(mapItems, fitScale, offsetX, offsetY)
    }

    val badgePx = with(density) { 26.dp.toPx() }
    val minBadgePx = with(density) { 24.dp.toPx() }
    val padHPx = with(density) { 4.dp.toPx() }
    val padVPx = with(density) { 2.dp.toPx() }
    val shiftPx = with(density) { 2.dp.toPx() }
    val tapSlopPx = with(density) { 12.dp.toPx() }
    val labelStyle = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()

    val badges = remember(hasLayout, showNumbers, zones, labelStyle, density) {
        if (!hasLayout || !showNumbers || zones.isEmpty()) {
            emptyList()
        } else {
            val centers = zones.map { z ->
                Triple(z.code, z.centerX - shiftPx, z.centerY - shiftPx)
            }
            // Расстояние до ближайшего соседнего значка и размеры текста считаем один раз, а не на каждом кадре
            centers.map { (code, cx, cy) ->
                val near = centers.asSequence()
                    .map { (_, ox, oy) -> hypot(ox - cx, oy - cy) }
                    .filter { it > 0.5f }
                    .minOrNull()
                val layout = measurer.measure(
                    text = code,
                    style = labelStyle,
                    maxLines = 1,
                    softWrap = false
                )
                val w = max(minBadgePx, layout.size.width + padHPx * 2f)
                val h = max(minBadgePx, layout.size.height + padVPx * 2f)
                SchemeBadge(
                    code = code,
                    x = cx,
                    y = cy,
                    near = near,
                    layout = layout,
                    width = w,
                    height = h,
                    rectTopLeft = Offset(-w / 2f, -h / 2f),
                    rectSize = ComposeSize(w, h),
                    cornerRadius = CornerRadius(h / 2f),
                    textTopLeft = Offset(-layout.size.width / 2f, -layout.size.height / 2f)
                )
            }
        }
    }

    val badgeHits = remember(badges) {
        badges.map { b ->
            SchemeBadgeHit(
                code = b.code,
                x = b.x,
                y = b.y,
                halfWidth = b.width / 2f,
                halfHeight = b.height / 2f,
                near = b.near
            )
        }
    }

    fun startAnimateTransform(targetScale: Float, targetPan: Offset) {
        animJob?.cancel()
        val clampedScale = targetScale.coerceIn(MIN_SCHEME_SCALE, MAX_SCHEME_SCALE)
        val clampedPan = clampSchemePan(targetPan, clampedScale, boxSize)
        val startScale = scale
        val startPan = pan
        if (kotlin.math.abs(startScale - clampedScale) < 0.005f && (startPan - clampedPan).getDistance() < 0.5f) {
            scale = clampedScale
            pan = clampedPan
            return
        }
        animJob = scope.launch {
            animate(0f, 1f) { fraction, _ ->
                scale = startScale + (clampedScale - startScale) * fraction
                pan = Offset(
                    startPan.x + (clampedPan.x - startPan.x) * fraction,
                    startPan.y + (clampedPan.y - startPan.y) * fraction
                )
            }
        }
    }

    // При выборе номера фокусируем схему на первой его зоне (если пользователь сам приблизил крупнее — зум не уменьшаем)
    LaunchedEffect(selectedCode, hasLayout) {
        if (!selectedCode.isNullOrBlank() && hasLayout) {
            val zone = zones.firstOrNull { it.code == selectedCode } ?: return@LaunchedEffect
            val targetScale = max(scale, FOCUS_SCHEME_SCALE)
            val targetPan = Offset(
                (dstW / 2f - zone.centerX) * targetScale,
                (dstH / 2f - zone.centerY) * targetScale
            )
            startAnimateTransform(targetScale, targetPan)
        }
    }

    val currentZones by rememberUpdatedState(zones)
    val currentBadgeHits by rememberUpdatedState(badgeHits)
    val currentShowNumbers by rememberUpdatedState(showNumbers)
    val currentOnSelectCode by rememberUpdatedState(onSelectCode)
    val currentOnInteractingChange by rememberUpdatedState(onInteractingChange)

    val imageRequest = remember(imageUrl, retry, context) {
        ImageRequest.Builder(context)
            .data(imageUrl)
            .size(MAX_SCHEME_BITMAP_PX, MAX_SCHEME_BITMAP_PX)
            .precision(Precision.INEXACT)
            .allowRgb565(true)
            .setParameter(LAXIMO_SCHEME_URL_PARAM, imageUrl, memoryCacheKey = null)
            .build()
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(schemeHeight)
            .clip(RectangleShape)
            // Белая подложка: схемы с прозрачным фоном в тёмной теме не читаются
            .background(Color.White)
            .onSizeChanged { boxSize = it }
            .pointerInput(imageUrl) {
                var prevTapTime = 0L
                var prevTapPos = Offset.Zero

                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    val downPos = firstDown.position
                    val downTime = firstDown.uptimeMillis

                    val touchSlop = viewConfiguration.touchSlop
                    val panStartSlop = touchSlop * 0.5f
                    val doubleTapTimeout = viewConfiguration.doubleTapTimeoutMillis
                    val doubleTapSlop = max(48.dp.toPx(), touchSlop * 2f)

                    var transforming = false
                    var delegatedToParent = false
                    var movedBeyondTap = false
                    var interactingReported = false
                    var maxPointers = 1
                    var lastPos = downPos
                    var lastTime = downTime

                    fun reportInteracting(active: Boolean) {
                        if (interactingReported != active) {
                            interactingReported = active
                            currentOnInteractingChange(active)
                        }
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                val up = event.changes.firstOrNull()
                                if (up != null) {
                                    lastPos = up.position
                                    lastTime = up.uptimeMillis
                                    if (up.isConsumed) delegatedToParent = true
                                }
                                break
                            }

                            if (pressed.size > maxPointers) maxPointers = pressed.size
                            if (delegatedToParent) continue

                            if (!transforming && event.changes.any { it.isConsumed }) {
                                delegatedToParent = true
                                movedBeyondTap = true
                                continue
                            }

                            if (pressed.size >= 2) {
                                if (!transforming) {
                                    transforming = true
                                    movedBeyondTap = true
                                    animJob?.cancel()
                                    reportInteracting(true)
                                }
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val prevCentroid = event.calculateCentroid(useCurrent = false)
                                if (zoomChange != 1f || panChange != Offset.Zero) {
                                    val (newScale, newPan) = transformSchemeViewport(
                                        oldScale = scale,
                                        oldPan = pan,
                                        zoomChange = zoomChange,
                                        panChange = panChange,
                                        prevCentroid = prevCentroid,
                                        boxSize = boxSize
                                    )
                                    scale = newScale
                                    pan = newPan
                                }
                                event.changes.forEach { it.consume() }
                            } else {
                                val change = pressed[0]
                                lastPos = change.position
                                lastTime = change.uptimeMillis
                                val distFromDown = (change.position - downPos).getDistance()

                                if (transforming) {
                                    if (scale > 1.01f) {
                                        val panChange = event.calculatePan()
                                        if (panChange != Offset.Zero) {
                                            pan = clampSchemePan(pan + panChange, scale, boxSize)
                                        }
                                    }
                                    if (change.positionChanged()) change.consume()
                                } else if (scale > 1.01f) {
                                    // Приближенную схему двигаем одним пальцем; порог чуть меньше touchSlop списка,
                                    // чтобы родительский LazyColumn никогда не перехватил сдвиг схемы
                                    if (distFromDown > panStartSlop) {
                                        transforming = true
                                        movedBeyondTap = true
                                        animJob?.cancel()
                                        reportInteracting(true)
                                        val delta = change.position - downPos
                                        pan = clampSchemePan(pan + delta, scale, boxSize)
                                        change.consume()
                                    }
                                } else {
                                    // Без приближения вертикальный свайп одним пальцем свободно крутит список под схемой
                                    if (distFromDown > touchSlop) {
                                        movedBeyondTap = true
                                        delegatedToParent = true
                                    }
                                }
                            }
                        }
                    } finally {
                        reportInteracting(false)
                    }

                    if (!transforming && !delegatedToParent && !movedBeyondTap && maxPointers == 1 && boxSize.width > 0 && boxSize.height > 0) {
                        val isDoubleTap = prevTapTime > 0L &&
                            (downTime - prevTapTime) in 1..doubleTapTimeout &&
                            (lastPos - prevTapPos).getDistance() <= doubleTapSlop

                        val layerPoint = screenToSchemeLayer(lastPos, boxSize, scale, pan)
                        val hitCode = hitTestSchemeCode(
                            layerPoint = layerPoint,
                            zones = currentZones,
                            badgeHits = if (currentShowNumbers) currentBadgeHits else emptyList(),
                            scale = scale,
                            badgePx = badgePx,
                            screenSlopPx = tapSlopPx
                        )

                        if (isDoubleTap) {
                            prevTapTime = 0L
                            if (scale > 1.01f) {
                                startAnimateTransform(MIN_SCHEME_SCALE, Offset.Zero)
                            } else if (hitCode == null) {
                                val (zoomedScale, zoomedPan) = transformSchemeViewport(
                                    oldScale = scale,
                                    oldPan = pan,
                                    zoomChange = FOCUS_SCHEME_SCALE,
                                    panChange = Offset.Zero,
                                    prevCentroid = lastPos,
                                    boxSize = boxSize
                                )
                                startAnimateTransform(zoomedScale, zoomedPan)
                            } else {
                                currentOnSelectCode(hitCode)
                            }
                        } else {
                            prevTapTime = lastTime
                            prevTapPos = lastPos
                            if (hitCode != null) {
                                currentOnSelectCode(hitCode)
                            }
                        }
                    }
                }
            }
    ) {
        // Слой 1: сама картинка схемы. Её DisplayList не переписывается при зуме/пане/выборе номера —
        // на GPU меняется только матрица graphicsLayer.
        key(retry) {
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = pan.x
                        translationY = pan.y
                        scaleX = scale
                        scaleY = scale
                    },
                contentScale = ContentScale.Fit,
                onLoading = {
                    imageLoading = true
                    imageFailed = false
                },
                onSuccess = { state ->
                    val original = LaximoSchemeSizes[imageUrl]
                    if (original != null) {
                        imageSize = original
                    } else {
                        val d = state.result.drawable
                        if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                            imageSize = IntSize(d.intrinsicWidth, d.intrinsicHeight)
                        }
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

        // Слой 2: подсветка выбранных зон и значки номеров в одном Canvas с собственным graphicsLayer
        if (hasLayout && zones.isNotEmpty()) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = pan.x
                        translationY = pan.y
                        scaleX = scale
                        scaleY = scale
                    }
            ) {
                if (!selectedCode.isNullOrBlank()) {
                    zones.forEach { z ->
                        if (z.code == selectedCode) {
                            drawRect(
                                color = SelectedZoneFill,
                                topLeft = Offset(z.left, z.top),
                                size = ComposeSize(z.width, z.height)
                            )
                        }
                    }
                }

                if (showNumbers && badges.isNotEmpty()) {
                    val s = scale
                    val inverse = (1f / s).coerceIn(0.6f, 1f)
                    badges.forEach { b ->
                        // Теснота считается в экранных пикселях (near * s), поэтому при приближении значки расходятся
                        val crowd = if (b.near == null) 1f else (b.near * s / badgePx).coerceIn(0.55f, 1f)
                        val badgeScale = inverse * crowd
                        val selected = !selectedCode.isNullOrBlank() && b.code == selectedCode
                        val bg = if (selected) SelectedBadgeBg else DefaultBadgeBg
                        val fg = if (selected) SelectedBadgeFg else DefaultBadgeFg
                        withTransform({
                            translate(b.x, b.y)
                            scale(badgeScale, badgeScale, Offset.Zero)
                        }) {
                            drawRoundRect(
                                color = bg,
                                topLeft = b.rectTopLeft,
                                size = b.rectSize,
                                cornerRadius = b.cornerRadius
                            )
                            drawText(
                                textLayoutResult = b.layout,
                                color = fg,
                                topLeft = b.textTopLeft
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
                Text(AppConfig.text("laximo.scheme_error", "Не удалось загрузить схему"), color = SelectedBadgeFg)
                Button(onClick = {
                    imageFailed = false
                    imageLoading = true
                    retry++
                }) { Text(AppConfig.text("common.retry", "Повторить")) }
            }
        }
    }
}

/** Прямоугольник горячей зоны на схеме в координатах вписанного изображения (при scale = 1, pan = 0). */
internal data class SchemeZone(
    val code: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val area: Float get() = width * height
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun contains(p: Offset): Boolean = p.x in left..right && p.y in top..bottom

    fun distanceTo(p: Offset): Float {
        val dx = when {
            p.x < left -> left - p.x
            p.x > right -> p.x - right
            else -> 0f
        }
        val dy = when {
            p.y < top -> top - p.y
            p.y > bottom -> p.y - bottom
            else -> 0f
        }
        return hypot(dx, dy)
    }
}

/** Геометрия значка номера без TextLayoutResult — для быстрого расчёта попадания пальца и юнит-тестов. */
internal data class SchemeBadgeHit(
    val code: String,
    val x: Float,
    val y: Float,
    val halfWidth: Float,
    val halfHeight: Float,
    val near: Float?
) {
    fun badgeScaleAt(zoom: Float, badgePx: Float): Float {
        val inverse = (1f / zoom).coerceIn(0.6f, 1f)
        val crowd = if (near == null || badgePx <= 0f) 1f else (near * zoom / badgePx).coerceIn(0.55f, 1f)
        return inverse * crowd
    }
}

/** Готовый к отрисовке значок номера: текст измерен заранее, смещения относительно центра посчитаны один раз. */
private data class SchemeBadge(
    val code: String,
    val x: Float,
    val y: Float,
    val near: Float?,
    val layout: TextLayoutResult,
    val width: Float,
    val height: Float,
    val rectTopLeft: Offset,
    val rectSize: ComposeSize,
    val cornerRadius: CornerRadius,
    val textTopLeft: Offset
)

internal fun buildSchemeZones(
    mapItems: List<LaximoImageMapItem>,
    fitScale: Float,
    offsetX: Float,
    offsetY: Float
): List<SchemeZone> = mapItems.mapNotNull { item ->
    val code = item.code?.trim().orEmpty()
    if (code.isEmpty()) return@mapNotNull null
    val rawL = min(item.x1, item.x2) * fitScale + offsetX
    val rawT = min(item.y1, item.y2) * fitScale + offsetY
    val rawR = max(item.x1, item.x2) * fitScale + offsetX
    val rawB = max(item.y1, item.y2) * fitScale + offsetY
    SchemeZone(
        code = code,
        left = rawL,
        top = rawT,
        right = max(rawL + 1f, rawR),
        bottom = max(rawT + 1f, rawB)
    )
}

/** Сдвиг не дальше краёв увеличенной картинки: без приближения она стоит ровно по центру. */
internal fun clampSchemePan(pan: Offset, scale: Float, boxSize: IntSize): Offset {
    val extra = (scale - 1f).coerceAtLeast(0f) / 2f
    if (extra <= 0f) return Offset.Zero
    val maxX = boxSize.width * extra
    val maxY = boxSize.height * extra
    return Offset(pan.x.coerceIn(-maxX, maxX), pan.y.coerceIn(-maxY, maxY))
}

/** Перевод экранной точки касания во внутренние координаты незумленного слоя схемы. */
internal fun screenToSchemeLayer(screen: Offset, boxSize: IntSize, scale: Float, pan: Offset): Offset {
    val s = scale.coerceAtLeast(0.001f)
    val cx = boxSize.width / 2f
    val cy = boxSize.height / 2f
    return Offset(
        x = (screen.x - cx - pan.x) / s + cx,
        y = (screen.y - cy - pan.y) / s + cy
    )
}

/**
 * Пинч-зум вокруг точки между пальцами ([prevCentroid]) + сдвиг [panChange]:
 * точка схемы под пальцами остаётся под пальцами, а не уплывает к центру блока.
 */
internal fun transformSchemeViewport(
    oldScale: Float,
    oldPan: Offset,
    zoomChange: Float,
    panChange: Offset,
    prevCentroid: Offset,
    boxSize: IntSize,
    minScale: Float = MIN_SCHEME_SCALE,
    maxScale: Float = MAX_SCHEME_SCALE
): Pair<Float, Offset> {
    val safeOld = oldScale.coerceAtLeast(0.001f)
    val newScale = (safeOld * zoomChange).coerceIn(minScale, maxScale)
    val ratio = newScale / safeOld
    val center = Offset(boxSize.width / 2f, boxSize.height / 2f)
    val anchor = if (prevCentroid != Offset.Unspecified && prevCentroid.x.isFinite() && prevCentroid.y.isFinite()) {
        prevCentroid
    } else {
        center
    }
    val rawPan = (anchor + panChange) - center - (anchor - center - oldPan) * ratio
    return newScale to clampSchemePan(rawPan, newScale, boxSize)
}

/**
 * Определяет номер детали по точке касания в координатах слоя схемы:
 * 1) прямое попадание в видимую пилюлю значка номера (ближайший центр);
 * 2) прямое попадание в прямоугольник зоны (если зоны вложены — выбираем самую маленькую по площади);
 * 3) небольшой экранный допуск [screenSlopPx] для мелких номеров на плотных схемах.
 */
internal fun hitTestSchemeCode(
    layerPoint: Offset,
    zones: List<SchemeZone>,
    badgeHits: List<SchemeBadgeHit>,
    scale: Float,
    badgePx: Float,
    screenSlopPx: Float
): String? {
    if (zones.isEmpty() && badgeHits.isEmpty()) return null

    val safeScale = scale.coerceAtLeast(1f)
    var bestBadgeCode: String? = null
    var bestBadgeCenterDist = Float.MAX_VALUE
    var nearestCode: String? = null
    var nearestEdgeDist = Float.MAX_VALUE
    val layerSlop = (screenSlopPx / safeScale).coerceAtLeast(0f)

    for (b in badgeHits) {
        val bs = b.badgeScaleAt(safeScale, badgePx)
        val hw = b.halfWidth * bs
        val hh = b.halfHeight * bs
        val dx = kotlin.math.abs(layerPoint.x - b.x)
        val dy = kotlin.math.abs(layerPoint.y - b.y)
        if (dx <= hw && dy <= hh) {
            val centerDist = hypot(dx, dy)
            if (centerDist < bestBadgeCenterDist) {
                bestBadgeCenterDist = centerDist
                bestBadgeCode = b.code
            }
        } else if (layerSlop > 0f) {
            val edgeDist = hypot((dx - hw).coerceAtLeast(0f), (dy - hh).coerceAtLeast(0f))
            if (edgeDist <= layerSlop && edgeDist < nearestEdgeDist) {
                nearestEdgeDist = edgeDist
                nearestCode = b.code
            }
        }
    }
    if (bestBadgeCode != null) return bestBadgeCode

    var bestZone: SchemeZone? = null
    for (z in zones) {
        if (z.contains(layerPoint)) {
            if (bestZone == null || z.area < bestZone.area) {
                bestZone = z
            }
        } else if (layerSlop > 0f) {
            val edgeDist = z.distanceTo(layerPoint)
            if (edgeDist <= layerSlop && edgeDist < nearestEdgeDist) {
                nearestEdgeDist = edgeDist
                nearestCode = z.code
            }
        }
    }
    return bestZone?.code ?: nearestCode
}

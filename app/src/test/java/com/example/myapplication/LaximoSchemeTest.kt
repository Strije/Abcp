package com.example.myapplication

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.example.myapplication.laximo.SchemeBadgeHit
import com.example.myapplication.laximo.buildSchemeZones
import com.example.myapplication.laximo.clampSchemePan
import com.example.myapplication.laximo.hitTestSchemeCode
import com.example.myapplication.laximo.model.LaximoImageMapItem
import com.example.myapplication.laximo.screenToSchemeLayer
import com.example.myapplication.laximo.transformSchemeViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.min

class LaximoSchemeTest {

    @Test
    fun zonesStayAlignedWithOriginalDimensionsWhenBitmapIsDownsampled() {
        // Оригинал схемы 4000x3000 вписан в окно 1000x900 (fitScale = 0.25, по высоте отступ 75 px сверху и снизу)
        val origW = 4000f
        val origH = 3000f
        val dstW = 1000f
        val dstH = 900f
        val fitScale = min(dstW / origW, dstH / origH)
        val offsetX = (dstW - origW * fitScale) / 2f
        val offsetY = (dstH - origH * fitScale) / 2f

        val zones = buildSchemeZones(
            listOf(LaximoImageMapItem(x1 = 2000, y1 = 1500, x2 = 2200, y2 = 1600, code = "12")),
            fitScale = fitScale,
            offsetX = offsetX,
            offsetY = offsetY
        )

        assertEquals(1, zones.size)
        val z = zones.single()
        assertEquals("12", z.code)
        assertEquals(500f, z.left, 0.01f)
        assertEquals(550f, z.right, 0.01f)
        assertEquals(450f, z.top, 0.01f)
        assertEquals(475f, z.bottom, 0.01f)
    }

    @Test
    fun pinchZoomKeepsPointUnderFingersStationary() {
        val box = IntSize(1000, 800)
        val centroid = Offset(320f, 260f)
        val oldScale = 1.4f
        val oldPan = Offset(40f, -30f)

        val beforePoint = screenToSchemeLayer(centroid, box, oldScale, oldPan)
        val (newScale, newPan) = transformSchemeViewport(
            oldScale = oldScale,
            oldPan = oldPan,
            zoomChange = 1.8f,
            panChange = Offset.Zero,
            prevCentroid = centroid,
            boxSize = box
        )
        val afterPoint = screenToSchemeLayer(centroid, box, newScale, newPan)

        assertEquals(2.52f, newScale, 0.001f)
        assertEquals(beforePoint.x, afterPoint.x, 0.05f)
        assertEquals(beforePoint.y, afterPoint.y, 0.05f)
    }

    @Test
    fun clampPanLocksUnzoomedSchemeAndBoundsZoomedScheme() {
        val box = IntSize(600, 400)
        assertEquals(Offset.Zero, clampSchemePan(Offset(120f, -80f), scale = 1f, boxSize = box))

        // При scale = 2f максимальный сдвиг: ±300 по X и ±200 по Y
        val clamped = clampSchemePan(Offset(500f, -350f), scale = 2f, boxSize = box)
        assertEquals(300f, clamped.x, 0.01f)
        assertEquals(-200f, clamped.y, 0.01f)
    }

    @Test
    fun hitTestPrefersSmallestNestedZoneAndSupportsZoomedCoordinates() {
        val box = IntSize(1000, 800)
        val zones = buildSchemeZones(
            listOf(
                // Большая рамка узла в сборе
                LaximoImageMapItem(x1 = 100, y1 = 100, x2 = 500, y2 = 500, code = "1"),
                // Мелкая деталь внутри этой рамки (порядок в ответе каталога — перед рамкой или после неё)
                LaximoImageMapItem(x1 = 240, y1 = 240, x2 = 280, y2 = 280, code = "14")
            ),
            fitScale = 1f,
            offsetX = 0f,
            offsetY = 0f
        )

        // Прямое попадание во вложенную деталь — выбирается мелкая деталь "14", а не общая рамка "1"
        assertEquals(
            "14",
            hitTestSchemeCode(
                layerPoint = Offset(260f, 260f),
                zones = zones,
                badgeHits = emptyList(),
                scale = 1f,
                badgePx = 26f,
                screenSlopPx = 12f
            )
        )

        // Схема приближена в 2.5 раза и сдвинута: экранное нажатие переводится в ту же точку (260, 260)
        val scale = 2.5f
        val pan = Offset(150f, -100f)
        val center = Offset(box.width / 2f, box.height / 2f)
        val screenTap = (Offset(260f, 260f) - center) * scale + center + pan
        val mapped = screenToSchemeLayer(screenTap, box, scale, pan)

        assertEquals(
            "14",
            hitTestSchemeCode(
                layerPoint = mapped,
                zones = zones,
                badgeHits = emptyList(),
                scale = scale,
                badgePx = 26f,
                screenSlopPx = 12f
            )
        )
    }

    @Test
    fun hitTestMatchesBadgePillAndSlopButIgnoresFarTap() {
        val zones = buildSchemeZones(
            listOf(LaximoImageMapItem(x1 = 200, y1 = 200, x2 = 206, y2 = 206, code = "8")),
            fitScale = 1f,
            offsetX = 0f,
            offsetY = 0f
        )
        val badges = listOf(
            SchemeBadgeHit(code = "8", x = 201f, y = 201f, halfWidth = 14f, halfHeight = 12f, near = null)
        )

        // Точка вне крошечной зоны 6x6, но внутри пилюли значка 28x24
        assertEquals(
            "8",
            hitTestSchemeCode(
                layerPoint = Offset(212f, 201f),
                zones = zones,
                badgeHits = badges,
                scale = 1f,
                badgePx = 26f,
                screenSlopPx = 12f
            )
        )

        // Лёгкий промах в пределах допуска 12 px рядом со значком
        assertEquals(
            "8",
            hitTestSchemeCode(
                layerPoint = Offset(222f, 201f),
                zones = zones,
                badgeHits = badges,
                scale = 1f,
                badgePx = 26f,
                screenSlopPx = 12f
            )
        )

        // Далёкое нажатие по пустому полю схемы
        assertNull(
            hitTestSchemeCode(
                layerPoint = Offset(400f, 400f),
                zones = zones,
                badgeHits = badges,
                scale = 1f,
                badgePx = 26f,
                screenSlopPx = 12f
            )
        )
    }
}

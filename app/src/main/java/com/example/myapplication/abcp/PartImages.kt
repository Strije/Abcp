package com.example.myapplication.abcp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.myapplication.AppConfig
import com.example.myapplication.server.AppServer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Общий кэш фото деталей по «бренд|номер». Один и тот же для выдачи, корзины и заказов:
 * как только фото приходят из /v1/images (или из предложения ABCP), PartPhotoButton сам меняет камеру на фото.
 * Сейчас /v1/images отдаёт пусто (лимит articles/info), но кнопка уже готова к появлению фото.
 */
object PartImages {
    private val cache = mutableStateMapOf<String, List<String>>()
    private val tried = mutableSetOf<String>()
    private val mutex = Mutex()

    fun key(brand: String, number: String) = "${brand.trim()}|${number.trim()}"

    fun get(brand: String, number: String): List<String> =
        if (brand.isBlank() || number.isBlank()) emptyList() else cache[key(brand, number)].orEmpty()

    fun put(brand: String, number: String, urls: List<String>) {
        if (brand.isBlank() || number.isBlank() || urls.isEmpty()) return
        val k = key(brand, number)
        cache[k] = urls
        tried += k
    }

    fun putAll(map: Map<String, List<String>>) {
        map.forEach { (k, urls) ->
            if (urls.isNotEmpty()) {
                cache[k] = urls
                tried += k
            }
        }
    }

    fun rememberOffers(offers: List<Offer>) {
        offers.forEach { put(it.brand, it.number, it.images) }
    }

    /** Догрузить фото для списка позиций: один запрос на все новые «бренд|номер», пустой ответ запоминаем до перезапуска. */
    suspend fun ensureAll(server: AppServer, items: List<Pair<String, String>>) {
        if (!server.enabled) return
        val need = items.filter { it.first.isNotBlank() && it.second.isNotBlank() }
            .distinctBy { key(it.first, it.second) }
            .filter { key(it.first, it.second).let { k -> !cache.containsKey(k) && k !in tried } }
        if (need.isEmpty()) return
        mutex.withLock {
            val res = runCatching { server.images(need) }.getOrNull() ?: return
            need.forEach { (b, n) -> tried += key(b, n) }
            putAll(res)
        }
    }
}

/** Фото детали, а пока его нет — та же кнопка с камерой, что в выдаче (Яндекс/Google). */
@Composable
fun PartPhotoButton(brand: String, number: String, size: Dp = 48.dp) {
    val images = PartImages.get(brand, number)
    if (images.isEmpty()) {
        PhotoSearchButton(brand, number)
        return
    }
    var viewer by remember { mutableStateOf<List<String>?>(null) }
    Box(
        Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(Color.White)
            .clickable(
                onClickLabel = AppConfig.text("common.photo_open", "Открыть фото"),
                role = Role.Button
            ) { viewer = images },
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = images.first(),
            contentDescription = AppConfig.text("common.photo", "Фото"),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
        )
    }
    viewer?.let { ImageViewer(it) { viewer = null } }
}

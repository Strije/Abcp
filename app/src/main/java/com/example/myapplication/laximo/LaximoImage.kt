package com.example.myapplication.laximo

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.unit.IntSize
import coil.ImageLoader
import coil.decode.Decoder
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.fetch.SourceResult
import coil.request.Options

/**
 * Утилиты для картинок Laximo.
 * Laximo поддерживает size: 150,175,200,225,250 или source (оригинал).
 */
object LaximoImageSize {
    const val P150 = "150"
    const val P175 = "175"
    const val P200 = "200"
    const val P225 = "225"
    const val P250 = "250"
    const val SOURCE = "source"
}

/** Параметр запроса Coil для схем узлов: по нему сниффер запоминает исходный размер файла до downsample. */
internal const val LAXIMO_SCHEME_URL_PARAM = "laximo_scheme_url"

/** Верхний предел текстуры схемы в памяти/GPU: чёткость сохраняется и при зуме, а гигантские схемы не тормозят кадр. */
internal const val MAX_SCHEME_BITMAP_PX = 2560

/**
 * Исходные размеры схем Laximo (в пикселях оригинального файла с сервера).
 * Координаты горячих зон (x1..y2) из listImageMapByUnit заданы именно в этой системе координат,
 * поэтому даже если Coil декодировал уменьшенный битмап (≤ [MAX_SCHEME_BITMAP_PX]), разметка зон не сдвигается.
 */
internal object LaximoSchemeSizes {
    private val cache = LruCache<String, IntSize>(128)

    @Synchronized
    operator fun get(url: String): IntSize? = cache.get(url)

    @Synchronized
    fun record(url: String, size: IntSize) {
        if (url.isNotBlank() && size.width > 0 && size.height > 0) {
            cache.put(url, size)
        }
    }
}

/**
 * Подсматривает заголовок файла схемы через peek() без потребления потока и без декодирования пикселей,
 * сохраняет истинный размер оригинала в [LaximoSchemeSizes] и возвращает null, чтобы само декодирование
 * выполнил штатный декодер Coil с subsampling и RGB_565 / hardware bitmap.
 */
internal class LaximoBoundsSnifferFactory : Decoder.Factory {
    override fun create(result: SourceResult, options: Options, imageLoader: ImageLoader): Decoder? {
        val url = options.parameters.value<String>(LAXIMO_SCHEME_URL_PARAM) ?: return null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            result.source.source().peek().inputStream().use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                LaximoSchemeSizes.record(url, IntSize(bounds.outWidth, bounds.outHeight))
            }
        }
        return null
    }
}

/** Единый ImageLoader приложения: общий кэш памяти/диска, поддержка GIF-схем Laximo и сниффер размеров. */
fun buildAppImageLoader(context: Context): ImageLoader =
    ImageLoader.Builder(context.applicationContext)
        .components {
            add(LaximoBoundsSnifferFactory())
            if (Build.VERSION.SDK_INT >= 28) {
                add(ImageDecoderDecoder.Factory())
            } else {
                add(GifDecoder.Factory())
            }
        }
        .build()

fun resolveLaximoImageUrl(raw: String?, size: String = LaximoImageSize.P250): String? {
    val s = raw?.trim().orEmpty()
    if (s.isBlank()) return null
    if (s.contains("{image}")) return null

    var url = s.replace("%size%", size)

    // make absolute for ws.laximo.ru
    if (url.startsWith("//")) url = "https:$url"
    if (url.startsWith("/")) url = "https://ws.laximo.ru$url"

    return url
}

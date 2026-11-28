package com.example.myapplication.ui.dynamic

import android.content.Context
import com.example.myapplication.server.ServerAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Экраны с сервера: GET /v1/ui/{имя} (app/ui_screens.py на нашем сервере).
 * Последняя удачная копия лежит в SharedPreferences — без сети экран всё равно откроется.
 * Ошибка, 404 или мусор в ответе не стирают кэш: показываем то, что уже было.
 */
object UiScreens {
    private const val PREFS = "ui_screens"
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    fun validName(name: String): Boolean = UiScreenParser.validName(name)

    /** Встроенные экраны, которым сервер не нужен (проверка avtodrug92://ui/demo). */
    fun local(name: String): UiScreen? = if (name == "demo") demoUiScreen() else null

    /** Последняя удачная копия — показываем сразу, пока в фоне грузим свежую. */
    fun cached(ctx: Context, name: String): UiScreen? {
        if (!validName(name)) return null
        val raw = prefs(ctx).getString(key(name), null) ?: return null
        return UiScreenParser.parse(raw)
    }

    /** Свежий экран с сервера; null — нет сети, 404 или ответ не по схеме (остаётся кэш). */
    suspend fun load(ctx: Context, name: String): UiScreen? = withContext(Dispatchers.IO) {
        if (!validName(name) || name == "demo") return@withContext null
        try {
            val request = Request.Builder().url("${ServerAddress.current}/v1/ui/$name").get().build()
            http.newCall(request).execute().use { r ->
                if (!r.isSuccessful) return@withContext null
                if ((r.body?.contentLength() ?: 0) > UiScreenParser.MAX_BYTES) return@withContext null
                val body = r.body?.string().orEmpty()
                if (body.length > UiScreenParser.MAX_BYTES) return@withContext null
                val screen = UiScreenParser.parse(body) ?: return@withContext null
                prefs(ctx).edit().putString(key(name), body).apply()
                screen
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun key(name: String) = "screen_$name"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

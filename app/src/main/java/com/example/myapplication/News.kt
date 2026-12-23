package com.example.myapplication

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.myapplication.ui.theme.AvtodrugTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Новости и акции на главной — страницы сайта avtodrug92.ru/news1…news4.
 * На странице в ABCP кладётся HTML-фрагмент (картинка, заголовок, текст) в режиме «без шаблона»:
 * тогда страница отдаёт только его, и приложение показывает его карточкой.
 * Страницы, которые отдают сайт целиком (пустые/с шаблоном), пропускаются.
 */
object News {
    const val BASE = "https://avtodrug92.ru/"
    val pages = (1..4).map { "${BASE}news$it" }

    private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

    data class Item(val url: String, val html: String)

    /** Заголовок новости из HTML-фрагмента (первый h1–h3) — для озвучки карточки в TalkBack. */
    fun titleOf(html: String): String {
        val raw = Regex("<h[1-3][^>]*>(.*?)</h[1-3]>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)?.groupValues?.getOrNull(1)
            ?: return ""
        return raw.replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&laquo;", "«").replace("&raquo;", "»")
            .replace("&mdash;", "—").replace("&ndash;", "–").replace("&amp;", "&")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /** Сколько живёт загруженный список: при каждом возврате на главную заново не запрашиваем */
    private const val CACHE_MS = 15L * 60 * 1000

    /** Последний загруженный список и когда он загружен (в памяти, до выгрузки приложения) */
    @Volatile private var cache: Pair<Long, List<Item>>? = null

    /** Последний загруженный список, даже устаревший: показываем сразу, чтобы блок не «прыгал». */
    fun last(): List<Item> = cache?.second.orEmpty()

    /** Список свежий (моложе 15 минут) — запрашивать заново не нужно. */
    fun isFresh(now: Long = System.currentTimeMillis()): Boolean =
        cache?.let { now - it.first in 0 until CACHE_MS } == true

    suspend fun load(): List<Item> = coroutineScope {
        val items = pages.map { url -> async { loadOne(url) } }.awaitAll().filterNotNull()
        // Пустой ответ не запоминаем: это может быть обрыв связи — в следующий раз попробуем ещё
        if (items.isNotEmpty()) cache = System.currentTimeMillis() to items
        items
    }

    /** Одна страница новости; null — нет сети или новость туда не положена. */
    suspend fun loadOne(url: String): Item? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val body = r.body?.string().orEmpty().trim()
                // Страница целиком с оформлением сайта — значит, новость туда не положена
                val isWholeSite = body.contains("<body class=", ignoreCase = true) && body.length > 20_000
                if (r.isSuccessful && body.isNotBlank() && !isWholeSite) Item(url, body) else null
            }
        }.getOrNull()
    }

    /** Фрагмент со страницы → полноценный документ под ширину телефона. */
    fun wrap(fragment: String, dark: Boolean): String {
        val fg = if (dark) "#E8EAF0" else "#1B1F27"
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
 html,body{margin:0;padding:0;background:transparent;color:$fg;font-family:sans-serif;font-size:15px;line-height:1.45}
 body{padding:12px;box-sizing:border-box}
 img{max-width:100%;height:auto;border-radius:10px;display:block}
 h1,h2,h3{margin:.3em 0;line-height:1.2}
 a{color:#F08A24}
</style></head><body>$fragment</body></html>"""
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun newsWebView(ctx: Context, html: String, dark: Boolean, interactive: Boolean, textZoom: Int = 100): WebView =
    WebView(ctx).apply {
        setBackgroundColor(0)
        settings.javaScriptEnabled = false
        settings.textZoom = textZoom   // WebView не следует за системным шрифтом сам — задаём масштаб явно
        isVerticalScrollBarEnabled = interactive
        webViewClient = object : WebViewClient() {
            // Ссылки из новости открываем в браузере, а не внутри карточки
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                com.example.myapplication.ui.openExternal(ctx, Intent(Intent.ACTION_VIEW, request.url))
                return true
            }
        }
        loadDataWithBaseURL(News.BASE, News.wrap(html, dark), "text/html", "utf-8", null)
    }

/** Карусель новостей на главной. Пока новостей нет — блок не показывается. */
@Composable
fun NewsCarousel() {
    val ctx = LocalContext.current
    // Сразу — из памяти; запрос — только если списку больше 15 минут (не удался — остаётся прежний)
    var items by remember { mutableStateOf(News.last()) }
    LaunchedEffect(Unit) {
        if (!News.isFresh()) {
            val fresh = runCatching { News.load() }.getOrDefault(emptyList())
            if (fresh.isNotEmpty() || items.isEmpty()) items = fresh
        }
    }
    if (items.isEmpty()) return
    val dark = androidx.compose.foundation.isSystemInDarkTheme()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(AppConfig.text("news.title", "Новости и акции"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            lazyItems(items, key = { it.url }) { item ->
                Card(
                    Modifier.then(if (items.size == 1) Modifier.fillMaxWidth() else Modifier.width(280.dp))
                        .height(190.dp),
                    shape = MaterialTheme.shapes.large
                ) {
                    Box(Modifier.fillMaxSize()) {
                        // LazyRow: WebView создаётся только для видимых карточек (было 4 сразу), а не для всего ряда.
                        // Ключ по html и теме пересоздаёт AndroidView, когда список обновился или переключилась тема.
                        key(item.url, item.html, dark) {
                            AndroidView(
                                factory = { newsWebView(it, item.html, dark, interactive = false) },
                                modifier = Modifier.fillMaxSize().clearAndSetSemantics {}
                            )
                        }
                        // Прозрачный слой сверху: нажатие открывает новость целиком.
                        // Для TalkBack — роль кнопки и подпись (заголовок новости или «Новость или акция»)
                        val newsTitle = remember(item.html) {
                            News.titleOf(item.html).ifBlank { AppConfig.text("news.item_default", "Новость или акция") }
                        }
                        Box(
                            Modifier.matchParentSize()
                                .clickable(
                                    onClickLabel = AppConfig.text("news.open", "Открыть новость"),
                                    role = Role.Button
                                ) {
                                    ctx.startActivity(
                                        Intent(ctx, NewsActivity::class.java)
                                            .putExtra(NewsActivity.EXTRA_URL, item.url)
                                            .putExtra(NewsActivity.EXTRA_HTML, item.html)
                                    )
                                }
                                .semantics { contentDescription = newsTitle }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
class NewsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        setContent {
            AvtodrugTheme {
                val dark = androidx.compose.foundation.isSystemInDarkTheme()
                val zoom = (LocalDensity.current.fontScale * 100f).toInt().coerceIn(100, 200)
                // По ссылке avtodrug92://news/N приходит только адрес — страницу догружаем сами
                var html by remember { mutableStateOf(intent.getStringExtra(EXTRA_HTML).orEmpty()) }
                if (html.isBlank() && url.isNotBlank()) LaunchedEffect(url) {
                    val item = News.loadOne(url)
                    if (item != null) html = item.html
                    else {
                        com.example.myapplication.ui.openExternal(this@NewsActivity, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        finish()
                    }
                }
                Scaffold(
                    topBar = {
                        TopAppBar(
                            navigationIcon = { com.example.myapplication.ui.BackButton() },
                            title = {
                                Text(
                                    AppConfig.text("news.title", "Новости и акции"),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            },
                            actions = {
                                // Кнопка «На сайте» включается/выключается на сервере: flags.news_site_button
                                if (url.isNotBlank() && AppConfig.flag("news_site_button", true)) TextButton(onClick = {
                                    com.example.myapplication.ui.openExternal(this@NewsActivity, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                }) { Text(AppConfig.text("news.on_site", "На сайте")) }
                            }
                        )
                    }
                ) { padding ->
                    if (html.isBlank()) Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                        com.example.myapplication.ui.LoadingState(AppConfig.text("news.loading", "Загружаем новости…"))
                    } else key(html, dark, zoom) {
                        AndroidView(
                            factory = { newsWebView(it, html, dark, interactive = true, textZoom = zoom) },
                            modifier = Modifier.padding(padding).fillMaxSize()
                        )
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_HTML = "extra_html"
    }
}

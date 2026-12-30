package com.example.myapplication

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import com.example.myapplication.ui.BackButton
import com.example.myapplication.ui.ErrorState
import com.example.myapplication.ui.LoadingState
import com.example.myapplication.ui.openExternal
import com.example.myapplication.ui.theme.AvtodrugTheme

/**
 * Универсальная веб-оболочка: avtodrug92://web/<имя>.
 * Карта адресов лежит в /v1/app-config (web_screens), поэтому экраны добавляются и убираются
 * строкой конфига без релиза. avtodrug92://kirill — алиас на web/kirill (consult_url как запасной адрес).
 * Ссылки avtodrug92:// внутри страницы открываются в приложении, внешние https — в браузере.
 */
@OptIn(ExperimentalMaterial3Api::class)
class WebScreenActivity : ComponentActivity() {

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().trim()

        setContent {
            AvtodrugTheme {
                val ctx = LocalContext.current
                // Адрес и заголовок читаем из состояния AppConfig: настройки могли ещё не прийти при запуске
                // или обновиться позже — экран подхватит актуальный адрес сам
                val url = AppConfig.webScreens[name]
                    ?: if (name == "kirill") AppConfig.consultUrl else ""
                val title = AppConfig.text(
                    "web_screen.title.$name",
                    if (name == "kirill") AppConfig.text("kirill.title", "Кирилл · подбор деталей")
                    else AppConfig.text("web_screen.title", "Автодруг92")
                )
                var loading by remember { mutableStateOf(false) }
                var failed by remember { mutableStateOf(false) }
                val loadedUrl = remember { mutableStateOf("") }
                val web = remember {
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val target = request.url.toString()
                                if (target.startsWith("${DeepLink.SCHEME}://")) {
                                    DeepLink.parse(target)?.let { DeepLink.open(this@WebScreenActivity, it, withHome = false) }
                                    return true
                                }
                                val ownHost = android.net.Uri.parse(loadedUrl.value).host
                                if (request.url.host != ownHost) {
                                    openExternal(this@WebScreenActivity, android.content.Intent(android.content.Intent.ACTION_VIEW, request.url))
                                    return true
                                }
                                return false
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                loading = true
                                failed = false
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                loading = false
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) {
                                    failed = true
                                    loading = false
                                }
                            }
                        }
                    }
                }
                LaunchedEffect(url) {
                    if (url.isNotBlank()) {
                        loading = true
                        failed = false
                        loadedUrl.value = url
                        web.loadUrl(url)
                    } else {
                        loading = false
                        // Адреса ещё нет: настройки могли не загрузиться — перечитываем (повтор не чаще бэкоффа)
                        AppConfig.refresh(force = true)
                    }
                }
                Scaffold(
                    topBar = {
                        TopAppBar(
                            navigationIcon = { BackButton() },
                            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        )
                    }
                ) { padding ->
                    if (url.isBlank()) {
                        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                            ErrorState(
                                AppConfig.text("web_screen.unavailable", "Этот экран пока недоступен. Попробуйте позже."),
                                onRetry = { AppConfig.refresh(force = true) }
                            )
                        }
                    } else Box(Modifier.padding(padding).fillMaxSize()) {
                        AndroidView(factory = { web }, modifier = Modifier.fillMaxSize())
                        if (loading && !failed) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                LoadingState(AppConfig.text("web_screen.loading", "Загружаем…"))
                            }
                        }
                        if (failed) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                ErrorState(
                                    AppConfig.text("web_screen.error", "Не удалось загрузить экран. Проверьте интернет и попробуйте ещё раз."),
                                    onRetry = { failed = false; loading = true; web.reload() }
                                )
                            }
                        }
                    }
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = finish()
        })
    }

    companion object {
        const val EXTRA_NAME = "extra_web_screen"
    }
}

package com.example.myapplication

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.myapplication.ui.ErrorState
import com.example.myapplication.ui.theme.AvtodrugTheme
import com.google.gson.Gson
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope

/**
 * Чат с менеджером: онлайн-чат открытой линии Битрикс24 (тот же, что на сайте, сообщения идут в CRM).
 * Страницу Битрикса приводим к виду приложения (без их шапки и обоев), а вошедшему клиенту анкету
 * «Как к Вам обращаться» не показываем — имя и телефон отдаём виджету через его API
 * (setUserRegisterData), оператору — откуда клиент и его ID в ABCP (setCustomData).
 */
@OptIn(ExperimentalMaterial3Api::class)
class ChatActivity : ComponentActivity() {

    private var fileCallback: ValueCallback<Array<Uri>>? = null

    // Прикрепить фото детали / СТС из галереи или файлов
    private val pickFiles = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        fileCallback?.onReceiveValue(uris.toTypedArray())
        fileCallback = null
    }

    private var loading by mutableStateOf(true)
    private var pageProgress by mutableFloatStateOf(0f)
    private var failed by mutableStateOf(false)
    private var native by mutableStateOf<Boolean?>(null)

    /** Фон страницы веб-чата (#RRGGBB): в тёмной теме — фон темы; ставится до создания WebView */
    private var webBg = LIGHT_BG

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val chatHost = Uri.parse(StoreInfo.managerChatUrl).host

        // Свой чат (через Битрикс24) — для вошедших, когда сервер говорит, что канал подключён; иначе веб-чат сайта
        val loggedIn = SessionManager(this).isLoggedIn()
        lifecycleScope.launch {
            native = loggedIn && runCatching { com.example.myapplication.server.AppServer(this@ChatActivity).chatEnabled() }.getOrDefault(false)
        }

        val web by lazy { WebView(this).apply {
            // Свой фон и у самого WebView — без белой вспышки в тёмной теме, пока страница грузится
            runCatching { setBackgroundColor(android.graphics.Color.parseColor(webBg)) }
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            // До загрузки страницы: наши стили и данные клиента для виджета
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(this, startScript(), setOf("https://$chatHost"))
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    // Ссылки из переписки (сайт, товары, карты) — во внешнем браузере, чат остаётся на месте
                    if (request.url.host == chatHost) return false
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                    return true
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    loading = true
                    failed = false
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    loading = false
                    // Старые WebView без DOCUMENT_START_SCRIPT — хотя бы стили
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        view.evaluateJavascript(styleJs(webBg), null)
                    }
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) { failed = true; loading = false }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    pageProgress = newProgress / 100f
                }

                override fun onShowFileChooser(
                    view: WebView?,
                    callback: ValueCallback<Array<Uri>>?,
                    params: FileChooserParams?
                ): Boolean {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = callback
                    pickFiles.launch("*/*")
                    return true
                }
            }
            loadUrl(StoreInfo.managerChatUrl)
            com.example.myapplication.Analytics.event("chat_open", mapOf("guest" to !SessionManager(this@ChatActivity).isLoggedIn()))
        } }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (native == false && web.canGoBack()) web.goBack() else finish()
            }
        })

        setContent {
            AvtodrugTheme {
                // Тёмная тема — фон веб-чата из темы (раньше всегда был светлый); светлая — прежний
                webBg = if (androidx.compose.foundation.isSystemInDarkTheme())
                    String.format("#%06X", 0xFFFFFF and MaterialTheme.colorScheme.background.toArgb()) else LIGHT_BG
                var callMenu by remember { mutableStateOf(false) }
                Scaffold(
                    topBar = {
                        TopAppBar(
                            navigationIcon = { com.example.myapplication.ui.BackButton() },
                            title = {
                                Column {
                                    // Одна строка с многоточием: на узком экране кнопки справа не должны ломать шапку.
                                    // Две строки (название + часы) при шрифте 150% помещаются в шапку 64dp за счёт titleMedium
                                    Text(AppConfig.text("chat.title", "Чат с менеджером"), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        StoreInfo.hours, style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            actions = {
                                TextButton(
                                    onClick = {
                                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(StoreInfo.maxChatUrl))) }
                                    },
                                    // Для озвучки экрана: «MAX» само по себе непонятно
                                    modifier = Modifier.semantics { contentDescription = AppConfig.text("chat.max_hint", "Написать в MAX") }
                                ) { Text("MAX") }
                                Box {
                                    IconButton(onClick = { callMenu = true }) {
                                        Icon(Icons.Default.Call, AppConfig.text("chat.call", "Позвонить"))
                                    }
                                    DropdownMenu(expanded = callMenu, onDismissRequest = { callMenu = false }) {
                                        StoreInfo.stores.forEach { s ->
                                            DropdownMenuItem(
                                                text = { Column { Text(s.phoneDisplay); Text(s.address, style = MaterialTheme.typography.bodySmall) } },
                                                onClick = {
                                                    callMenu = false
                                                    com.example.myapplication.ui.dial(this@ChatActivity, s.phone)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        )
                    }
                ) { padding ->
                    if (native == null) Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        com.example.myapplication.ui.LoadingState(AppConfig.text("chat.loading", "Открываем чат…"))
                    } else if (native == true) NativeChat(Modifier.padding(padding).consumeWindowInsets(padding).imePadding())
                    else Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
                        AndroidView(factory = { web }, modifier = Modifier.fillMaxSize())
                        if (loading && !failed) LinearProgressIndicator(progress = { pageProgress }, modifier = Modifier.fillMaxWidth())
                        if (failed) Surface(Modifier.fillMaxSize()) {
                            Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                ErrorState(
                                    AppConfig.text("chat.error", "Чат не открылся — нет связи с интернетом.\nМожно позвонить в магазин или написать в MAX."),
                                    onRetry = { failed = false; web.reload() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /** Скрипт до загрузки страницы: стили + данные вошедшего клиента для виджета Битрикс24. */
    private fun startScript(): String {
        val session = SessionManager(this)
        val user = session.userJson()?.let { runCatching { Gson().fromJson(it, UserInfoDto::class.java) }.getOrNull() }
        val sb = StringBuilder(styleJs(webBg))
        if (session.isLoggedIn() && user != null) {
            val register = JSONObject().apply {
                // Виджет принимает только name, lastName, email, www, gender, position — телефона тут нет
                user.name?.takeIf { it.isNotBlank() }?.let { put("name", it) }
                user.email?.takeIf { it.isNotBlank() }?.let { put("email", it) }
            }
            val custom = JSONArray().apply {
                put(JSONObject().put("USER", JSONObject().put("NAME", user.name.orEmpty())))
                put(JSONObject().put("GRID", JSONArray().apply {
                    put(
                        line(
                            AppConfig.text("chat.share_from_label", "Откуда"),
                            AppConfig.text("chat.share_from_value", "Приложение «Автодруг» {0}, Android", BuildConfig.VERSION_NAME)
                        )
                    )
                    user.id?.let { put(line(AppConfig.text("chat.share_client_id", "ID клиента в ABCP"), it.toString())) }
                    user.mobile?.takeIf { it.isNotBlank() }?.let { put(line(AppConfig.text("chat.share_phone", "Телефон"), it)) }
                }))
            }
            // Приветственная CRM-форма «Как к Вам обращаться» (имя + телефон) включена в настройках линии —
            // заполняем её из профиля, отправляет клиент сам (там же его согласие на обработку данных)
            val prefill = JSONObject().put("name", user.name.orEmpty()).put("phone", user.mobile.orEmpty())
            sb.append(
                """
                (function () {
                  var data = $prefill, done = {};
                  function fill(el, v) {
                    if (!v || done[el.name] || el.value) return;
                    var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
                    setter.call(el, v);
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    // фокус/уход с поля — форма поднимает подпись над значением
                    el.dispatchEvent(new FocusEvent('focus')); el.dispatchEvent(new FocusEvent('blur'));
                    done[el.name] = true;
                  }
                  new MutationObserver(function () {
                    var n = document.querySelector('.b24-form input[name="name"]');
                    var p = document.querySelector('.b24-form input[name="phone"]');
                    if (n) fill(n, data.name);
                    if (p) fill(p, data.phone.length === 11 ? '+' + data.phone : data.phone);
                  }).observe(document.documentElement, { childList: true, subtree: true });
                })();
                """.trimIndent()
            )
            // Документированный способ: событие onBitrixLiveChat при создании виджета
            sb.append(
                """
                window.addEventListener('onBitrixLiveChat', function (e) {
                  try {
                    var w = e.detail.widget;
                    w.setUserRegisterData($register);
                    w.setCustomData($custom);
                  } catch (err) {}
                });
                """.trimIndent()
            )
        }
        return sb.toString()
    }

    private fun line(name: String, value: String) =
        JSONObject().put("NAME", name).put("VALUE", value).put("DISPLAY", "LINE")

    override fun onResume() {
        super.onResume()
        visible = true
        // Чат открыт — уведомление «Менеджер ответил» снимаем (7002 — id из showChatNotification в abcp/OrderStatusWatch.kt)
        runCatching { androidx.core.app.NotificationManagerCompat.from(this).cancel(7002) }
    }

    override fun onPause() {
        super.onPause()
        visible = false
        CookieManager.getInstance().flush() // не потерять сессию чата
    }

    companion object {
        /** Чат сейчас на экране — уведомление «Менеджер ответил» не нужно (push/Push.kt) */
        @Volatile
        var visible = false
            private set

        /** Фон веб-чата в светлой теме */
        private const val LIGHT_BG = "#F3F5F9"

        /** Страница Битрикса в стиле приложения: без их шапки (есть наша), без обоев, фон bg (#RRGGBB) — как в приложении. */
        private fun styleJs(bg: String) = """
            (function () {
              var css = '.bx-livechat-head-wrap{display:none!important}' +
                '.bx-livechat-body{background:$bg!important;background-image:none!important}' +
                'body,.bx-livechat-wrapper,.bx-livechat-box{background:$bg!important}' +
                '.bottom-cloud,.left-cloud,.right-cloud{display:none!important}';
              function add() {
                if (document.getElementById('avtodrug-style')) return;
                var s = document.createElement('style'); s.id = 'avtodrug-style'; s.textContent = css;
                (document.head || document.documentElement).appendChild(s);
              }
              if (document.documentElement) add(); else document.addEventListener('DOMContentLoaded', add);
              document.addEventListener('DOMContentLoaded', add);
            })();
        """.trimIndent()
    }
}

package com.example.myapplication.ui.dynamic

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.Analytics
import com.example.myapplication.AppConfig
import com.example.myapplication.DeepLink
import com.example.myapplication.SearchActivity
import com.example.myapplication.ui.BackButton
import com.example.myapplication.ui.ErrorState
import com.example.myapplication.ui.LoadingState
import com.example.myapplication.ui.dial
import com.example.myapplication.ui.openExternal
import com.example.myapplication.ui.openOffers
import com.example.myapplication.ui.theme.AvtodrugTheme

/**
 * Универсальный экран с сервера: avtodrug92://ui/<имя>. Что показать — решает JSON с /v1/ui/<имя>,
 * поэтому акцию, инструкцию или объявление можно поменять без выпуска версии.
 * Ссылка на него кладётся в push («ссылка: avtodrug92://ui/promo») или в кнопку другого экрана.
 */
@OptIn(ExperimentalMaterial3Api::class)
class DynamicScreenActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = (intent.getStringExtra(EXTRA_NAME) ?: intent.data?.lastPathSegment).orEmpty().trim()
        setContent {
            AvtodrugTheme {
                // Кэш показываем сразу, свежую копию подгружаем следом (без сети остаётся кэш)
                var screen by remember {
                    mutableStateOf(UiScreens.cached(this@DynamicScreenActivity, name) ?: UiScreens.local(name))
                }
                var loading by remember { mutableStateOf(true) }
                var error by remember { mutableStateOf<String?>(null) }
                var reload by remember { mutableIntStateOf(0) }

                val generation = remember { intArrayOf(0) }
                LaunchedEffect(name, reload) {
                    val my = ++generation[0]
                    loading = true
                    error = null
                    try {
                        val fresh = UiScreens.load(this@DynamicScreenActivity, name)
                        if (my != generation[0]) return@LaunchedEffect
                        if (fresh != null) screen = fresh
                        else if (screen == null) error = if (UiScreens.validName(name)) {
                            AppConfig.text("screen.load_error", "Не удалось загрузить экран. Проверьте интернет и попробуйте ещё раз.")
                        } else {
                            AppConfig.text("screen.not_found", "Экран не найден.")
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (my != generation[0]) return@LaunchedEffect
                        if (screen == null) error = AppConfig.text("screen.load_error", "Не удалось загрузить экран. Проверьте интернет и попробуйте ещё раз.")
                    } finally {
                        if (my == generation[0]) loading = false
                    }
                }

                val title = screen?.title?.takeIf { it.isNotBlank() } ?: AppConfig.text("common.app_name", "Автодруг")
                Scaffold(
                    topBar = {
                        TopAppBar(
                            navigationIcon = { BackButton() },
                            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            actions = { TextButton(onClick = { reload++ }) { Text(AppConfig.text("common.refresh", "Обновить")) } }
                        )
                    }
                ) { padding ->
                    val shown = screen
                    when {
                        shown != null -> Column(
                            Modifier.padding(padding).fillMaxSize()
                                .verticalScroll(rememberScrollState()).padding(16.dp)
                        ) { UiBlocks(shown.blocks, onAction = ::handle) }

                        loading -> Box(
                            Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center
                        ) { LoadingState(AppConfig.text("screen.loading", "Загружаем экран…")) }

                        else -> Box(
                            Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center
                        ) { ErrorState(error ?: AppConfig.text("screen.not_found", "Экран не найден."), onRetry = { reload++ }) }
                    }
                }
            }
        }
    }

    /** Действие из JSON уже проверено при разборе: здесь только выполняем. */
    private fun handle(action: UiAction) {
        when (action.type) {
            UiAction.Type.Url -> openExternal(this, Intent(Intent.ACTION_VIEW, Uri.parse(action.value)))
            UiAction.Type.Deeplink -> DeepLink.parse(action.value)?.let { DeepLink.open(this, it, withHome = false) }
            UiAction.Type.Search -> startActivity(
                Intent(this, SearchActivity::class.java).putExtra(SearchActivity.EXTRA_NUMBER, action.value)
            )
            UiAction.Type.Offers -> openOffers(this, action.extra, action.value)
            UiAction.Type.Phone -> dial(this, action.value)
            UiAction.Type.Copy -> {
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(AppConfig.text("common.app_name", "Автодруг"), action.value))
                Toast.makeText(this, AppConfig.text("common.copied", "Скопировано"), Toast.LENGTH_SHORT).show()
            }
            UiAction.Type.Screen -> startActivity(
                Intent(this, DynamicScreenActivity::class.java).putExtra(EXTRA_NAME, action.value)
            )
        }
        Analytics.event("ui_action", mapOf("type" to action.type.name.lowercase(), "value" to action.value.take(60)))
    }

    companion object {
        const val EXTRA_NAME = "extra_name"
    }
}

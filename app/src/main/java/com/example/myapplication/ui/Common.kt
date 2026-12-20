package com.example.myapplication.ui

import com.example.myapplication.AppConfig

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.launch

/**
 * Ошибка загрузки с кнопкой «Повторить» — вместо голого красного текста.
 * action/onAction — второе действие рядом (например, «Спросить менеджера»).
 */
@Composable
fun ErrorState(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier.fillMaxWidth().padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        val second = action != null && onAction != null
        if (onRetry != null || second) Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            if (onRetry != null) OutlinedButton(onClick = onRetry) { Text(AppConfig.text("common.retry", "Повторить")) }
            if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action) }
        }
    }
}

/**
 * Текст ошибки для человека. У исключений приложения (ABCP, наш сервер, Laximo) message уже написан по-русски —
 * отдаём его; у остальных (NullPointerException, разбор JSON…) там сырой английский текст — показываем [fallback].
 */
fun userMessage(e: Throwable, fallback: String = AppConfig.text("common.error", "Что-то пошло не так. Попробуйте ещё раз или напишите менеджеру.")): String {
    val own = when (e) {
        // У Laximo в message — код ошибки, человеческий текст в pretty
        is com.example.myapplication.laximo.LaximoApiException -> e.pretty
        is com.example.myapplication.abcp.AbcpException,
        is com.example.myapplication.server.ServerException -> e.message
        else -> null
    }
    return own?.takeIf { it.isNotBlank() } ?: fallback
}

/** Открыть чат с менеджером — для кнопки «Спросить менеджера» рядом с ошибкой. */
fun openChat(ctx: android.content.Context) {
    ctx.startActivity(android.content.Intent(ctx, com.example.myapplication.ChatActivity::class.java))
}

/**
 * Единое состояние первой загрузки экрана: спиннер и подпись, что именно загружается.
 * Для долгих поисков (ABCP отвечает до минуты) — WaitingState с полоской и «Отменить».
 */
@Composable
fun LoadingState(
    label: String? = AppConfig.text("common.loading", "Загружаем…"),
    modifier: Modifier = Modifier
) {
    Column(
        modifier.fillMaxWidth().padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CircularProgressIndicator()
        if (!label.isNullOrBlank()) {
            Text(
                label, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * Долгое ожидание (поиск у поставщиков идёт до минуты): полоска, подпись, которая меняется со временем — видно,
 * что приложение не зависло, — и «Отменить». Доли готовности нет: ABCP отвечает одним куском в самом конце.
 */
@Composable
fun WaitingState(modifier: Modifier = Modifier, first: String = AppConfig.text("waiting.search", "Ищем…"), onCancel: (() -> Unit)? = null) {
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); seconds++ } }
    Column(
        modifier.fillMaxWidth().padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(waitingText(seconds, first), textAlign = TextAlign.Center)
        if (onCancel != null && seconds >= 8) TextButton(onClick = onCancel) { Text(AppConfig.text("common.cancel", "Отменить")) }
    }
}

/** Что писать под полоской на какой секунде ожидания. */
internal fun waitingText(seconds: Int, first: String = AppConfig.text("waiting.search", "Ищем…")): String = when {
    seconds < 4 -> first
    seconds < 15 -> AppConfig.text("waiting.suppliers", "Спрашиваем поставщиков…")
    seconds < 40 -> AppConfig.text("waiting.slow", "Некоторые поставщики отвечают до минуты — ждём их цены…")
    else -> AppConfig.text("waiting.almost", "Почти готово. Поставщики отвечают дольше обычного…")
}

/**
 * Пустой список: что здесь будет, почему пусто (hint) и необязательное действие.
 * Прокручивается — чтобы работал «потянуть вниз».
 */
@Composable
fun EmptyState(
    text: String,
    action: String? = null,
    hint: String? = null,
    modifier: Modifier = Modifier,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (!hint.isNullOrBlank()) Text(
            hint, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
        )
        if (action != null && onAction != null) Button(onClick = onAction) { Text(action) }
    }
}

/**
 * Кнопка «Наверх» поверх длинного списка: появляется, когда список прокручен вниз,
 * плавно возвращает к первому элементу. 56 dp, TalkBack слышит «Наверх».
 */
@Composable
fun ScrollToTopButton(listState: LazyListState, modifier: Modifier = Modifier) {
    val show by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    if (!show) return
    val scope = rememberCoroutineScope()
    FloatingActionButton(
        onClick = { scope.launch { listState.animateScrollToItem(0) } },
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    ) {
        Icon(Icons.Default.KeyboardArrowUp, AppConfig.text("common.to_top", "Наверх"))
    }
}

/**
 * Экран-список со всеми состояниями: первая загрузка — спиннер по центру, дальше старые данные
 * остаются на экране, а обновление идёт тихо (индикатор «потянуть вниз»).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshableContent(
    hasData: Boolean,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    loadingLabel: String? = AppConfig.text("common.loading", "Загружаем…"),
    content: @Composable () -> Unit
) {
    PullToRefreshBox(isRefreshing = loading && hasData, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) {
        when {
            !hasData && loading -> Box(Modifier.fillMaxSize()) {
                LoadingState(loadingLabel, Modifier.align(Alignment.Center))
            }
            !hasData && error != null -> Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                ErrorState(error, Modifier.align(Alignment.Center), onRetry = onRefresh)
            }
            else -> content()
        }
    }
}

/** Действие при каждом возврате на экран (после оформления, добавления в гараж и т.п.). */
@Composable
fun OnResume(block: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val current by rememberUpdatedState(block)
    DisposableEffect(owner) {
        var first = true
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                // Первый ON_RESUME совпадает с открытием экрана — его грузит сам экран
                if (first) first = false else current()
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

/** 🔍 в шапке экрана — к поиску запчастей откуда угодно (корзина, заказы, уведомления). */
@androidx.compose.runtime.Composable
fun SearchAction() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.material3.IconButton(onClick = {
        com.example.myapplication.SearchActivity.open(ctx, focus = true)
    }) { androidx.compose.material3.Icon(Icons.Default.Search, AppConfig.text("common.search_action", "Поиск запчастей")) }
}

/**
 * Колокольчик уведомлений с бейджем непрочитанных — единый вход в ленту из шапок всех вкладок.
 * Число на значке скрыто от TalkBack, а подпись кнопки озвучивает его словами: «Уведомления, N новых».
 */
@androidx.compose.runtime.Composable
fun NotificationsAction(unread: Int) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val bellDesc = if (unread > 0) AppConfig.pluralText(
        "notifications.badge", "Уведомления, {0} новое", "Уведомления, {0} новых", "Уведомления, {0} новых", unread
    ) else AppConfig.text("notifications.title", "Уведомления")
    androidx.compose.material3.IconButton(onClick = {
        ctx.startActivity(android.content.Intent(ctx, com.example.myapplication.abcp.NotificationsActivity::class.java))
    }) {
        androidx.compose.material3.BadgedBox(badge = {
            if (unread > 0) androidx.compose.material3.Badge {
                androidx.compose.material3.Text(unread.toString(), Modifier.clearAndSetSemantics {})
            }
        }) {
            androidx.compose.material3.Icon(Icons.Default.Notifications, bellDesc)
        }
    }
}

/**
 * Непрочитанные для экранов-одиночек (открыты не из MainShellActivity): значение из ленты,
 * перечитывается при каждом возврате на экран. В MainShellActivity бейдж приходит из общей ленты.
 */
@androidx.compose.runtime.Composable
fun rememberUnreadNotifications(): Int {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var unread by remember { mutableIntStateOf(com.example.myapplication.abcp.OrderStatusWatch.unreadCount(ctx)) }
    OnResume { unread = com.example.myapplication.abcp.OrderStatusWatch.unreadCount(ctx) }
    return unread
}

/**
 * ← в шапке экрана: системный жест «назад» находят не все. На вкладках главного экрана не показываем —
 * там нижнее меню, а «назад» закрыл бы приложение.
 */
@Composable
fun BackButton() {
    val activity = androidx.compose.ui.platform.LocalContext.current as? androidx.activity.ComponentActivity ?: return
    if (activity is com.example.myapplication.MainShellActivity) return
    IconButton(onClick = { activity.onBackPressedDispatcher.onBackPressed() }) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, AppConfig.text("common.back", "Назад"))
    }
}

/**
 * Открыть внешнее приложение (браузер, карты). Нужного приложения нет — не падаем, а говорим об этом
 * (AppMetrica: вылет на планшете без звонилки).
 */
fun openExternal(ctx: android.content.Context, intent: android.content.Intent) {
    try {
        ctx.startActivity(intent)
    } catch (_: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(ctx, AppConfig.text("common.no_app", "Не удалось открыть ссылку — подходящего приложения нет."), android.widget.Toast.LENGTH_LONG).show()
    }
}

/** Позвонить; на планшете без звонков — номер в буфер обмена. */
fun dial(ctx: android.content.Context, phone: String) {
    try {
        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:$phone")))
    } catch (_: android.content.ActivityNotFoundException) {
        ctx.getSystemService(android.content.ClipboardManager::class.java)
            ?.setPrimaryClip(android.content.ClipData.newPlainText(AppConfig.text("common.clip_phone", "Телефон"), phone))
        android.widget.Toast.makeText(ctx, AppConfig.text("common.no_calls", "Звонки на этом устройстве недоступны. Номер {0} скопирован.", phone), android.widget.Toast.LENGTH_LONG).show()
    }
}

/** Открыть цены и аналоги по номеру (из корзины, заказа) — сразу выдача, без выбора бренда. */
fun openOffers(ctx: android.content.Context, brand: String, number: String, description: String = "") {
    if (number.isBlank()) return
    ctx.startActivity(
        android.content.Intent(ctx, com.example.myapplication.abcp.OffersActivity::class.java)
            .putExtra(com.example.myapplication.abcp.OffersActivity.EXTRA_BRAND, brand)
            .putExtra(com.example.myapplication.abcp.OffersActivity.EXTRA_NUMBER, number)
            .putExtra(com.example.myapplication.abcp.OffersActivity.EXTRA_DESCRIPTION, description)
    )
}

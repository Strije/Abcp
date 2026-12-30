package com.example.myapplication.abcp

import com.example.myapplication.AppConfig

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.OrderDto
import com.example.myapplication.SessionManager
import com.example.myapplication.performRequestWithRetry
import com.example.myapplication.server.AppServer
import com.example.myapplication.ui.theme.AvtodrugTheme
import com.example.myapplication.ui.EmptyState
import com.example.myapplication.ui.OnResume
import com.example.myapplication.ui.RefreshableContent
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class OrdersActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AvtodrugTheme { OrdersScreen() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrdersScreen(unread: Int = -1) {
    val ctx = LocalContext.current
    // Бейдж колокольчика: в MainShellActivity приходит из общей ленты, в отдельной OrdersActivity — свой
    val bellUnread = if (unread >= 0) unread else com.example.myapplication.ui.rememberUnreadNotifications()
    val scope = rememberCoroutineScope()
    val server = remember { AppServer(ctx) }
    // Прошлый список показываем сразу, свежий подгружаем тихо
    var orders by remember { mutableStateOf(MemoryCache.orders) }
    var finalIds by remember { mutableStateOf(MemoryCache.finalStatusIds) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }

    val generation = remember { intArrayOf(0) }
    LaunchedEffect(reload) {
        val my = ++generation[0]
        val session = SessionManager(ctx)
        loading = true
        error = null
        try {
            val api = ApiClient.create()
            val login = session.login()
            val psw = session.passMd5()
            if (AppConfig.flag("orders_format_p", true)) {
                // format=p — вместе с позициями: по ним видно, что часть заказа уже готова, а часть ещё едет.
                // Лимит и включение — из AppConfig: можно менять с сервера без релиза. ABCP не принял
                // увеличенный лимит или не ответил — fetchOrdersWithPositions повторяет с проверенным 50
                val resp = fetchOrdersWithPositions(api, login, psw, AppConfig.ordersLimit())
                if (my != generation[0]) return@LaunchedEffect
                if (resp.isSuccessful) {
                    orders = parseOrdersWithPositions(resp.body(), com.google.gson.Gson())
                        .also { MemoryCache.orders = it }
                } else {
                    error = prettifyAbcpError(resp.errorBody()?.string())
                }
            } else {
                val resp = performRequestWithRetry { api.orders(userlogin = login, userpsw = psw) }
                if (my != generation[0]) return@LaunchedEffect
                if (resp.isSuccessful) {
                    orders = resp.body()?.itemsList().orEmpty().also { MemoryCache.orders = it }
                } else {
                    error = prettifyAbcpError(resp.errorBody()?.string())
                }
            }
            // Если справочник статусов не загрузился — все заказы окажутся в «Активных», это безопасно
            val loadedIds = runCatching { AbcpShop(session).finalStatusIds() }.getOrDefault(finalIds)
            if (my != generation[0]) return@LaunchedEffect
            finalIds = loadedIds
            MemoryCache.finalStatusIds = finalIds
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (my != generation[0]) return@LaunchedEffect
            com.example.myapplication.Analytics.error("Заказы → список", e)
            // У клиента без заказов ABCP может прислать пустой список не тем видом ([] вместо {}) — разбор падает.
            // Это не «нет интернета»: показываем «заказов нет»
            if (isParseError(e)) {
                if (orders == null) orders = emptyList()
            } else {
                error = AppConfig.text("orders.load_error", "Не удалось загрузить заказы. Проверьте интернет.")
            }
        } finally {
            // Отменённый/устаревший запрос не должен гасить индикатор нового
            if (my == generation[0]) loading = false
        }
    }
    // Вернулись с оплаты или из заказа — статусы и долг могли измениться
    OnResume { reload++ }

    val list = orders.orEmpty()
    // Заказ завершён, когда у него общий статус и он конечный. Позиции в разных статусах — заказ ещё в работе.
    // «Выдано» в ABCP не помечено конечным статусом, но для клиента заказ завершён
    val (done, active) = list.partition { o ->
        (o.statusId != null && o.statusId in finalIds) || o.status?.lowercase()?.contains("выдано") == true
    }
    val shown = if (tab == 0) active else done

    Scaffold(topBar = {
        TopAppBar(
            navigationIcon = { com.example.myapplication.ui.BackButton() },
            title = { Text(AppConfig.text("orders.title", "Заказы")) },
            actions = {
                // Колокольчик уведомлений с бейджем и поиск — в одной шапке на всех вкладках
                com.example.myapplication.ui.NotificationsAction(bellUnread)
                Spacer(Modifier.width(8.dp))
                com.example.myapplication.ui.SearchAction()
            }
        )
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            com.example.myapplication.OneTimeHint(
                "orders_pull", AppConfig.text("orders.pull_hint", "Потяните список вниз, чтобы обновить статусы. Когда заказ будет готов, придёт уведомление."),
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
            val activeLabel = AppConfig.text("orders.active", "Активные ({0})", active.size)
            val doneLabel = AppConfig.text("orders.done", "Завершённые ({0})", done.size)
            // На крупном шрифте две длинные подписи не влезают в половинные вкладки — показываем их полными строками
            if (LocalDensity.current.fontScale >= 1.3f) Column(Modifier.fillMaxWidth()) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, modifier = Modifier.fillMaxWidth(),
                    text = { Text(activeLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, modifier = Modifier.fillMaxWidth(),
                    text = { Text(doneLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                HorizontalDivider()
            } else TabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text(activeLabel) })
                Tab(tab == 1, { tab = 1 }, text = { Text(doneLabel) })
            }
            RefreshableContent(
                hasData = orders != null, loading = loading, error = error, onRefresh = { reload++ },
                loadingLabel = AppConfig.text("orders.loading", "Загружаем заказы…")
            ) {
                if (list.isEmpty()) EmptyState(
                    AppConfig.text("orders.empty", "Заказов пока нет"),
                    hint = AppConfig.text("orders.empty_hint", "Оформите заказ — он появится здесь, а мы сообщим, когда можно будет забирать.")
                )
                else if (shown.isEmpty()) EmptyState(
                    if (tab == 0) AppConfig.text("orders.empty_active", "Активных заказов нет") else AppConfig.text("orders.empty_done", "Завершённых заказов нет"),
                    hint = if (tab == 0) AppConfig.text("orders.empty_active_hint", "Их можно посмотреть во вкладке «Завершённые».")
                    else AppConfig.text("orders.empty_done_hint", "Они появятся здесь после выдачи.")
                )
                else LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Список есть, но обновить не вышло — говорим об этом, не пряча заказы
                    error?.let { e -> item { Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) } }
                    items(shown, key = { it.number ?: it.hashCode().toString() }) { order ->
                        val payNumber = order.number
                        OrderRow(
                            order,
                            onPay = if (server.enabled && payNumber != null) {
                                { payOrder(ctx, scope, server, payNumber) }
                            } else null
                        ) {
                            order.number?.let { num ->
                                ctx.startActivity(
                                    Intent(ctx, OrderDetailsActivity::class.java)
                                        .putExtra(OrderDetailsActivity.EXTRA_ORDER_NUMBER, num)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrderRow(order: OrderDto, onPay: (() -> Unit)? = null, onClick: () -> Unit) {
    // С учётом позиций: при частично готовом заказе статус «отстающей» позиции, а не общий «Готово к выдаче»
    val display = orderListDisplay(order)
    ElevatedCard(
        Modifier.fillMaxWidth().clickable(
            onClickLabel = AppConfig.text("orders.open", "Открыть заказ"),
            role = Role.Button,
            onClick = onClick
        )
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(order.number?.let { "№ $it" } ?: AppConfig.text("orders.no_number", "Заказ без номера"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(formatAbcpDate(order.date), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(8.dp))
            display.status?.let { StatusChip(it, display.statusColor) }
            // Из списка должно быть видно, что от клиента что-то нужно или с заказом что-то не так.
            // Пометку, которая слово в слово повторяет статус, не пишем
            // Пометка не нужна, если она уже написана в самом статусе («Отказ складом (Не подтверждён поставщиком)»)
            display.note?.let { note ->
                Spacer(Modifier.height(4.dp))
                Text(
                    note, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold,
                    color = if (statusInfo(display.status).kind == KIND_ACTION) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error
                )
            }
            display.partlyReady?.let { text ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(AppConfig.text("orders.sum", "Сумма"), style = MaterialTheme.typography.bodySmall)
                    Text(order.sum?.let { formatRub(parseAbcpNumber(it)) }.orEmpty(), fontWeight = FontWeight.Bold)
                }
                val debt = parseAbcpNumber(order.debt)
                if (debt > 0) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(AppConfig.text("orders.debt", "Долг"), style = MaterialTheme.typography.bodySmall)
                        Text(formatRub(debt), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                    }
                    if (onPay != null) {
                        Spacer(Modifier.width(12.dp))
                        Button(onClick = onPay, enabled = !payInProgress) { Text(AppConfig.text("orders.pay", "Оплатить")) }
                    }
                }
            }
        }
    }
}

/** Ссылка на оплату запрашивается — кнопки «Оплатить» (в списке и в заказе) заблокированы от повторных нажатий. */
internal var payInProgress by mutableStateOf(false)

/** Ссылку на оплату даёт наш сервер (cp/payment/token доступен только API-админу), открываем в браузере. */
fun payOrder(ctx: android.content.Context, scope: kotlinx.coroutines.CoroutineScope, server: AppServer, number: String) {
    if (payInProgress) return
    payInProgress = true
    com.example.myapplication.Analytics.event("pay_order")
    android.widget.Toast.makeText(ctx, AppConfig.text("orders.opening_pay", "Открываем оплату…"), android.widget.Toast.LENGTH_SHORT).show()
    scope.launch {
        try {
            val url = server.payLink(number)
            // Браузера может не быть — openExternal скажет об этом по-русски
            com.example.myapplication.ui.openExternal(ctx, Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            com.example.myapplication.Analytics.error("Заказы → оплата", e)
            android.widget.Toast.makeText(
                ctx, com.example.myapplication.ui.userMessage(
                    e, AppConfig.text("orders.pay_error", "Не удалось получить ссылку на оплату. Попробуйте ещё раз.")
                ),
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
        // Не finally: экран могут закрыть раньше, чем корутина стартует, и общий флаг остался бы поднятым навсегда
    }.invokeOnCompletion { payInProgress = false }
}

/**
 * Плашка статуса: цвет берём из ABCP, но точку доводим до контраста ≥3:1 с фоном плашки —
 * жёлтые и светло-зелёные статусы на светлом фоне иначе не видны. Текст не красиво: он остаётся контрастным.
 */
@Composable
fun StatusChip(text: String, hex: String?) {
    val bg = MaterialTheme.colorScheme.surfaceVariant
    val dot = parseAbcpColor(hex)?.let { contrastingDot(it, bg) } ?: MaterialTheme.colorScheme.primary
    Row(
        Modifier
            .background(bg, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Рамка оставляет точку видимой, даже если ABCP прислал почти белый цвет
        Box(
            Modifier.size(12.dp).clip(CircleShape)
                .background(dot)
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
        )
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** Сохраняем оттенок ABCP, но сдвигаем яркость, пока точка не станет контрастной фону (≥3:1). */
private fun contrastingDot(c: Color, bg: Color): Color {
    fun ratio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }
    var out = c
    val darken = bg.luminance() > 0.5f
    for (i in 0 until 12) {
        if (ratio(out, bg) >= 3f) break
        out = if (darken) out.copy(red = out.red * 0.75f, green = out.green * 0.75f, blue = out.blue * 0.75f)
        else out.copy(
            red = out.red + (1f - out.red) * 0.25f,
            green = out.green + (1f - out.green) * 0.25f,
            blue = out.blue + (1f - out.blue) * 0.25f
        )
    }
    return out
}

fun parseAbcpColor(hex: String?): Color? {
    val h = hex?.trim()?.removePrefix("#") ?: return null
    if (h.length != 6) return null
    return h.toLongOrNull(16)?.let { Color(0xFF000000 or it) }
}

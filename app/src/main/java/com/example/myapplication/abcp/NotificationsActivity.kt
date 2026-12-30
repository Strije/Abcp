package com.example.myapplication.abcp

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.AppConfig
import com.example.myapplication.ChatActivity
import com.example.myapplication.ui.EmptyState
import com.example.myapplication.ui.theme.AvtodrugTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Лента уведомлений: статусы заказов, ответы менеджера и акции/новости — новые сверху.
 * Открытие экрана отмечает всё прочитанным (бейдж колокольчика гаснет).
 */
@OptIn(ExperimentalMaterial3Api::class)
class NotificationsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialFeed = OrderStatusWatch.feed(this)
        // Прочитанными считаем только реально показанные записи (до времени самой новой из них)
        OrderStatusWatch.markSeen(this, initialFeed)
        val fmt = SimpleDateFormat("d MMM, HH:mm", Locale("ru"))

        setContent {
            AvtodrugTheme {
                var feed by remember { mutableStateOf(initialFeed) }
                // Новая запись пришла, пока экран открыт (push/фоновая сверка) — показываем сразу
                val revision = OrderStatusWatch.feedRevision.intValue
                LaunchedEffect(revision) {
                    val fresh = OrderStatusWatch.feed(this@NotificationsActivity)
                    feed = fresh
                    OrderStatusWatch.markSeen(this@NotificationsActivity, fresh)
                }
                // Вернулись на экран (из заказа, чата, настройки уведомлений) — за это время могли прийти новые
                com.example.myapplication.ui.OnResume {
                    val fresh = OrderStatusWatch.feed(this@NotificationsActivity)
                    feed = fresh
                    OrderStatusWatch.markSeen(this@NotificationsActivity, fresh)
                }
                Scaffold(topBar = {
                    TopAppBar(
                        navigationIcon = { com.example.myapplication.ui.BackButton() },
                        title = { Text(AppConfig.text("notifications.title", "Уведомления")) },
                        actions = {
                            // Опаздывают или не приходят — настройка под марку телефона и проверка
                            TextButton(onClick = {
                                startActivity(Intent(this@NotificationsActivity, com.example.myapplication.push.NotificationSetupActivity::class.java))
                            }) { Text(AppConfig.text("notifications.setup", "Настроить")) }
                            com.example.myapplication.ui.SearchAction()
                        }
                    )
                }) { padding ->
                    Box(Modifier.padding(padding).fillMaxSize()) {
                        if (feed.isEmpty()) {
                            EmptyState(
                                AppConfig.text(
                                    "notifications.empty",
                                    "Пока пусто. Здесь появятся статусы заказов, ответы менеджера и акции."
                                )
                            )
                        } else LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Индекс в ключе: две записи с одинаковыми полями (например, два статуса в одну
                            // миллисекунду) не должны ронять ленту «Key was already used»
                            items(feed.withIndex().toList(), key = { (i, f) -> "$i|${f.time}|${f.kind}" }) { (_, f) ->
                                FeedCard(f, fmt)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Карточка записи ленты: подпись типа + время, заголовок, текст (у чата/акций), статус (у заказа).
 * Нажатие открывает заказ, чат или ссылку; если ссылки нет — карточка некликабельна (без ложной кнопки).
 */
@Composable
private fun FeedCard(f: FeedItem, fmt: SimpleDateFormat) {
    val ctx = LocalContext.current
    val target = remember(f) {
        when (f.kind) {
            FEED_ORDER -> if (f.order.isNotBlank()) Intent(ctx, OrderDetailsActivity::class.java)
                .putExtra(OrderDetailsActivity.EXTRA_ORDER_NUMBER, f.order) else null
            FEED_CHAT -> linkIntent(ctx, f.link) ?: Intent(ctx, ChatActivity::class.java)
            else -> linkIntent(ctx, f.link)
        }
    }
    val actionLabel = when (f.kind) {
        FEED_ORDER -> AppConfig.text("notifications.open_order", "Открыть заказ")
        FEED_CHAT -> AppConfig.text("notifications.open_chat", "Открыть чат")
        else -> AppConfig.text("notifications.open_link", "Открыть по ссылке")
    }
    val cardModifier = Modifier.fillMaxWidth().then(
        if (target != null) Modifier.heightIn(min = 48.dp).clickable(
            onClickLabel = actionLabel,
            role = Role.Button
        ) { ctx.startActivity(target) } else Modifier
    )
    ElevatedCard(cardModifier) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (f.kind) {
                        FEED_ORDER -> AppConfig.text("notifications.order", "Заказ № {0}", f.order)
                        FEED_CHAT -> AppConfig.text("notifications.kind.chat", "Чат с магазином")
                        else -> AppConfig.text("notifications.kind.promo", "Акции и новости")
                    },
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    fmt.format(Date(f.time)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (f.title.isNotBlank()) Text(
                f.title,
                fontWeight = if (f.kind == FEED_ORDER) FontWeight.Normal else FontWeight.Medium
            )
            // У статуса заказа заголовок — позиция, а тело пустое; у чата/акции тело — сам текст сообщения
            if (f.body.isNotBlank() && f.body != f.title) Text(f.body)
            if (f.kind == FEED_ORDER) {
                if (f.status.isNotBlank()) StatusChip(f.status, f.statusColor.ifBlank { null })
            } else if (target != null) {
                Text(
                    "$actionLabel →",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

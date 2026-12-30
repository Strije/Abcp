package com.example.myapplication.abcp

import com.example.myapplication.AppConfig
import com.example.myapplication.ui.theme.AvtodrugTheme

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.SearchActivity
import com.example.myapplication.SessionManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.myapplication.ui.EmptyState
import com.example.myapplication.ui.QuantityStepper
import com.example.myapplication.ui.RefreshableContent

class CartActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AvtodrugTheme { CartScreen(0) } }
    }
}

/** reloadKey меняется — корзина перечитывается (возврат на экран, смена вкладки). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CartScreen(reloadKey: Int, unread: Int = -1) {
    val ctx = LocalContext.current
    // Бейдж колокольчика: в MainShellActivity приходит из общей ленты, в отдельной CartActivity — свой
    val bellUnread = if (unread >= 0) unread else com.example.myapplication.ui.rememberUnreadNotifications()
    val shop = remember { AbcpShop(SessionManager(ctx)) }
    val server = remember { com.example.myapplication.server.AppServer(ctx) }
    var localReload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    // Ошибка — обрыв связи: такую пробуем перечитать сами, когда сеть вернётся
    var networkError by remember { mutableStateOf(false) }
    var autoRetries by remember { mutableIntStateOf(0) }
    var basket by remember { mutableStateOf(MemoryCache.basket) }
    // Позиция, которую сейчас меняем (у неё крутится индикатор). Пока идёт любой запрос, заблокированы все
    // «−/+», «Удалить» и «Оформить»: второе изменение поверх первого считалось бы от старого количества
    var busy by remember { mutableStateOf<String?>(null) }
    // Идёт очистка и возврат позиций — экран закрыт диалогом
    var rebuilding by remember { mutableStateOf(false) }
    // Что не вернулось в корзину после пересборки
    var notReturned by remember { mutableStateOf<List<String>?>(null) }
    // Сбой, после которого клиенту надо что-то сделать самому, — диалогом: тост легко пропустить
    var problem by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<BasketItem?>(null) }
    // Позиции, которые ABCP поштучно не удаляет (устарели) — убрать их можно только очисткой корзины
    var confirmRebuild by remember { mutableStateOf<Set<BasketItem>?>(null) }

    // Фото позиций (если появятся из /v1/images или из выдачи) — тихо, в фоне, на экран не влияет
    LaunchedEffect(basket) {
        basket?.let { list -> PartImages.ensureAll(server, list.map { it.brand to it.number }) }
    }

    val loadGeneration = remember { intArrayOf(0) }
    LaunchedEffect(reloadKey, localReload) {
        val my = ++loadGeneration[0]
        loading = true
        error = null
        try {
            val loaded = shop.basket()
            if (my != loadGeneration[0]) return@LaunchedEffect
            basket = loaded.also { MemoryCache.basket = it; CartState.count = it.size }
            networkError = false
            autoRetries = 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (my != loadGeneration[0]) return@LaunchedEffect
            com.example.myapplication.Analytics.error("Корзина → загрузка", e)
            networkError = e is AbcpNetworkError
            error = com.example.myapplication.ui.userMessage(
                e, AppConfig.text("cart.load_error", "Не удалось загрузить корзину. Попробуйте ещё раз.")
            )
        } finally {
            if (my == loadGeneration[0]) loading = false
        }
    }

    // Связь пропала — пока висит ошибка, раз в 5 секунд пробуем перечитать сами (не больше 6 раз подряд)
    LaunchedEffect(error, loading) {
        if (error != null && networkError && !loading && autoRetries < 6) {
            kotlinx.coroutines.delay(5000)
            autoRetries++
            localReload++
        }
    }

    // Вернулись с оформления или из поиска — перечитать
    com.example.myapplication.ui.OnResume { localReload++ }

    fun mutate(b: BasketItem, action: suspend () -> Unit) {
        if (busy != null) return
        busy = b.itemKey
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: QuantityLimitExceeded) {
                Toast.makeText(ctx, e.message.orEmpty(), Toast.LENGTH_LONG).show()
            } catch (e: StaleBasketItem) {
                com.example.myapplication.Analytics.error("Корзина → устаревшая позиция", e)
                confirmRebuild = setOf(b)
            } catch (e: BasketPositionLost) {
                com.example.myapplication.Analytics.error("Корзина → позиция пропала", e)
                problem = e.message
            } catch (e: Exception) {
                com.example.myapplication.Analytics.error("Корзина → изменение", e)
                Toast.makeText(ctx, com.example.myapplication.ui.userMessage(e, AppConfig.text("cart.change_error", "Не удалось изменить корзину. Попробуйте ещё раз.")), Toast.LENGTH_LONG).show()
            } finally {
                busy = null
                // И после ошибки тоже: запрос мог дойти (таймаут), и «+» по старому количеству задвоил бы позицию
                localReload++
            }
        }
    }

    val items = basket.orEmpty()
    val locked = busy != null || loading
    val total = items.sumOf { it.price * it.quantity }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { com.example.myapplication.ui.BackButton() },
                title = { Text(AppConfig.text("cart.title", "Корзина")) },
                actions = {
                    // Колокольчик уведомлений с бейджем и поиск — в одной шапке на всех вкладках
                    com.example.myapplication.ui.NotificationsAction(bellUnread)
                    Spacer(Modifier.width(8.dp))
                    com.example.myapplication.ui.SearchAction()
                }
            )
        },
        bottomBar = {
            if (items.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    // Android 15+ рисует экран до самого низа — отступ от панели навигации
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(AppConfig.text("cart.total", "Итого · {0} поз.", items.size), style = MaterialTheme.typography.bodySmall)
                            Text(formatRub(total), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            enabled = !locked,
                            onClick = {
                                com.example.myapplication.Analytics.event("checkout_open", mapOf("positions" to items.size))
                                ctx.startActivity(Intent(ctx, CheckoutActivity::class.java))
                            }
                        ) { Text(AppConfig.text("cart.checkout", "Оформить")) }
                    }
                }
            }
        }
    ) { padding ->
        RefreshableContent(
            hasData = basket != null, loading = loading, error = error,
            onRefresh = { localReload++ }, modifier = Modifier.padding(padding),
            loadingLabel = AppConfig.text("cart.loading", "Загружаем корзину…")
        ) {
            if (items.isEmpty()) EmptyState(
                AppConfig.text("cart.empty", "Корзина пуста"),
                action = AppConfig.text("cart.find", "Найти запчасть"),
                hint = AppConfig.text("cart.empty_hint", "Добавьте запчасти из поиска или выдачи — они появятся здесь."),
                onAction = { ctx.startActivity(Intent(ctx, SearchActivity::class.java)) }
            ) else LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Список на экране, а обновить не вышло — говорим об этом и даём повторить
                error?.let { e ->
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f))
                            TextButton(onClick = { autoRetries = 0; localReload++ }, enabled = !loading) { Text(AppConfig.text("common.retry", "Повторить")) }
                        }
                    }
                }
                val stale = items.filter { !it.errorMessage.isNullOrBlank() }
                if (stale.isNotEmpty()) item {
                    OutlinedButton(
                        onClick = { confirmRebuild = stale.toSet() }, enabled = !locked,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(AppConfig.text("cart.delete_stale", "Удалить позиции с ⚠ ({0})", stale.size), color = MaterialTheme.colorScheme.error) }
                }
                // itemKey у ABCP не уникален (так и сказано в документации) — две одинаковые строки корзины
                // с одним ключом роняли экран (AppMetrica: 25 вылетов «Key … was already used»). С номером строки повтор невозможен.
                items(items.withIndex().toList(), key = { (i, b) -> "$i|${b.basketId}|${b.positionId}|${b.itemKey}" }) { (_, b) ->
                    val isBusy = busy == b.itemKey
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp, end = 4.dp, bottom = 12.dp)
                        ) {
                            // Шапка карточки: фото слева сверху, номер и описание рядом, «Удалить» — в правом верхнем углу
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                // Как в выдаче: фото детали, а пока его нет — камера (Яндекс/Google)
                                PartPhotoButton(b.brand, b.number)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    // Нажатие на номер — цены и аналоги этой детали; цель ≥ 48dp по высоте
                                    Box(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(
                                            onClickLabel = AppConfig.text("common.prices_and_analogs", "Цены и аналоги"),
                                            role = Role.Button
                                        ) { com.example.myapplication.ui.openOffers(ctx, b.brand, b.number, b.description) },
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Text(
                                            "${b.brand} ${b.number}", style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (b.description.isNotBlank()) Text(b.description, style = MaterialTheme.typography.bodySmall)
                                    if (b.noReturn) Text(
                                        AppConfig.text("common.no_return", "Возврат невозможен"),
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                // Удаление — отдельная цель 48dp в правом верхнем углу, с зазором от номера
                                IconButton(
                                    enabled = !locked,
                                    onClick = { confirmDelete = b },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.Delete, AppConfig.text("common.delete", "Удалить"))
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            // Цена и итог слева, степпер «− qty +» справа у края карточки (ближе к большому пальцу)
                            Row(
                                Modifier.fillMaxWidth().padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "${formatRub(b.price)} × ${b.quantity}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        formatRub(b.price * b.quantity),
                                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold
                                    )
                                }
                                QuantityStepper(
                                    quantityText = AppConfig.text("cart.qty", "{0} шт.", b.quantity),
                                    onDecrease = { mutate(b) { shop.changeQuantity(b, b.quantity - b.packing) } },
                                    onIncrease = { mutate(b) { shop.changeQuantity(b, b.quantity + b.packing) } },
                                    decreaseEnabled = !locked && b.quantity > b.packing,
                                    increaseEnabled = !locked,
                                    busy = isBusy
                                )
                            }
                            Text(
                                AppConfig.text("cart.term", "Когда ждать: {0}", formatDelivery(b.deadlineHours, b.deadlineHoursMax)),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 6.dp, end = 8.dp)
                            )
                            b.errorMessage?.let {
                                Text(
                                    "⚠ $it", color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 4.dp, end = 8.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    confirmDelete?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(AppConfig.text("cart.delete_title", "Удалить из корзины?")) },
            text = { Text("${b.brand} ${b.number}" + if (b.description.isNotBlank()) "\n${b.description}" else "") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = null; mutate(b) { shop.removeFromBasket(b) } }) { Text(AppConfig.text("common.delete", "Удалить")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(AppConfig.text("common.cancel", "Отмена")) } }
        )
    }

    confirmRebuild?.let { drop ->
        // Возвращаем только позиции из пересобираемых корзин (другие корзины не трогаем)
        val keep = basketsToRebuild(items, drop).values.sumOf { list -> list.count { it !in drop } }
        AlertDialog(
            onDismissRequest = { confirmRebuild = null },
            title = { Text(AppConfig.text(if (drop.size == 1) "cart.stale_one" else "cart.stale_many", if (drop.size == 1) "Удалить позицию, которой больше нет у поставщика?" else "Удалить позиции, которых больше нет?")) },
            text = {
                Text(
                    drop.joinToString("\n") { "${it.brand} ${it.number}" } + "\n\n" +
                        if (keep > 0) AppConfig.text("cart.stale_note_keep",
                            "Цены у поставщика изменились, и такие позиции нельзя удалить по одной. Придётся очистить корзину и сразу вернуть в неё остальные позиции ({0}).", keep)
                        else AppConfig.text("cart.stale_note",
                            "Цены у поставщика изменились, и такие позиции нельзя удалить по одной. Придётся очистить корзину.")
                )
            },
            confirmButton = {
                TextButton(enabled = busy == null, onClick = {
                    confirmRebuild = null
                    busy = "rebuild"
                    rebuilding = true
                    val all = items
                    val app = ctx.applicationContext
                    scope.launch {
                        // Клиент мог уйти с экрана — всё равно доводим до конца и говорим, что не вернулось
                        withContext(NonCancellable) {
                            try {
                                val failed = shop.rebuildBasket(all, drop)
                                com.example.myapplication.Analytics.event("basket_rebuild", mapOf("dropped" to drop.size, "failed" to failed.size))
                                if (failed.isNotEmpty()) {
                                    notReturned = failed
                                    // Экрана уже нет — диалог показать негде
                                    if (!scope.isActive) Toast.makeText(
                                        app,
                                        AppConfig.text(
                                            "cart.rebuild_failed",
                                            "Не удалось вернуть в корзину: {0}. Добавьте их заново через поиск.",
                                            failed.joinToString()
                                        ),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            } catch (e: Exception) {
                                com.example.myapplication.Analytics.error("Корзина → очистка", e)
                                problem = com.example.myapplication.ui.userMessage(
                                    e, AppConfig.text("cart.clear_error", "Не удалось очистить корзину. Попробуйте ещё раз.")
                                )
                            } finally {
                                busy = null
                                rebuilding = false
                                localReload++
                            }
                        }
                    }
                }) { Text(AppConfig.text("common.delete", "Удалить")) }
            },
            dismissButton = { TextButton(onClick = { confirmRebuild = null }) { Text(AppConfig.text("common.cancel", "Отмена")) } }
        )
    }

    // Пересборку прерывать нельзя — закрыть этот диалог нечем, он уходит сам
    if (rebuilding) AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        confirmButton = {},
        title = { Text(AppConfig.text("cart.updating", "Обновляем корзину…")) },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(16.dp))
                Text(AppConfig.text("cart.updating_note", "Не закрывайте экран, пока мы возвращаем позиции в корзину."))
            }
        }
    )

    notReturned?.let { lost ->
        AlertDialog(
            onDismissRequest = { notReturned = null },
            title = { Text(AppConfig.text("cart.not_all_title", "Не все позиции удалось вернуть")) },
            text = { Text(AppConfig.text("cart.not_all_text", "Не удалось вернуть в корзину:\n{0}\n\nДобавьте их заново через поиск.", lost.joinToString("\n"))) },
            confirmButton = { TextButton(onClick = { notReturned = null }) { Text(AppConfig.text("common.understood", "Понятно")) } }
        )
    }

    problem?.let { text ->
        // Закрыли диалог — перечитываем корзину: на экране должно быть то, что в ней на самом деле
        AlertDialog(
            onDismissRequest = { problem = null; localReload++ },
            title = { Text(AppConfig.text("cart.title", "Корзина")) },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { problem = null; localReload++ }) { Text(AppConfig.text("common.understood", "Понятно")) } }
        )
    }
}

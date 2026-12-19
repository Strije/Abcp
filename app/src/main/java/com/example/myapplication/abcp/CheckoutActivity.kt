package com.example.myapplication.abcp
import com.example.myapplication.ui.theme.AvtodrugTheme

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.myapplication.AppConfig
import com.example.myapplication.SessionManager
import com.example.myapplication.defaultShipmentDate
import com.example.myapplication.pickupEstimate
import com.example.myapplication.shipmentDateLabel
import com.example.myapplication.ui.EmptyState
import com.example.myapplication.ui.LoadingState
import com.example.myapplication.ui.openExternal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Оформление: оплата, самовывоз/доставка, офис, дата, комментарий → basket/order. */
@OptIn(ExperimentalMaterial3Api::class)
class CheckoutActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shop = AbcpShop(SessionManager(this))

        setContent {
            AvtodrugTheme {
                val scope = rememberCoroutineScope()
                var loading by remember { mutableStateOf(true) }
                var sending by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }
                var basket by remember { mutableStateOf<List<BasketItem>>(emptyList()) }
                var opts by remember { mutableStateOf<CheckoutOptions?>(null) }
                // Номера оформленных заказов; пустой список — заказ, скорее всего, создан, но номер не дошёл (сеть).
                // Переживает смерть процесса: иначе после возврата клиент видел бы оформление пустой корзины
                var done by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
                // Сколько позиций осталось в корзине после оформления (ABCP взял в заказ не всё)
                var leftover by rememberSaveable { mutableIntStateOf(0) }
                var emptyBasket by remember { mutableStateOf(false) }
                val keyboard = LocalSoftwareKeyboardController.current
                val focus = LocalFocusManager.current

                var payment by remember { mutableStateOf<String?>(null) }
                var method by remember { mutableStateOf<String?>(null) }
                var pickup by remember { mutableStateOf(true) }
                var office by remember { mutableStateOf<String?>(null) }
                var address by remember { mutableStateOf<String?>(null) }
                // Новый адрес доставки (basket/shipmentAddress) — включается настройкой checkout.add_address
                var pendingAddressId by remember { mutableStateOf<String?>(null) }
                var addAddressOpen by remember { mutableStateOf(false) }
                var newAddress by remember { mutableStateOf("") }
                var addingAddress by remember { mutableStateOf(false) }
                var addressError by remember { mutableStateOf<String?>(null) }
                var date by remember { mutableStateOf<String?>(null) }
                var comment by remember { mutableStateOf("") }
                // Согласие с условиями (как на сайте): показывается только если владелец задал текст
                var terms by rememberSaveable { mutableStateOf(false) }
                // «Разрешить проверку менеджером» — как галочка на сайте
                var checkManager by rememberSaveable { mutableStateOf(false) }
                var reload by remember { mutableIntStateOf(0) }
                var showItems by remember { mutableStateOf(false) }
                // Сообщение, которое переживает перечитывание корзины (например, «изменились цены»)
                var notice by remember { mutableStateOf<String?>(null) }
                // Когда заказ можно забрать: самая долгая позиция корзины (0 часов — всё в магазине);
                // самовывоз из другого магазина — плюс сутки на перевозку (readyDeliveryHours).
                fun estimate(items: List<BasketItem>, nowPickup: Boolean = pickup, nowOffice: String? = office) = pickupEstimate(
                    System.currentTimeMillis(),
                    readyDeliveryHours(items, nowPickup, nowOffice),
                    com.example.myapplication.StoreInfo.schedule
                )
                fun ecomItems() = basket.map { com.example.myapplication.Analytics.Item(it.brand, it.number, it.description, it.price, it.quantity) }
                // При выборе города (city_choice) в списке офисов ABCP оставляем офисы выбранного города;
                // если ни один не совпал (например, у клиента свой набор офисов) — показываем все, как раньше.
                fun visibleOffices(list: List<IdName>): List<IdName> {
                    if (!com.example.myapplication.CityChoice.active) return list
                    val ids = com.example.myapplication.StoreInfo.stores.map { it.abcpOfficeId }.filter { it.isNotBlank() }.toSet()
                    return list.filter { it.id in ids }.ifEmpty { list }
                }

                LaunchedEffect(reload) {
                    // Заказ уже оформлен (экран восстановлен системой) — корзину и варианты не грузим
                    if (done != null) {
                        loading = false
                        return@LaunchedEffect
                    }
                    loading = true
                    error = null
                    try {
                        basket = shop.basket()
                        emptyBasket = basket.isEmpty()
                        if (emptyBasket) return@LaunchedEffect
                        val o = shop.checkoutOptions(basket)
                        // Перечитали после «изменились цены» — выбор клиента сохраняем, если вариант ещё есть.
                        // Иначе: вариант один — выбираем его сами
                        fun keep(cur: String?, list: List<IdName>) = cur?.takeIf { c -> list.any { it.id == c } } ?: list.singleOrNull()?.id
                        val first = opts == null
                        if (first) com.example.myapplication.Analytics.ecomBeginCheckout(ecomItems())
                        payment = keep(payment, o.payments)
                        method = keep(method, o.shipmentMethods)
                        office = keep(office, visibleOffices(o.offices))
                        address = pendingAddressId?.takeIf { id -> o.addresses.any { it.id == id } }
                            ?.also { pendingAddressId = null } ?: keep(address, o.addresses)
                        if (first) pickup = o.addresses.isEmpty() || o.offices.isNotEmpty()
                        // Дата по умолчанию — первая, к которой заказ уже приедет в магазин (с учётом перевозки между офисами)
                        date = date?.takeIf { d -> o.dates.any { it.date == d } }
                            ?: defaultShipmentDate(o.dates.map { it.date }, estimate(basket).date)
                        opts = o
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        com.example.myapplication.Analytics.error("Оформление → варианты доставки", e)
                        error = e.message ?: AppConfig.text("checkout.load_error", "Не удалось загрузить варианты оформления")
                    } finally {
                        loading = false
                    }
                }

                val o = opts
                val missing = when {
                    o == null -> "…"
                    o.payments.isNotEmpty() && payment == null -> AppConfig.text("checkout.missing.payment", "Выберите способ оплаты")
                    o.shipmentMethods.isNotEmpty() && method == null -> AppConfig.text("checkout.missing.shipment", "Выберите способ доставки")
                    pickup && o.offices.isNotEmpty() && office == null -> AppConfig.text("checkout.missing.office", "Выберите, где забрать")
                    !pickup && address == null -> AppConfig.text("checkout.missing.address", "Выберите адрес доставки")
                    o.dates.isNotEmpty() && date == null -> AppConfig.text("checkout.missing.date", "Выберите дату")
                    else -> null
                }

                // Ушёл с оформления без заказа — на каком шаге (что ещё не выбрал) и сколько позиций
                val leaveReason by rememberUpdatedState(missing ?: "не нажал «Подтвердить»")
                DisposableEffect(Unit) {
                    onDispose {
                        if (done == null && opts != null) com.example.myapplication.Analytics.event(
                            "checkout_leave", mapOf("step" to leaveReason, "positions" to basket.size)
                        )
                    }
                }

                Scaffold(topBar = { TopAppBar(navigationIcon = { com.example.myapplication.ui.BackButton() }, title = { Text(AppConfig.text("checkout.title", "Оформление заказа")) }) }) { padding ->
                    Box(Modifier.padding(padding).fillMaxSize()) {
                        when {
                            loading -> LoadingState(AppConfig.text("checkout.loading", "Загружаем оформление…"), Modifier.align(Alignment.Center))
                            done != null -> Column(
                                Modifier.align(Alignment.Center).padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                val numbers = done.orEmpty()
                                if (numbers.isEmpty()) {
                                    // Связь оборвалась на подтверждении, а корзина после этого пуста
                                    Text(
                                        AppConfig.text("checkout.maybe_done", "Скорее всего, заказ уже оформлен — проверьте его в «Моих заказах»"),
                                        style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center
                                    )
                                } else {
                                    Text(AppConfig.text("checkout.done", "Заказ оформлен"), style = MaterialTheme.typography.headlineSmall)
                                    Text("№ " + numbers.joinToString(", "))
                                }
                                if (leftover > 0) {
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        AppConfig.text("checkout.leftover", "В заказ не попали {0} поз. — они остались в корзине", leftover),
                                        color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center
                                    )
                                }
                                Spacer(Modifier.height(16.dp))
                                com.example.myapplication.push.BatteryHintCard(Modifier.padding(bottom = 16.dp))
                                Button(onClick = {
                                    startActivity(Intent(this@CheckoutActivity, OrdersActivity::class.java))
                                    finish()
                                }) { Text(AppConfig.text("checkout.my_orders", "Мои заказы")) }
                            }
                            emptyBasket -> EmptyState(
                                AppConfig.text("checkout.empty_basket", "Корзина пуста"),
                                action = AppConfig.text("checkout.my_orders", "Мои заказы"),
                                hint = AppConfig.text("checkout.empty_hint", "Если вы только что оформляли заказ, он в «Моих заказах»."),
                                onAction = {
                                    startActivity(Intent(this@CheckoutActivity, OrdersActivity::class.java))
                                    finish()
                                }
                            )
                            o == null -> com.example.myapplication.ui.ErrorState(
                                error ?: AppConfig.text("checkout.load_error", "Не удалось загрузить варианты оформления"), Modifier.align(Alignment.Center),
                                onRetry = { reload++ }
                            )
                            else -> {
                                // Тексты галочек — общие для формы и закреплённой кнопки внизу
                                val checkText = AppConfig.text("checkout.check_manager", "нет").trim()
                                val showCheck = checkText.lowercase() !in setOf("нет", "off", "-")
                                val passSiteFields = AppConfig.text("checkout.site_fields", "off").equals("on", true)
                                val termsText = AppConfig.text("checkout.terms", "нет").trim()
                                val showTerms = termsText.lowercase() !in setOf("нет", "off", "-")
                                Box(Modifier.fillMaxSize()) {
                                Column(
                                    // imePadding до прокрутки: иначе клавиатура закрывает поле комментария
                                    Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                val total = basket.sumOf { it.price * it.quantity }
                                Text(AppConfig.text("checkout.summary", "{0} поз. на {1}", basket.size, formatRub(total)), style = MaterialTheme.typography.titleMedium)
                                val ready = remember(basket, pickup, office) { estimate(basket) }
                                Text(AppConfig.text("checkout.ready_at", "Можно забрать: {0}", ready.text))
                                if (pickup && basket.any { isCrossOfficePickup(it, office) }) {
                                    Text(
                                        AppConfig.text(
                                            "checkout.transfer_note",
                                            "Одну из деталей привезём из другого офиса — на это нужно около суток."
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                // Что заказываем — свёрнуто; позиции с замечанием ABCP (нет в наличии, цена) видны сразу
                                notice?.let {
                                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                                        Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                                    }
                                }
                                val problems = basket.filter { !it.errorMessage.isNullOrBlank() }
                                problems.forEach { b ->
                                    Text("⚠ ${b.brand} ${b.number}: ${b.errorMessage}", color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(
                                    onClick = { showItems = !showItems }, contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(if (showItems) AppConfig.text("checkout.hide_items", "Скрыть состав заказа")
                                    else AppConfig.text("checkout.show_items", "Показать состав заказа"))
                                }
                                if (showItems) basket.forEach { b ->
                                    Row(Modifier.fillMaxWidth()) {
                                        Text("${b.brand} ${b.number} × ${b.quantity}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                        Text(formatRub(b.price * b.quantity), style = MaterialTheme.typography.bodySmall)
                                    }
                                }

                                Choice(AppConfig.text("checkout.payment", "Оплата"), o.payments, payment) { payment = it }
                                Choice(AppConfig.text("checkout.shipment_method", "Способ доставки"), o.shipmentMethods, method) { method = it }

                                // «checkout.add_address»: по умолчанию «нет» — блок скрыт. Текст вместо «нет» включает
                                // добавление нового адреса (basket/shipmentAddress), когда ABCP это не запрещает.
                                val addAddressText = AppConfig.text("checkout.add_address", "нет").trim()
                                val showAddAddress = addAddressText.lowercase() !in setOf("нет", "off", "-", "")
                                if (o.addresses.isNotEmpty() || (showAddAddress && o.canAddAddress)) {
                                    Row {
                                        FilterChip(pickup, { pickup = true }, { Text(AppConfig.text("checkout.pickup", "Самовывоз")) })
                                        Spacer(Modifier.width(8.dp))
                                        FilterChip(!pickup, { pickup = false }, { Text(AppConfig.text("checkout.delivery", "Доставка")) })
                                    }
                                }
                                // Вместо «Первый офис/Второй офис» из ABCP — адрес магазина из настроек
                                if (pickup) Choice(
                                    AppConfig.text("checkout.pickup_place", "Где забрать"),
                                    visibleOffices(o.offices).map { IdName(it.id, AppConfig.officeName(it.id) ?: it.name) }, office
                                ) { office = it }
                                else {
                                    Choice(AppConfig.text("checkout.address", "Адрес доставки"), o.addresses, address) { address = it }
                                    if (showAddAddress && o.canAddAddress) {
                                        TextButton(
                                            onClick = { newAddress = ""; addressError = null; addAddressOpen = true },
                                            contentPadding = PaddingValues(0.dp),
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                        ) { Text(addAddressText) }
                                    }
                                }

                                DateChoice(o.dates, date, ready.date) { date = it }

                                OutlinedTextField(
                                    value = comment,
                                    onValueChange = { comment = it },
                                    label = { Text(AppConfig.text("checkout.comment", "Комментарий к заказу")) },
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = {
                                        keyboard?.hide()
                                        focus.clearFocus()
                                    }),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                // «Разрешить проверку менеджером» — как галочка на сайте. Пока текста нет («нет»),
                                // не показываем: включается строкой texts.checkout.check_manager, без релиза.
                                if (showCheck) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .toggleable(value = checkManager, role = Role.Checkbox) { checkManager = it },
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(checked = checkManager, onCheckedChange = null)
                                        Text(checkText, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    }
                                }

                                // Поля формы сайта (allow_checking_manager, additionalOrderTermsAccepted) в публичном
                                // API ABCP не описаны — шлём их только при явно включённой настройке checkout.site_fields.

                                // Галочка согласия — как на сайте. Пока текста нет («нет»), её не показываем:
                                // включается одной строкой texts.checkout.terms, без выпуска версии.
                                if (showTerms) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .toggleable(value = terms, role = Role.Checkbox) { terms = it },
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(checked = terms, onCheckedChange = null)
                                        Text(termsText, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    }
                                    val termsUrl = AppConfig.text("checkout.terms.url", "https://avtodrug92.ru/dogovor-oferta")
                                    if (termsUrl.startsWith("https://")) TextButton(onClick = {
                                        openExternal(this@CheckoutActivity, Intent(Intent.ACTION_VIEW, Uri.parse(termsUrl)))
                                    }) { Text(AppConfig.text("checkout.terms.link_text", "Договор оферты")) }
                                }

                                // Место под закреплённой кнопкой, чтобы она не перекрывала последние поля
                                Spacer(Modifier.height(120.dp))

                                if (addAddressOpen) AlertDialog(
                                    onDismissRequest = { if (!addingAddress) addAddressOpen = false },
                                    title = { Text(AppConfig.text("checkout.add_address_title", "Новый адрес доставки")) },
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedTextField(
                                                value = newAddress,
                                                onValueChange = { newAddress = it; addressError = null },
                                                label = { Text(AppConfig.text("checkout.add_address_hint", "Адрес доставки")) },
                                                maxLines = 3,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            addressError?.let {
                                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        TextButton(
                                            enabled = newAddress.isNotBlank() && !addingAddress,
                                            onClick = {
                                                addingAddress = true
                                                addressError = null
                                                scope.launch {
                                                    try {
                                                        val id = shop.addShipmentAddress(newAddress)
                                                        pendingAddressId = id
                                                        addAddressOpen = false
                                                        reload++
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        com.example.myapplication.Analytics.error("Оформление → новый адрес", e)
                                                        addressError = e.message ?: AppConfig.text("checkout.address_error", "Не удалось добавить адрес")
                                                    } finally {
                                                        addingAddress = false
                                                    }
                                                }
                                            }
                                        ) { Text(if (addingAddress) AppConfig.text("checkout.add_address_adding", "Добавляем…") else AppConfig.text("checkout.add_address_save", "Добавить")) }
                                    },
                                    dismissButton = {
                                        TextButton(enabled = !addingAddress, onClick = { addAddressOpen = false }) {
                                            Text(AppConfig.text("common.cancel", "Отмена"))
                                        }
                                    }
                                )
                                }
                                // Кнопка подтверждения закреплена внизу — под большим пальцем и не уезжает за длинную форму
                                Surface(
                                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                                    tonalElevation = 3.dp
                                ) {
                                    Column(
                                        Modifier.imePadding().padding(horizontal = 16.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        error?.let {
                                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                        }
                                        Button(
                                            enabled = missing == null && !sending,
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                            onClick = submitClick@ {
                                                // Согласие не отмечено — заказ не отправляем (галочка включается настройкой)
                                                if (showTerms && !terms) {
                                                    error = AppConfig.text("checkout.terms_required", "Поставьте галочку согласия с условиями")
                                                    return@submitClick
                                                }
                                                // Второе нажатие, пока летит первое, создало бы второй заказ
                                                if (sending) return@submitClick
                                                sending = true
                                                error = null
                                                val choice = OrderChoice(
                                                    paymentId = payment,
                                                    shipmentMethodId = method,
                                                    addressId = if (pickup) "0" else address.orEmpty(),
                                                    officeId = if (pickup) office else null,
                                                    date = date,
                                                    comment = comment,
                                                    allowCheckingManager = showCheck && checkManager,
                                                    termsAccepted = showTerms && terms,
                                                    passSiteFields = passSiteFields
                                                )
                                                val sent = basket
                                                val sentItems = ecomItems()
                                                scope.launch {
                                                    try {
                                                        val numbers = shop.placeOrder(choice, basketIds = sent.map { it.basketId })
                                                        // Статистику отправляем сразу, до любых ожиданий: «Мои заказы» закрывает экран
                                                        // и отменяет эту корутину — заказ не должен из-за этого выпасть из отчётов
                                                        done = ArrayList(numbers)
                                                        com.example.myapplication.RuStoreStore.onOrderPlaced(this@CheckoutActivity)
                                                        // Появился активный заказ — фоновая сверка статусов снова в обычном ритме
                                                        OrderStatusWatch.onOrderPlaced(applicationContext)
                                                        // Пометка для статистики — в фоне, на оформление не влияет
                                                        val app = applicationContext
                                                        kotlinx.coroutines.GlobalScope.launch {
                                                            numbers.forEach { n ->
                                                                runCatching {
                                                                    com.example.myapplication.server.AppServer(app).markOrderFromApp(
                                                                        n,
                                                                        checking = showCheck && checkManager,
                                                                        terms = showTerms && terms
                                                                    )
                                                                }
                                                            }
                                                        }
                                                        com.example.myapplication.Analytics.event("order_placed", mapOf("positions" to sent.size))
                                                        com.example.myapplication.Analytics.purchase(numbers.joinToString(","), sentItems)
                                                        // Корзину перечитываем последней и там, где закрытие экрана её не отменит.
                                                        // Что-то осталось — ABCP взял в заказ не всё, говорим об этом
                                                        kotlinx.coroutines.GlobalScope.launch(Dispatchers.Main) {
                                                            runCatching { shop.basket() }.onSuccess {
                                                                MemoryCache.basket = it
                                                                CartState.count = it.size
                                                                leftover = it.size
                                                                if (it.isNotEmpty()) com.example.myapplication.Analytics.event(
                                                                    "order_partial", mapOf("left" to it.size)
                                                                )
                                                            }
                                                        }
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: AbcpNetworkError) {
                                                        com.example.myapplication.Analytics.error("Оформление → подтвердить заказ", e)
                                                        // Ответ не дошёл, а заказ мог создаться: повтор вслепую — второй заказ. Сверяемся по корзине
                                                        val now = try {
                                                            shop.basket()
                                                        } catch (c: CancellationException) {
                                                            throw c
                                                        } catch (c: Exception) {
                                                            null
                                                        }
                                                        when {
                                                            now == null -> {
                                                                error = (e.message ?: AppConfig.text("checkout.broken", "Связь прервалась.")) +
                                                                    "\n" + AppConfig.text("checkout.maybe_created", "Возможно, заказ уже оформлен — проверьте «Мои заказы», прежде чем повторять.")
                                                            }
                                                            now.isEmpty() -> {
                                                                MemoryCache.basket = now
                                                                CartState.count = 0
                                                                com.example.myapplication.Analytics.event("order_placed_unconfirmed", mapOf("positions" to sent.size))
                                                                done = ArrayList()
                                                            }
                                                            now.size < sent.size -> {
                                                                basket = now
                                                                CartState.count = now.size
                                                                error = AppConfig.text(
                                                                    "checkout.partial_error",
                                                                    "Связь прервалась. Часть позиций, похоже, уже попала в заказ — проверьте «Мои заказы». В корзине осталось {0} поз.",
                                                                    now.size
                                                                )
                                                            }
                                                            else -> {
                                                                error = e.message ?: AppConfig.text("checkout.not_placed", "Заказ не оформлен")
                                                            }
                                                        }
                                                    } catch (e: Exception) {
                                                        com.example.myapplication.Analytics.error("Оформление → подтвердить заказ", e)
                                                        if (isBasketChanged(e.message)) {
                                                            // Цены/наличие обновились: перечитываем корзину — изменившиеся позиции получат ⚠
                                                            notice = AppConfig.text(
                                                                "checkout.changed_notice",
                                                                "У некоторых позиций изменились цена или наличие с тех пор, как вы положили их в корзину. Проверьте позиции с ⚠ ниже (или удалите их в корзине) и подтвердите заказ ещё раз."
                                                            )
                                                            showItems = true
                                                            reload++
                                                        } else {
                                                            error = e.message ?: AppConfig.text("checkout.not_placed", "Заказ не оформлен")
                                                        }
                                                    } finally {
                                                        sending = false
                                                    }
                                                }
                                            }
                                        ) { Text(if (sending) AppConfig.text("checkout.sending", "Отправляем…") else missing ?: AppConfig.text("checkout.submit", "Подтвердить заказ")) }
                                    }
                                }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Когда клиент приедет за заказом: даты отгрузки ABCP с понятными подписями. В ABCP уходит исходная дата.
 * Сначала четыре ближайшие (и выбранная, если она дальше), остальные — по кнопке «Другая дата».
 */
@Composable
private fun DateChoice(dates: List<ShipmentDate>, selected: String?, pickupDate: String, onSelect: (String) -> Unit) {
    if (dates.isEmpty()) return
    var all by rememberSaveable { mutableStateOf(false) }
    val now = remember { System.currentTimeMillis() }
    val count = if (all) dates.size else minOf(dates.size, maxOf(4, dates.indexOfFirst { it.date == selected } + 1))
    val options = dates.take(count).map { d ->
        val label = shipmentDateLabel(d.date, now)
        // Раньше расчётной выдачи приезжать незачем, но выбрать можно: расчёт ориентировочный
        IdName(d.date, if (label == null) d.name else if (d.date < pickupDate) AppConfig.text("checkout.not_arrived_yet", "{0} (заказ может ещё не приехать)", label) else label)
    }
    Column {
        Choice(AppConfig.text("checkout.date", "Когда планируете приехать"), options, selected, onSelect)
        if (count < dates.size) TextButton(onClick = { all = true }) { Text(AppConfig.text("checkout.other_date", "Другая дата")) }
    }
}

/** Выбор одного варианта из списка ABCP; пустой список — блок не показываем. */
@Composable
private fun Choice(title: String, options: List<IdName>, selected: String?, onSelect: (String) -> Unit) {
    if (options.isEmpty()) return
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        options.forEach { opt ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected = opt.id == selected, onClick = { onSelect(opt.id) }, role = Role.RadioButton)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = opt.id == selected, onClick = null)
                Text(opt.name)
            }
        }
    }
}

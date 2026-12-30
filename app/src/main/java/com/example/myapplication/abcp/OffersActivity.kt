package com.example.myapplication.abcp

import com.example.myapplication.AppConfig
import com.example.myapplication.ui.QuantityStepper

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.myapplication.SessionManager
import com.example.myapplication.server.AppServer
import com.example.myapplication.ui.FaGlyph
import com.example.myapplication.ui.FaIcons
import com.example.myapplication.ui.theme.AccentColors
import com.example.myapplication.ui.theme.AvtodrugTheme
import com.example.myapplication.ui.theme.DeliveryColors
import kotlinx.coroutines.launch

/** «Быстрее» — по сроку: наличие на Хрусталёва/ПОР (самовывоз сегодня) само окажется сверху. */
private enum class Sort {
    Fast, Price;
    val title: String get() = when (this) {
        Fast -> AppConfig.text("offers.sort.fast", "Быстрее")
        Price -> AppConfig.text("offers.sort.price", "Дешевле")
    }
}

/** Фильтр по сроку: «Сегодня» — забрать сегодня (свой склад или поставка до конца дня), «До 3 дней». */
private enum class Term {
    Today, ThreeDays;
    val title: String get() = when (this) {
        Today -> AppConfig.text("offers.term.today", "Сегодня")
        ThreeDays -> AppConfig.text("offers.term.three_days", "До 3 дней")
    }
}

private fun Term?.accepts(o: Offer): Boolean = when (this) {
    null -> true
    Term.Today -> o.inStore || formatDelivery(o.deliveryHours) == AppConfig.text("date.today", "сегодня")
    Term.ThreeDays -> o.deliveryHours <= 72
}

private fun Sort.comparator(): Comparator<Offer> = when (this) {
    // Быстрее, при равном сроке — больше ★ (поставщиков), потом дешевле
    Sort.Fast -> compareBy<Offer> { it.deliveryHours }.thenByDescending { it.confirm }.thenBy { it.price }
    Sort.Price -> compareBy<Offer> { it.price }.thenBy { it.deliveryHours }
}

/** Карточка номера, как мобильная выдача сайта: «Наличие» и «Аналоги», сортировка, фото с увеличением. */
@OptIn(ExperimentalMaterial3Api::class)
class OffersActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val brand = intent.getStringExtra(EXTRA_BRAND).orEmpty()
        val number = intent.getStringExtra(EXTRA_NUMBER).orEmpty()
        val description = intent.getStringExtra(EXTRA_DESCRIPTION).orEmpty()
        val autopicked = intent.getBooleanExtra(EXTRA_AUTOPICKED, false)
        val shop = AbcpShop(SessionManager(this))
        val server = AppServer(this)

        setContent {
            AvtodrugTheme {
                val scope = rememberCoroutineScope()
                var loading by remember { mutableStateOf(true) }
                var error by remember { mutableStateOf<String?>(null) }
                var offers by remember { mutableStateOf<List<Offer>>(emptyList()) }
                var reload by remember { mutableIntStateOf(0) }
                var sort by remember { mutableStateOf(Sort.Fast) }
                var term by remember { mutableStateOf<Term?>(null) }
                var picked by remember { mutableStateOf<Offer?>(null) }
                // Невозвратный товар: перед добавлением показываем таблицу и ждём «Ок»
                var noReturnOffer by remember { mutableStateOf<Pair<Offer, Int>?>(null) }
                // Сколько этого предложения уже в корзине — чтобы не дать добавить сверх остатка
                var pickedInCart by remember { mutableStateOf<Int?>(null) }
                var checkingPicked by remember { mutableStateOf(false) }
                var viewer by remember { mutableStateOf<List<String>?>(null) }
                var showAll by remember { mutableStateOf(false) }
                var advices by remember { mutableStateOf<List<BrandHit>>(emptyList()) }

                var onlyConfirmed by remember { mutableStateOf(false) }
                // Гарантии избранных брендов (с сервера) и «только с гарантией»
                var warranties by remember { mutableStateOf<Map<String, BrandWarranty>>(emptyMap()) }
                var onlyWarranty by remember { mutableStateOf(false) }
                // Активные фильтры выдачи: «Сбросить фильтры» возвращает весь список одним нажатием
                val filtersActive = term != null || onlyWarranty || onlyConfirmed
                fun resetFilters() { term = null; onlyWarranty = false; onlyConfirmed = false }
                var warrantyShown by remember { mutableStateOf<BrandWarranty?>(null) }
                var starsShown by remember { mutableStateOf<Int?>(null) }
                var legendShown by remember { mutableStateOf(false) }
                var newSearch by remember { mutableStateOf<Offer?>(null) }
                val listState = rememberLazyListState()
                // Идёт basket/add: повторное нажатие удвоило бы количество (ABCP складывает) — блокируем и показываем полоску
                var adding by remember { mutableStateOf(false) }
                var addGeneration by remember { mutableIntStateOf(0) }
                // Что не так с добавлением (текст) и точно ли товара нет в корзине (false — связь оборвалась, мог лечь)
                var cartProblem by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
                LaunchedEffect(Unit) { warranties = Warranties.load() }
                fun warrantyOf(o: Offer) = warranties[Warranties.key(o.brand)]
                fun pickOffer(o: Offer) {
                    if (adding) return
                    pickedInCart = null
                    checkingPicked = !shop.isGuest
                    picked = o
                }

                LaunchedEffect(Unit) { if (!shop.isGuest) advices = runCatching { shop.advices(brand, number) }.getOrDefault(emptyList()) }

                LaunchedEffect(Unit) { com.example.myapplication.Analytics.event("offers_open", mapOf("brand" to brand, "number" to number, "guest" to shop.isGuest)) }
                val loadGeneration = remember { intArrayOf(0) }
                LaunchedEffect(showAll, reload) {
                    val my = ++loadGeneration[0]
                    loading = true
                    error = null
                    try {
                        val found = withConfirmations(shop.offers(number, brand, all = showAll))
                        if (my != loadGeneration[0]) return@LaunchedEffect
                        offers = found
                        shop.rememberAvailability(offers)
                        // «Вы искали» на экране поиска — дописываем сами, без запроса истории у ABCP
                        if (!shop.isGuest) shop.noteSearched(brand, number, description)
                        // Номер есть, а предложений нет — тоже список «что ищут, а у нас нет»
                        if (offers.isEmpty()) com.example.myapplication.Analytics.event(
                            "offers_empty", mapOf("brand" to brand, "number" to number, "all" to showAll)
                        )
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (my != loadGeneration[0]) return@LaunchedEffect
                        com.example.myapplication.Analytics.error("Выдача → загрузка предложений", e)
                        error = com.example.myapplication.ui.userMessage(
                            e, AppConfig.text("offers.load_error", "Не удалось загрузить предложения. Проверьте интернет и попробуйте ещё раз.")
                        )
                    } finally {
                        if (my == loadGeneration[0]) loading = false
                    }
                }

                // Картинки — отдельным эффектом от загрузки списка: смена showAll/повтор не обрывают догрузку,
                // а ошибка выдачи (offers не меняется) её не запускает. Запрошенные ключи помним, чтобы не зациклиться.
                val photoAsked = remember { mutableSetOf<String>() }
                LaunchedEffect(offers) {
                    if (offers.isEmpty()) return@LaunchedEffect
                    // Фото из предложения или /v1/images — в общий кэш для корзины и заказов
                    PartImages.rememberOffers(offers)
                    if (shop.isGuest) return@LaunchedEffect
                    // articles/info доступен только API-админу, через сервер
                    val need = offers.filter { it.images.isEmpty() }.map { it.brand to it.number }.distinct()
                        .filter { photoAsked.add("${it.first}|${it.second}") }
                    if (need.isEmpty()) return@LaunchedEffect
                    val imgs = try {
                        server.images(need)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        // Отменили (сменили showAll, пока грузится новый список) — при повторе спросим ещё раз
                        need.forEach { photoAsked.remove("${it.first}|${it.second}") }
                        throw e
                    } catch (e: Exception) {
                        need.forEach { photoAsked.remove("${it.first}|${it.second}") }
                        emptyMap()
                    }
                    if (imgs.isNotEmpty()) {
                        PartImages.putAll(imgs)
                        offers = offers.map { o ->
                            if (o.images.isNotEmpty()) o else o.copy(images = imgs["${o.brand}|${o.number}"].orEmpty())
                        }
                    }
                }

                // Разбор на группы — в remember: в выдаче сотни строк, а экран перерисовывается часто
                // (полоска загрузки, шторка, диалоги) — пересчитываем, только когда меняются данные или фильтры
                val (own, analogs) = remember(offers) {
                    val fix = cleanNumber(number)
                    val brandKey = offerBrandKey(brand)
                    offers.partition {
                        // Бренд — через синонимы: в списке «MANN-FILTER», в предложении «MANN» — это тот же номер, а не аналог
                        it.numberFix.equals(fix, ignoreCase = true) && offerBrandKey(it.brand) == brandKey
                    }
                }
                val cmp = sort.comparator()
                // Одна выдача: искомый номер закреплён сверху, ниже аналоги. Сортировка и фильтры — на весь список.
                // Группы «бренд + номер»: внутри — по выбранной сортировке, сами группы — по лучшему предложению
                fun grouped(list: List<Offer>) = list.filter { term.accepts(it) && (!onlyWarranty || warrantyOf(it) != null) }
                    .groupBy { "${it.brand}|${it.numberFix}" }
                    .values.map { it.sortedWith(cmp) }
                    .sortedWith { a, b -> cmp.compare(a.first(), b.first()) }
                val ownGroups = remember(own, sort, term, onlyWarranty, warranties) { grouped(own) }
                val analogGroups = remember(analogs, sort, term, onlyWarranty, warranties, onlyConfirmed) {
                    grouped(analogs.filter { !onlyConfirmed || it.confirm >= 2 })
                }

                val snackbar = remember { SnackbarHostState() }
                fun startAdd(o: Offer, qty: Int) {
                    if (adding) return
                    adding = true
                    val myGeneration = ++addGeneration
                    scope.launch {
                        try {
                            shop.addToBasket(o, qty)
                            if (myGeneration == addGeneration) adding = false
                            com.example.myapplication.Analytics.event("add_to_cart", mapOf("brand" to o.brand, "number" to o.number, "qty" to qty, "in_store" to o.inStore))
                            com.example.myapplication.Analytics.ecomAddToCart(
                                com.example.myapplication.Analytics.Item(o.brand, o.number, o.description, o.price, qty)
                            )
                            // Счётчик корзины — отдельно: «Добавлено» показываем сразу, не дожидаясь ещё двух запросов
                            scope.launch { runCatching { CartState.refresh(shop) } }
                            val r = snackbar.showSnackbar(
                                AppConfig.text("offers.added", "Добавлено в корзину"),
                                actionLabel = AppConfig.text("offers.go_to_cart", "Перейти"),
                                duration = SnackbarDuration.Short
                            )
                            if (r == SnackbarResult.ActionPerformed) startActivity(android.content.Intent(this@OffersActivity, CartActivity::class.java))
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e // ушли с экрана, пока висела плашка «Добавлено» — товар уже в корзине, это не ошибка
                        } catch (e: Exception) {
                            com.example.myapplication.Analytics.error("Выдача → в корзину", e)
                            // ABCP ответил отказом или порция сверх остатка — товара в корзине точно нет. Иначе (обрыв, таймаут) запрос мог дойти
                            val refused = e is BasketRejected || e is NoApiAccess || e is QuantityLimitExceeded
                            cartProblem = com.example.myapplication.ui.userMessage(e, AppConfig.text("offers.add_error", "Не удалось добавить в корзину.")) to refused
                        } finally {
                            if (myGeneration == addGeneration) adding = false
                        }
                    }
                }
                // Список уже на экране, а «Показать все варианты» не загрузились — иначе полоска просто пропадёт молча
                LaunchedEffect(error) {
                    val e = error
                    if (e != null && offers.isNotEmpty()) {
                        if (snackbar.showSnackbar(e, actionLabel = AppConfig.text("common.retry", "Повторить"), duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) reload++
                    }
                }
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbar) },
                    topBar = {
                        TopAppBar(
                            navigationIcon = { com.example.myapplication.ui.BackButton() },
                            title = {
                                Column {
                                    Text("$brand $number", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val d = description.ifBlank { own.firstOrNull()?.description.orEmpty() }
                                    if (d.isNotBlank()) Text(d, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                }
                            },
                            actions = {
                                if (offers.isNotEmpty()) IconButton(onClick = { legendShown = true }) {
                                    Icon(Icons.Default.Info, AppConfig.text("offers.legend_open", "Что значат значки"))
                                }
                                if (!shop.isGuest) CartIconButton()
                            }
                        )
                    }
                ) { padding ->
                    Column(Modifier.padding(padding).fillMaxSize()) {
                        // Бренд выбрали сами — честно говорим и даём вернуться к списку (там все бренды номера).
                        // Отказ — в AppMetrica: по нему видно, где автовыбор ошибается (исправить — /brand в боте)
                        if (autopicked) Row(
                            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(AppConfig.text("offers.brand_autopick", "Открыли {0} — его чаще всего предлагают поставщики", brand), style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                com.example.myapplication.Analytics.event("brand_autopick_rejected", mapOf("number" to number, "brand" to brand))
                                finish()
                            }) { Text(AppConfig.text("offers.choose_other", "Не тот? Выбрать другой")) }
                        }
                        // Доступ к API ещё не включён — показали гостевые цены, объясняем, почему корзина пока не работает
                        if (!shop.isGuest && AbcpShop.guestPrices && offers.isNotEmpty()) {
                            Text(
                                AppConfig.text(
                                    "offers.guest_prices",
                                    "Показываем цены как для гостя: менеджер ещё не включил ваш доступ. Как включит — появятся ваши цены и корзина."
                                ),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Sort.entries.forEach { s ->
                                FilterChip(selected = sort == s, onClick = { sort = s }, label = { Text(s.title) })
                            }
                            VerticalDivider(Modifier.height(32.dp).padding(horizontal = 2.dp))
                            Term.entries.forEach { t ->
                                FilterChip(
                                    selected = term == t,
                                    onClick = { term = if (term == t) null else t },
                                    label = { Text(t.title) }
                                )
                            }
                            if (offers.any { warrantyOf(it) != null }) {
                                FilterChip(
                                    selected = onlyWarranty, onClick = { onlyWarranty = !onlyWarranty },
                                    label = {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            FaGlyph(FaIcons.Shield, null, size = 14.sp)
                                            Text(AppConfig.text("offers.warranty", "С гарантией"))
                                        }
                                    }
                                )
                            }
                            if (analogs.any { it.confirm >= 2 }) {
                                FilterChip(
                                    selected = onlyConfirmed, onClick = { onlyConfirmed = !onlyConfirmed },
                                    label = { Text(AppConfig.text("offers.frequent", "★ Частые замены")) }
                                )
                            }
                            // Фильтр выбран — рядом быстрый сброс (раньше приходилось снимать каждый чип по очереди)
                            if (filtersActive) TextButton(
                                onClick = { resetFilters() },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text(AppConfig.text("offers.reset_filters", "Сбросить фильтры")) }
                        }
                        // «Показать все варианты» — старый список остаётся, сверху полоска загрузки
                        if ((loading && offers.isNotEmpty()) || adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                        // Плашка с «Повторить» исчезает через 10 с, а кнопки «Показать все варианты» уже нет — оставляем строку
                        if (!loading && error != null && offers.isNotEmpty()) Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(AppConfig.text("offers.partial_load", "Не всё загрузилось"), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                            TextButton(onClick = { reload++ }) { Text(AppConfig.text("common.retry", "Повторить")) }
                        }
                        when {
                            loading && offers.isEmpty() -> com.example.myapplication.ui.WaitingState(first = AppConfig.text("offers.loading", "Загружаем цены…"))
                            error != null && offers.isEmpty() -> {
                                // Текст советует написать менеджеру — даём кнопку рядом
                                val toChat = "менеджер" in error!!
                                com.example.myapplication.ui.ErrorState(
                                    error!!, onRetry = { reload++ },
                                    action = if (toChat) AppConfig.text("offers.ask_manager", "Спросить менеджера") else null,
                                    onAction = if (toChat) { { com.example.myapplication.ui.openChat(this@OffersActivity) } } else null
                                )
                            }
                            ownGroups.isEmpty() && analogGroups.isEmpty() -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    when {
                                        term != null -> AppConfig.text("offers.empty_filter", "С фильтром «{0}» ничего не нашлось — снимите его.", term!!.title)
                                        onlyWarranty -> AppConfig.text("offers.empty_warranty", "С фильтром «С гарантией» ничего нет — снимите его.")
                                        onlyConfirmed -> AppConfig.text("offers.empty_frequent", "С фильтром «★ Частые замены» ничего нет — снимите его.")
                                        else -> AppConfig.text("offers.empty", "Предложений не найдено. Спросите менеджера в чате — подберём.")
                                    }
                                )
                                if (filtersActive) OutlinedButton(
                                    onClick = { resetFilters() },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(AppConfig.text("offers.reset_filters", "Сбросить фильтры")) }
                                if (!showAll) OutlinedButton(onClick = { showAll = true }) { Text(AppConfig.text("offers.show_all", "Показать все варианты")) }
                                if (term == null && !onlyWarranty && !onlyConfirmed) Button(onClick = {
                                    startActivity(android.content.Intent(this@OffersActivity, com.example.myapplication.ChatActivity::class.java))
                                }) { Text(AppConfig.text("offers.ask_manager", "Спросить менеджера")) }
                                if (advices.isNotEmpty()) AdvicesBlock(advices)
                            }
                            else -> Box(Modifier.fillMaxWidth().weight(1f)) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 88.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                // Искомый номер — закреплён сверху
                                if (ownGroups.isNotEmpty()) {
                                    item(key = "h_own") { SectionTitle(AppConfig.text("offers.own_section", "Вы искали")) }
                                    items(ownGroups, key = { "o_" + it.first().brand + "|" + it.first().numberFix }) { list ->
                                        ArticleCard(list, warrantyOf(list.first()), onImage = { viewer = it }, onPick = { pickOffer(it) },
                                            onWarranty = { warrantyShown = it }, onStars = { starsShown = it }, onNumber = { newSearch = it })
                                    }
                                } else if (own.isNotEmpty() || term != null) {
                                    item(key = "h_own_empty") {
                                        Text(
                                            when {
                                                term != null -> AppConfig.text("offers.own_empty_term", "По вашему номеру с условием «{0}» предложений нет", term!!.title)
                                                onlyWarranty -> AppConfig.text("offers.own_empty_warranty", "С гарантией по вашему номеру предложений нет")
                                                else -> AppConfig.text("offers.own_empty", "По вашему номеру предложений нет")
                                            },
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = 8.dp))
                                    }
                                } else {
                                    item(key = "h_own_none") {
                                        Text(AppConfig.text("offers.no_original", "Этого номера сейчас нет в продаже — ниже аналоги."),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = 8.dp))
                                    }
                                }
                                if (analogGroups.isNotEmpty()) {
                                    item(key = "h_an") {
                                        val n = analogGroups.sumOf { it.size }
                                        SectionTitle(AppConfig.text("offers.analogs_section", "Аналоги · {0} арт., {1} предл.", analogGroups.size, n))
                                    }
                                    items(analogGroups, key = { "a_" + it.first().brand + "|" + it.first().numberFix }) { list ->
                                        ArticleCard(list, warrantyOf(list.first()), onImage = { viewer = it }, onPick = { pickOffer(it) },
                                            onWarranty = { warrantyShown = it }, onStars = { starsShown = it }, onNumber = { newSearch = it })
                                    }
                                }
                                if (!showAll) item {
                                    // ABCP по умолчанию отдаёт сокращённую выдачу — как сайт до «Показать все варианты»
                                    OutlinedButton(onClick = { showAll = true }, modifier = Modifier.fillMaxWidth()) {
                                        Text(AppConfig.text("offers.show_all", "Показать все варианты"))
                                    }
                                }
                                if (advices.isNotEmpty()) item { AdvicesBlock(advices) }
                            }
                            com.example.myapplication.ui.ScrollToTopButton(listState, Modifier.align(Alignment.BottomEnd).padding(16.dp))
                        }
                        }
                    }
                }

                warrantyShown?.let { WarrantySheet(it) { warrantyShown = null } }
                newSearch?.let { o ->
                    AlertDialog(
                        onDismissRequest = { newSearch = null },
                        title = { Text(AppConfig.text("offers.new_search", "Новый поиск по {0} {1}?", o.number, o.brand)) },
                        text = {
                            Text(
                                AppConfig.text(
                                    "offers.new_search_text",
                                    "Откроется выдача по этому номеру. Предложения и отметки ★ будут относиться уже к нему, " +
                                        "а не к исходной детали {0}, и будут справочными.",
                                    number
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                newSearch = null
                                startActivity(
                                    android.content.Intent(this@OffersActivity, OffersActivity::class.java)
                                        .putExtra(EXTRA_BRAND, o.brand).putExtra(EXTRA_NUMBER, o.number)
                                        .putExtra(EXTRA_DESCRIPTION, o.description)
                                )
                            }) { Text(AppConfig.text("offers.search", "Искать")) }
                        },
                        dismissButton = { TextButton(onClick = { newSearch = null }) { Text(AppConfig.text("common.cancel", "Отмена")) } }
                    )
                }
                if (legendShown) OfferLegendSheet { legendShown = false }

                starsShown?.let { n ->
                    AlertDialog(
                        onDismissRequest = { starsShown = null },
                        title = { Text(AppConfig.text("offers.frequent_title", "★ Частая замена")) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(AppConfig.text("offers.frequent_text", "Эту деталь предлагают несколько поставщиков ({0}) — скорее всего, подойдёт.", n))
                                Text(
                                    AppConfig.text(
                                        "offers.frequent_warning",
                                        "Это только подсказка, а не проверка. Сверяйте оригинальный OEM-номер по каталогу производителя " +
                                            "с учётом комплектации и модификации вашей машины и возможных нештатных деталей."
                                    ),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(AppConfig.text("offers.frequent_hint", "Не уверены — спросите менеджера, проверим по VIN."), style = MaterialTheme.typography.bodySmall)
                            }
                        },
                        confirmButton = { TextButton(onClick = { starsShown = null }) { Text(AppConfig.text("common.understood", "Понятно")) } },
                        dismissButton = {
                            TextButton(onClick = {
                                starsShown = null
                                startActivity(android.content.Intent(this@OffersActivity, com.example.myapplication.ChatActivity::class.java))
                            }) { Text(AppConfig.text("offers.ask_manager", "Спросить менеджера")) }
                        }
                    )
                }

                LaunchedEffect(picked) {
                    val o = picked
                    when {
                        o == null || shop.isGuest -> { pickedInCart = null; checkingPicked = false }
                        else -> { pickedInCart = shop.countInBasket(o); checkingPicked = false }
                    }
                }
                picked?.let { o ->
                    LaunchedEffect(o) {
                        com.example.myapplication.Analytics.ecomProductCard(
                            com.example.myapplication.Analytics.Item(o.brand, o.number, o.description, o.price, o.packing)
                        )
                    }
                    AddToCartSheet(
                        offer = o,
                        inCart = pickedInCart,
                        checkingInCart = checkingPicked,
                        guest = shop.isGuest,
                        onImage = { viewer = it },
                        onDismiss = { picked = null },
                        onLogin = {
                            startActivity(android.content.Intent(this@OffersActivity, com.example.myapplication.MainActivity::class.java))
                        },
                        onConfirm = { qty ->
                            picked = null
                            if (shop.isGuest) {
                                Toast.makeText(this@OffersActivity, AppConfig.text("offers.login_to_cart", "Войдите, чтобы положить в корзину"), Toast.LENGTH_LONG).show()
                                startActivity(android.content.Intent(this@OffersActivity, com.example.myapplication.MainActivity::class.java))
                                return@AddToCartSheet
                            }
                            if (adding) return@AddToCartSheet
                            if (o.noReturn) {
                                noReturnOffer = o to qty
                            } else {
                                startAdd(o, qty)
                            }
                        }
                    )
                }
                noReturnOffer?.let { (o, qty) ->
                    NoReturnDialog(
                        items = listOf(NoReturnLine("${o.brand} ${o.number}", o.description)),
                        note = AppConfig.text(
                            "offers.no_return_confirm",
                            "Этот товар нельзя вернуть или обменять. Проверьте, что он подходит вашей машине, и нажмите «Ок», чтобы добавить его в корзину."
                        ),
                        onDismiss = { noReturnOffer = null },
                        onConfirm = {
                            noReturnOffer = null
                            startAdd(o, qty)
                        }
                    )
                }

                // Диалог, а не всплывающая строка: Android 12+ обрезает её до двух строк, и подсказка «что делать» терялась
                cartProblem?.let { (text, refused) ->
                    AlertDialog(
                        onDismissRequest = { cartProblem = null },
                        title = {
                            Text(
                                if (refused) AppConfig.text("offers.not_added_title", "Не добавлено в корзину")
                                else AppConfig.text("offers.check_cart_title", "Проверьте корзину")
                            )
                        },
                        text = {
                            Text(
                                if (refused) text else text + "\n\n" + AppConfig.text(
                                    "offers.cart_unknown",
                                    "Связь прервалась, и товар мог уже попасть в корзину. Загляните в неё, прежде чем добавлять ещё раз — иначе количество удвоится."
                                )
                            )
                        },
                        confirmButton = {
                            if (refused) TextButton(onClick = { cartProblem = null }) { Text(AppConfig.text("common.understood", "Понятно")) }
                            else TextButton(onClick = {
                                cartProblem = null
                                startActivity(android.content.Intent(this@OffersActivity, CartActivity::class.java))
                            }) { Text(AppConfig.text("offers.open_cart", "Открыть корзину")) }
                        },
                        dismissButton = { if (!refused) TextButton(onClick = { cartProblem = null }) { Text(AppConfig.text("common.close", "Закрыть")) } }
                    )
                }

                viewer?.let { urls -> ImageViewer(urls) { viewer = null } }
            }
        }
    }

    companion object {
        const val EXTRA_BRAND = "extra_brand"
        const val EXTRA_NUMBER = "extra_number"
        const val EXTRA_DESCRIPTION = "extra_description"
        /** Бренд выбран сам из нескольких под номером — показать «Не тот? Выбрать другой» */
        const val EXTRA_AUTOPICKED = "extra_autopicked"
    }
}

/**
 * Артикул — как мобильная выдача сайта: фото, подчёркнутый номер (нажатие — новый поиск), бренд, ★,
 * оранжевая плашка гарантии + кубки, описание; ниже — предложения цветными плашками; «Показать ещё N».
 */
@Composable
private fun ArticleCard(
    list: List<Offer>, warranty: BrandWarranty?, onImage: (List<String>) -> Unit, onPick: (Offer) -> Unit,
    onWarranty: (BrandWarranty) -> Unit, onStars: (Int) -> Unit, onNumber: (Offer) -> Unit
) {
    val head = list.first()
    val images = list.flatMap { it.images }.distinct()
    // Сразу — 3 лучших предложения (список уже отсортирован), остальные по кнопке, как «Показать ещё» на сайте
    var expanded by remember(head.brand, head.numberFix) { mutableStateOf(false) }
    val shown = if (expanded) list else list.take(3)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                // Фото (своих у ABCP почти нет — значок камеры: фото в Яндексе/Google)
                if (images.isNotEmpty()) {
                    AsyncImage(
                        model = images.first(), contentDescription = AppConfig.text("common.photo", "Фото"), contentScale = ContentScale.Fit,
                        modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Color.White)
                            .clickable(
                                onClickLabel = AppConfig.text("common.photo_open", "Открыть фото"),
                                role = Role.Button
                            ) { onImage(images) }
                    )
                } else PhotoSearchButton(head.brand, head.number)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Область нажатия — не меньше 48×48dp: короткий номер тоже удобно нажать
                        Box(
                            Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(
                                onClickLabel = AppConfig.text("common.prices_and_analogs", "Цены и аналоги"),
                                role = Role.Button
                            ) { onNumber(head) },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                head.number, style = MaterialTheme.typography.titleMedium,
                                textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline
                            )
                        }
                        Text("  ${head.brand}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        // ★ — частая замена (у 2+ поставщиков); подробности по нажатию
                        val n = list.maxOf { it.confirm }
                        if (n >= 2) Box(
                            Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(
                                onClickLabel = AppConfig.text("offers.stars_action", "Подробнее о частых заменах"),
                                role = Role.Button
                            ) { onStars(n) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("★", color = AccentColors.star, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    warranty?.let { w -> WarrantyBadge(w) { onWarranty(w) } }
                    if (head.description.isNotBlank()) {
                        Text(head.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            shown.forEach { o -> OfferRow(o) { onPick(o) } }
            if (list.size > 3) {
                Button(
                    onClick = { expanded = !expanded },
                    // Тёмный текст: белый на жёлтом не читался
                    colors = ButtonDefaults.buttonColors(containerColor = AccentColors.yellow, contentColor = AccentColors.onYellow),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(if (expanded) AppConfig.text("offers.hide", "Свернуть") else AppConfig.text("offers.show_more", "Показать ещё"), fontWeight = FontWeight.Bold)
                    if (!expanded) {
                        Spacer(Modifier.width(8.dp))
                        Text("${list.size - 3}", color = Color.Black, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.background(Color.White, RoundedCornerShape(10.dp)).padding(horizontal = 7.dp, vertical = 1.dp))
                    }
                }
            }
        }
    }
}

/** Предложение — цветная плашка поставщика (как на сайте): срок/склад, значки, цена, количество, корзина. */
@Composable
private fun OfferRow(o: Offer, onClick: () -> Unit) {
    // Цвет поставщика из ABCP — фоном. Текст выбираем по яркости фона: на тёмном цвете — светлый,
    // на светлом — тёмный (раньше тёмный текст на тёмном цвете поставщика не читался)
    val supplier = parseAbcpColor(o.supplierColor)
    val bg = supplier ?: MaterialTheme.colorScheme.surfaceVariant
    val darkBg = bg.luminance() < 0.45f
    val ink = when {
        supplier == null -> MaterialTheme.colorScheme.onSurface
        darkBg -> Color(0xFFF5F5F5)
        else -> Color(0xFF1B1B1B)
    }
    val inkSoft = when {
        supplier == null -> MaterialTheme.colorScheme.onSurfaceVariant
        darkBg -> Color(0xFFD6D6D6)
        else -> Color(0xFF5F6368)
    }
    // Одна цель нажатия на всю строку: раньше кликабельны были и строка, и корзина — TalkBack видел две кнопки
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(bg)
            .clickable(onClickLabel = AppConfig.text("offers.cart_icon", "В корзину"), role = Role.Button, onClick = onClick)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(o.deliveryText(), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            SupplierIcons(o, ink, darkBg)
        }
        Text(formatRub(o.price), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = ink)
        Text(
            if (o.availability > 0) AppConfig.text("offers.qty", "{0} шт.", o.availability) else "",
            style = MaterialTheme.typography.labelSmall, color = inkSoft,
            modifier = Modifier.widthIn(min = 44.dp).padding(horizontal = 8.dp)
        )
        // Зона нажатия 48dp (как требует Android), сам жёлтый квадрат остаётся 38dp.
        // Нажатие ловит вся строка; для TalkBack корзина — часть одной кнопки, а не вторая цель
        Box(
            Modifier.size(48.dp).clearAndSetSemantics {},
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.size(38.dp).background(AccentColors.yellow, RoundedCornerShape(6.dp)),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.ShoppingCart, null, tint = AccentColors.onYellow, modifier = Modifier.size(20.dp)) }
        }
    }
}

/** Шрифт Font Awesome Free — те же значки, что на сайте ABCP. */
private val FontAwesome = androidx.compose.ui.text.font.FontFamily(androidx.compose.ui.text.font.Font(com.example.myapplication.R.font.fa_solid))

/** Класс Font Awesome из HTML ABCP → символ шрифта */
private val FA_GLYPHS = mapOf(
    "house-circle-check" to "\ue509",        // надёжный поставщик
    "house-circle-exclamation" to "\ue50a",  // партнёрский склад
    "house-circle-xmark" to "\ue50b",        // сторонний склад
    "ruble-sign" to "\uf158",                // оплата при заказе
    "reply" to "\uf3e5",                     // возврат по согласованию / невозможен
)

/** fallback — цвет значка без своего цвета: цвет текста строки, иначе в тёмной теме тёмное на тёмном. */
private fun faColor(c: String?, fallback: Color, darkBg: Boolean = false): Color = when (c) {
    "red" -> if (darkBg) Color(0xFFFF8A80) else Color(0xFFE53935)
    "blue" -> if (darkBg) Color(0xFF90CAF9) else Color(0xFF1E6FD9)
    // Янтарный из палитры доставки по яркости фона: прежний #F59E0B давал на светлом фоне контраст ~2.2:1
    "yellow", "orange" -> DeliveryColors.soonOnDark(darkBg)
    "green" -> if (darkBg) Color(0xFF81C784) else Color(0xFF2E7D32)
    else -> fallback
}

/** Значки поставщика, как на сайте (Font Awesome из supplierDescription). Расшифровка — по ⓘ в шапке. */
@Composable
private fun SupplierIcons(o: Offer, ink: Color, darkBg: Boolean = false) {
    val noReturnText = AppConfig.text("common.no_return", "Возврат невозможен")
    val usedText = AppConfig.text("common.used", "Б/у")
    val list = buildList {
        addAll(o.badges)
        if (o.noReturn && o.badges.none { it.icon == "reply" && it.kind == BadgeKind.Bad }) add(SupplierBadge(noReturnText, BadgeKind.Bad, "reply", "red"))
        if (o.isUsed) add(SupplierBadge(usedText, BadgeKind.Bad))
    }
    if (list.isEmpty()) return
    Row(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        list.forEach { b ->
            val glyph = b.icon?.let { FA_GLYPHS[it] }
            if (glyph != null) {
                // Глиф из private-use области TalkBack сам не прочитает — озвучиваем подпись бейджа
                Text(glyph, fontFamily = FontAwesome, color = faColor(b.color, ink, darkBg), fontSize = 16.sp,
                    modifier = Modifier.semantics { contentDescription = b.text })
            } else {
                Text(if (b.text == usedText) usedText else "•", color = faColor(if (b.kind == BadgeKind.Bad) "red" else b.color, ink, darkBg),
                    fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Расшифровка значков под сроком поставки: открывается по ⓘ в шапке выдачи. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfferLegendSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(AppConfig.text("offers.legend_title", "Значки у поставщиков"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                AppConfig.text("offers.legend_intro", "Значки под сроком поставки подсказывают, что это за склад и какие у него условия."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LegendRow(
                "\ue509", AppConfig.text("offers.legend.reliable_title", "Надёжный поставщик"),
                AppConfig.text("offers.legend.reliable_text", "Проверенный склад — заказ приходит в срок."), DeliveryColors.today
            )
            LegendRow(
                "\ue50a", AppConfig.text("offers.legend.partner_title", "Партнёрский склад"),
                AppConfig.text("offers.legend.partner_text", "Склад партнёра магазина."), MaterialTheme.colorScheme.primary
            )
            LegendRow(
                "\ue50b", AppConfig.text("offers.legend.third_title", "Сторонний склад"),
                AppConfig.text("offers.legend.third_text", "Поставщик со стороны — срок и наличие уточняет он."), DeliveryColors.later
            )
            LegendRow(
                "\uf158", AppConfig.text("offers.legend.pay_title", "Оплата при заказе"),
                AppConfig.text("offers.legend.pay_text", "Можно оплатить при получении."), DeliveryColors.soon
            )
            LegendRow(
                "\uf3e5", AppConfig.text("offers.legend.return_title", "Возврат по согласованию"),
                AppConfig.text("offers.legend.return_text", "Возврат возможен по договорённости с магазином."), MaterialTheme.colorScheme.primary
            )
            LegendRow(
                "\uf3e5", AppConfig.text("common.no_return", "Возврат невозможен"),
                AppConfig.text("offers.legend.no_return_text", "Эту деталь вернуть нельзя."), MaterialTheme.colorScheme.error
            )
            LegendRow(
                null, AppConfig.text("common.used", "Б/у"),
                AppConfig.text("offers.legend.used_text", "Деталь с пробегом."), MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun LegendRow(glyph: String?, title: String, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
            if (glyph != null) FaGlyph(glyph, null, size = 18.sp, color = color)
            else Text(
                "•", color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.clearAndSetSemantics {}
            )
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Метки поставщика текстом — в шторке «В корзину», где есть место объяснить. */
@Composable
private fun Badges(o: Offer) {
    val list = buildList {
        if (o.isUsed) add(SupplierBadge(AppConfig.text("common.used", "Б/у"), BadgeKind.Bad))
        addAll(o.badges)
        if (o.noReturn && o.badges.none { it.icon == "reply" && it.kind == BadgeKind.Bad }) {
            add(SupplierBadge(AppConfig.text("common.no_return", "Возврат невозможен"), BadgeKind.Bad, "reply", "red"))
        }
    }
    val darkBg = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        list.forEach { b ->
            val c = when (b.kind) {
                BadgeKind.Good -> DeliveryColors.today
                BadgeKind.Bad -> MaterialTheme.colorScheme.error
                BadgeKind.Info -> DeliveryColors.later
            }
            Row(
                Modifier.background(c.copy(alpha = 0.12f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                b.icon?.let { FA_GLYPHS[it] }?.let { g ->
                    // Рядом есть текст бейджа — сам глиф для TalkBack декоративный
                    Text(g, fontFamily = FontAwesome, color = faColor(b.color, MaterialTheme.colorScheme.onSurface, darkBg), fontSize = 12.sp,
                        modifier = Modifier.clearAndSetSemantics {})
                    Spacer(Modifier.width(4.dp))
                }
                Text(b.text, style = MaterialTheme.typography.labelSmall, color = c, maxLines = 1)
            }
        }
    }
}

/** «С этим товаром покупают» — статистика заказов магазина; нажатие открывает цены. */
@Composable
private fun AdvicesBlock(list: List<BrandHit>) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(AppConfig.text("offers.related", "С этим товаром покупают"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            list.forEach { h ->
                OutlinedCard(
                    Modifier.width(170.dp).clickable(
                        onClickLabel = AppConfig.text("offers.advice_open", "Открыть товар"),
                        role = Role.Button
                    ) {
                        ctx.startActivity(
                            android.content.Intent(ctx, OffersActivity::class.java)
                                .putExtra(OffersActivity.EXTRA_BRAND, h.brand)
                                .putExtra(OffersActivity.EXTRA_NUMBER, h.number)
                                .putExtra(OffersActivity.EXTRA_DESCRIPTION, h.description)
                        )
                    }
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(h.number, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(h.brand, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                        if (h.description.isNotBlank()) {
                            Text(h.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** Шторка снизу: фото, срок, метки, количество с учётом кратности, остатка и уже лежащего в корзине. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddToCartSheet(
    offer: Offer,
    guest: Boolean = false,
    inCart: Int? = null,
    checkingInCart: Boolean = false,
    onImage: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    onLogin: () -> Unit = {},
    onConfirm: (Int) -> Unit
) {
    val step = offer.packing
    // Остаток с учётом того, что уже в корзине; null — остаток неизвестен (availability <= 0)
    val remaining = remember(offer.availability, offer.packing, inCart) { remainingStock(offer, inCart ?: 0) }
    val max = remaining ?: Int.MAX_VALUE
    val soldOut = !checkingInCart && remaining != null && remaining == 0
    var qty by remember(offer.itemKey, remaining, checkingInCart) {
        mutableIntStateOf(
            when {
                checkingInCart -> 0
                remaining != null -> minOf(step, max)
                else -> step
            }
        )
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            // Прокрутка: при крупном шрифте и длинном описании кнопка «В корзину» уезжала за край экрана.
            // navigationBarsPadding — чтобы низ шторки не уходил под системную навигацию
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (offer.images.isNotEmpty()) {
                    AsyncImage(
                        model = offer.images.first(), contentDescription = AppConfig.text("common.photo", "Фото"), contentScale = ContentScale.Fit,
                        modifier = Modifier.size(80.dp).clip(RoundedCornerShape(12.dp)).background(Color.White)
                            .clickable(
                                onClickLabel = AppConfig.text("common.photo_open", "Открыть фото"),
                                role = Role.Button
                            ) { onImage(offer.images) }
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column {
                    Text("${offer.brand} ${offer.number}", style = MaterialTheme.typography.titleLarge)
                    if (offer.description.isNotBlank()) Text(offer.description, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            Text("${formatRub(offer.price)} · ${offer.deliveryText()}", style = MaterialTheme.typography.titleMedium)
            Text(formatAvailability(offer.availability), style = MaterialTheme.typography.bodySmall)
            if ((inCart ?: 0) > 0) Text(
                AppConfig.text("offers.in_cart", "В корзине уже {0} шт.", inCart!!),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (soldOut) Text(
                AppConfig.text("offers.all_in_cart", "Больше добавить нельзя — в корзине уже всё наличие."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
            )
            offer.probability?.let { p ->
                Text(AppConfig.text("offers.probability", "Вероятность поставки: {0}%", p) + (offer.probabilityText?.let { " — $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
            }
            offer.updatedAt?.let { Text(AppConfig.text("offers.updated", "Цены обновлены: {0}", formatAbcpDate(it)), style = MaterialTheme.typography.bodySmall) }
            if (offer.badges.isNotEmpty() || offer.noReturn || offer.isUsed) Badges(offer)
            if (guest) {
                // Гость видит цены, но положить в корзину без входа нельзя — не даём выбирать количество впустую
                Text(
                    AppConfig.text("offers.login_to_cart", "Войдите, чтобы положить в корзину"),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { onDismiss(); onLogin() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) { Text(AppConfig.text("login.enter", "Войти")) }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Подпись слева, единый степпер справа у края; CTA на всю ширину — ниже
                    Text(
                        AppConfig.text("offers.qty_label", "Количество"),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    QuantityStepper(
                        quantityText = AppConfig.text("offers.qty", "{0} шт.", qty),
                        onDecrease = { if (qty > step) qty -= step },
                        onIncrease = { if (qty + step <= max) qty += step },
                        decreaseEnabled = qty > step,
                        increaseEnabled = qty + step <= max,
                        busy = checkingInCart
                    )
                }
                Button(
                    onClick = { if (qty > 0) onConfirm(qty) },
                    enabled = !checkingInCart && qty > 0,
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    if (soldOut) Text(AppConfig.text("offers.add_none", "Всё уже в корзине"))
                    else Text(AppConfig.text("offers.add_to_cart", "В корзину · {0}", formatRub(offer.price * qty)))
                }
            }
        }
    }
}

/** Фото на весь экран: листать пальцем, приближать щипком; пока не приближено — свайп листает фото. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ImageViewer(urls: List<String>, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val pager = rememberPagerState { urls.size }
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
                var scale by remember(page) { mutableFloatStateOf(1f) }
                var offset by remember(page) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
                val state = rememberTransformableState { zoom, pan, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    offset = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero else offset + pan
                }
                AsyncImage(
                    model = urls[page],
                    contentDescription = AppConfig.text("offers.photo_n", "Фото {0} из {1}", page + 1, urls.size),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .transformable(state, canPan = { scale > 1f })
                        .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }
                )
            }
            if (urls.size > 1) {
                Text(
                    "${pager.currentPage + 1} / ${urls.size}", color = Color.White,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp)
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Icon(Icons.Default.Close, AppConfig.text("common.close", "Закрыть"), tint = Color.White)
            }
        }
    }
}

/** Кнопка поиска фото (48dp): меню «Фото в Яндексе / Google». Используется в выдаче и корзине. */
@Composable
fun PhotoSearchButton(brand: String, number: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val q = android.net.Uri.encode("$brand $number".trim())
    fun open(url: String) = com.example.myapplication.ui.openExternal(ctx, android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    Box {
        FilledTonalIconButton(
            onClick = { menu = true },
            modifier = Modifier.size(48.dp).semantics {
                contentDescription = AppConfig.text("offers.photo_search", "Найти фото в интернете")
            }
        ) {
            FaGlyph(FaIcons.Camera, null, size = 20.sp)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(AppConfig.text("offers.photo_yandex", "Фото в Яндексе")) }, onClick = { menu = false; open("https://yandex.ru/images/search?text=$q") })
            DropdownMenuItem(text = { Text(AppConfig.text("offers.photo_google", "Фото в Google")) }, onClick = { menu = false; open("https://www.google.com/search?tbm=isch&q=$q") })
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
}

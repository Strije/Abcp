package com.example.myapplication.laximo

import com.example.myapplication.AppConfig
import com.example.myapplication.ui.theme.AvtodrugTheme

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.SearchActivity
import com.example.myapplication.laximo.model.LaximoDetail
import com.example.myapplication.laximo.model.LaximoImageMapItem
import com.example.myapplication.laximo.model.LaximoUnit
import com.example.myapplication.laximo.model.LaximoVehicleContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

@OptIn(ExperimentalMaterial3Api::class)
class UnitDetailsActivity : ComponentActivity() {

    private val repo by lazy { LaximoRepository(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val catalog = intent.getStringExtra("catalog") ?: ""
        val vehicleId = intent.getStringExtra("vehicleId") ?: "0"
        val unitId = intent.getStringExtra("unitId") ?: ""
        val unitName = intent.getStringExtra("unitName") ?: ""
        val unitSsd = intent.getStringExtra("unitSsd") ?: ""
        val imageUrl = intent.getStringExtra("imageUrl")
        // Марка машины — из Intent: статическая CurrentCar после выгрузки процесса пустая («Цены» открывались без бренда)
        val brand = intent.getStringExtra("brand").orEmpty().ifBlank { CurrentCar.brand }
        if (brand.isNotBlank()) CurrentCar.brand = brand
        val car = "${intent.getStringExtra("brand").orEmpty()} ${intent.getStringExtra("name").orEmpty()}".trim()

        val ctx = LaximoVehicleContext(catalog = catalog, vehicleId = vehicleId, ssd = unitSsd)
        val unit = LaximoUnit(unitId = unitId, name = unitName, ssd = unitSsd, imageUrl = imageUrl)

        setContent {
            AvtodrugTheme {
                UnitDetailsScreen(ctx = ctx, unit = unit, repo = repo, brand = brand, car = car)
            }
        }
    }
}

/** Ключ строки «№ … на схеме» в списке: по нему проверяем, видны ли выбранные детали. */
private const val SELECTED_HEADER_KEY = "selected_header"

/** Стабильный ключ карточки в LazyColumn: у двух деталей одного узла бывают одинаковые OEM и номер на схеме. */
private data class IndexedDetail(val id: Int, val detail: LaximoDetail)

@Composable
private fun UnitDetailsScreen(
    ctx: LaximoVehicleContext,
    unit: LaximoUnit,
    repo: LaximoRepository,
    brand: String = "",
    car: String = ""
) {
    val context = LocalContext.current

    var details by remember { mutableStateOf<List<LaximoDetail>>(emptyList()) }
    var mapItems by remember { mutableStateOf<List<LaximoImageMapItem>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedCode by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }

    val loadGeneration = remember { intArrayOf(0) }
    LaunchedEffect(ctx.catalog, unit.unitId, unit.ssd, reload) {
        val my = ++loadGeneration[0]
        loading = true
        error = null
        try {
            // Детали узла и разметку схемы грузим параллельно — номера поверх схемы появляются сразу
            coroutineScope {
                val detailsJob = async { repo.listDetailByUnit(ctx, unit) }
                val mapJob = async {
                    // Разметка схемы не критична: без неё список деталей всё равно работает
                    runCatching { repo.listImageMapByUnit(ctx, unit) }.getOrDefault(emptyList())
                }
                val loadedDetails = detailsJob.await()
                val loadedMap = mapJob.await()
                if (my == loadGeneration[0]) {
                    details = loadedDetails
                    mapItems = loadedMap
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (my == loadGeneration[0]) error = laximoUserMessage(e)
        } finally {
            if (my == loadGeneration[0]) loading = false
        }
    }

    val codes = remember(details) {
        details.mapNotNull { it.codeOnImage?.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    val indexedDetails = remember(details) {
        details.mapIndexed { index, d -> IndexedDetail(index, d) }
    }

    val (selectedDetails, otherDetails) = remember(indexedDetails, selectedCode) {
        if (selectedCode.isNullOrBlank()) {
            emptyList<IndexedDetail>() to indexedDetails
        } else {
            indexedDetails.partition { it.detail.codeOnImage?.trim() == selectedCode }
        }
    }
    var showOthers by remember(selectedCode) { mutableStateOf(false) }

    val onSelectSchemeCode: (String) -> Unit = remember {
        { code -> selectedCode = code.trim() }
    }

    fun onDetailClick(detail: LaximoDetail) {
        detail.codeOnImage?.trim()?.takeIf { it.isNotBlank() }?.let { code ->
            selectedCode = code
        }
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Выбрали номер — выбранные детали встают сразу под схемой (она — первый элемент списка).
    // Детали и так видны — список не трогаем; иначе — к началу, чтобы схема осталась на экране.
    LaunchedEffect(selectedCode, selectedDetails.size) {
        if (selectedCode.isNullOrBlank()) return@LaunchedEffect
        // На планшете список деталей — отдельная правая панель со своим состоянием прокрутки
        if (listState.layoutInfo.totalItemsCount == 0) return@LaunchedEffect
        withFrameNanos { } // ждём кадр: список уже перестроен под выбор

        // Первая выбранная деталь (строка сразу за заголовком «№ … на схеме»), если она сейчас на экране
        fun firstSelected() = listState.layoutInfo.visibleItemsInfo.let { items ->
            items.firstOrNull { it.key == SELECTED_HEADER_KEY }?.let { h -> items.firstOrNull { it.index == h.index + 1 } }
        }
        fun overflow(): Int? = firstSelected()?.let { it.offset + it.size - listState.layoutInfo.viewportEndOffset }

        val before = overflow()
        if (before != null && before <= 0) return@LaunchedEffect // видна целиком
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            listState.animateScrollToItem(0)
            withFrameNanos { }
        }
        // Номер есть только на схеме, деталей с ним в списке нет — двигать дальше нечего
        if (selectedDetails.isEmpty()) return@LaunchedEffect
        // Небольшой экран: под схемой деталь не поместилась — сдвигаем, но не больше чем на 40% высоты схемы
        val scheme = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 } ?: return@LaunchedEffect
        val limit = scheme.size * 0.4f
        val need = overflow()
        if (need == null) listState.animateScrollBy(limit)
        else if (need > 0) listState.animateScrollBy(minOf(need.toFloat(), limit))
    }

    val onCartClick: (String) -> Unit = remember(context, ctx.catalog, brand) {
        { oem ->
            com.example.myapplication.Analytics.event("catalog_prices", mapOf("catalog" to ctx.catalog))
            // OEM со схемы → поиск ABCP: бренды → цены и аналоги
            context.startActivity(
                Intent(context, SearchActivity::class.java).apply {
                    // Бренд оригинала по марке машины — поиск сразу откроет цены, без выбора бренда
                    putExtra(SearchActivity.EXTRA_BRAND, brand.takeIf { it.isNotBlank() }?.let(::oemBrandFor).orEmpty())
                    putExtra(SearchActivity.EXTRA_NUMBER, oem)
                }
            )
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    Scaffold(
        topBar = { TopAppBar(navigationIcon = { com.example.myapplication.ui.BackButton() }, title = {
            if (car.isBlank()) Text(unit.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            else Column {
                // С подзаголовком в шапку помещается одна строка названия
                Text(unit.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(car, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }) }
    ) { pad ->
        // Адрес схемы; нет схемы — нет и подсказки про номера на ней
        val img = remember(unit) { resolveLaximoImageUrl(unit.largeImageUrl ?: unit.imageUrl, LaximoImageSize.SOURCE) }
        if (loading && details.isEmpty()) LinearProgressIndicator(Modifier.padding(pad).fillMaxWidth())
        BoxWithConstraints(Modifier.padding(pad).fillMaxSize()) {
            // Планшет: слева схема с номерами, справа список деталей — не нужно листать между ними вверх-вниз
            if (maxWidth >= 840.dp && img != null) {
                val detailState = androidx.compose.foundation.lazy.rememberLazyListState()
                // Выбрали номер на схеме или чипом — поднимаем блок выбранной детали в правой панели
                LaunchedEffect(selectedCode, selectedDetails.size) {
                    if (selectedCode.isNullOrBlank() || selectedDetails.isEmpty()) return@LaunchedEffect
                    withFrameNanos { }
                    detailState.animateScrollToItem(0)
                }
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(start = 12.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Card(Modifier.fillMaxWidth()) {
                            UnitSchemeWithMap(
                                imageUrl = img,
                                mapItems = mapItems,
                                selectedCode = selectedCode,
                                showNumbers = true,
                                onSelectCode = onSelectSchemeCode,
                                heightCap = 560.dp,
                                heightFraction = 0.55f
                            )
                        }
                        if (codes.isNotEmpty()) {
                            Text(
                                AppConfig.text("laximo.scheme_numbers", "Номера на схеме"),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(codes, key = { it }, contentType = { "code_chip" }) { code ->
                                    FilterChip(
                                        selected = selectedCode == code,
                                        onClick = { selectedCode = code },
                                        label = { Text(code) }
                                    )
                                }
                            }
                        }
                        if (!loading && error == null && details.isNotEmpty()) {
                            Text(
                                AppConfig.text("laximo.scheme_hint", "Нажмите номер на схеме или деталь в списке, «Цены» — предложения магазина по этому номеру"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                        if (!loading && error == null && details.isEmpty()) {
                            Text(
                                AppConfig.text("laximo.empty_unit", "В этом узле каталог не показал деталей. Напишите менеджеру — подберём."),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        state = detailState
                    ) {
                        if (error != null) {
                            item(key = "error") { com.example.myapplication.ui.ErrorState(error!!, onRetry = { reload++ }) }
                        }
                        if (loading && details.isEmpty() && error == null) {
                            item(key = "loading") {
                                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            }
                        }
                        if (selectedDetails.isNotEmpty()) {
                            item(key = SELECTED_HEADER_KEY, contentType = "selected_header") {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(AppConfig.text("laximo.on_scheme", "№ {0} на схеме", selectedCode.orEmpty()), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { selectedCode = null }) { Text(AppConfig.text("laximo.reset", "Сбросить")) }
                                }
                            }
                            items(
                                items = selectedDetails,
                                key = { "detail_${it.id}" },
                                contentType = { "detail_card" }
                            ) { entry ->
                                DetailCard(
                                    d = entry.detail,
                                    selected = true,
                                    onClick = { onDetailClick(entry.detail) },
                                    onCartClick = onCartClick
                                )
                            }
                            item(key = "toggle_others", contentType = "toggle_others") {
                                TextButton(onClick = { showOthers = !showOthers }, modifier = Modifier.padding(horizontal = 8.dp)) {
                                    Text(
                                        if (showOthers) AppConfig.text("laximo.hide_other_details", "Скрыть остальные детали")
                                        else AppConfig.text("laximo.other_details", "Остальные детали узла ({0}) ▾", otherDetails.size)
                                    )
                                }
                            }
                        }
                        if (selectedDetails.isEmpty() || showOthers) {
                            items(
                                items = otherDetails,
                                key = { "detail_${it.id}" },
                                contentType = { "detail_card" }
                            ) { entry ->
                                DetailCard(
                                    d = entry.detail,
                                    selected = false,
                                    onClick = { onDetailClick(entry.detail) },
                                    onCartClick = onCartClick
                                )
                            }
                        }
                        item(key = "bottom_spacer") { Spacer(Modifier.height(8.dp)) }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState
                ) {
                    item(key = "scheme", contentType = "scheme") {
                        if (img != null) {
                            Card(Modifier.padding(12.dp).fillMaxWidth()) {
                                UnitSchemeWithMap(
                                    imageUrl = img,
                                    mapItems = mapItems,
                                    selectedCode = selectedCode,
                                    showNumbers = true,
                                    onSelectCode = onSelectSchemeCode
                                )
                            }
                        }
                    }

                    if (codes.isNotEmpty()) {
                        item(key = "scheme_codes", contentType = "scheme_codes") {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                AppConfig.text("laximo.scheme_numbers", "Номера на схеме"),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(codes, key = { it }, contentType = { "code_chip" }) { code ->
                                    FilterChip(
                                        selected = selectedCode == code,
                                        onClick = { selectedCode = code },
                                        label = { Text(code) }
                                    )
                                }
                            }
                        }
                    }

                    if (!loading && error == null && details.isEmpty()) {
                        item(key = "empty_unit") {
                            Text(
                                AppConfig.text("laximo.empty_unit", "В этом узле каталог не показал деталей. Напишите менеджеру — подберём."),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp)
                            )
                        }
                    }
                    if (!loading && error == null && details.isNotEmpty() && img != null) {
                        item(key = "scheme_hint") {
                            Text(
                                AppConfig.text("laximo.scheme_hint", "Нажмите номер на схеме или деталь в списке, «Цены» — предложения магазина по этому номеру"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }
                    if (selectedDetails.isNotEmpty()) {
                        item(key = SELECTED_HEADER_KEY, contentType = "selected_header") {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(AppConfig.text("laximo.on_scheme", "№ {0} на схеме", selectedCode.orEmpty()), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                TextButton(onClick = { selectedCode = null }) { Text(AppConfig.text("laximo.reset", "Сбросить")) }
                            }
                        }
                        items(
                            items = selectedDetails,
                            key = { "detail_${it.id}" },
                            contentType = { "detail_card" }
                        ) { entry ->
                            DetailCard(
                                d = entry.detail,
                                selected = true,
                                onClick = { onDetailClick(entry.detail) },
                                onCartClick = onCartClick
                            )
                        }
                        item(key = "toggle_others", contentType = "toggle_others") {
                            TextButton(onClick = { showOthers = !showOthers }, modifier = Modifier.padding(horizontal = 4.dp)) {
                                Text(
                                    if (showOthers) AppConfig.text("laximo.hide_other_details", "Скрыть остальные детали")
                                    else AppConfig.text("laximo.other_details", "Остальные детали узла ({0}) ▾", otherDetails.size)
                                )
                            }
                        }
                    }
                    if (selectedDetails.isEmpty() || showOthers) {
                        items(
                            items = otherDetails,
                            key = { "detail_${it.id}" },
                            contentType = { "detail_card" }
                        ) { entry ->
                            DetailCard(
                                d = entry.detail,
                                selected = false,
                                onClick = { onDetailClick(entry.detail) },
                                onCartClick = onCartClick
                            )
                        }
                    }
                    if (error != null) {
                        item(key = "error") { com.example.myapplication.ui.ErrorState(error!!, onRetry = { reload++ }) }
                    }
                }
            }
        }
    }
}

package com.example.myapplication.abcp

import com.example.myapplication.AppConfig
import com.example.myapplication.SessionManager
import com.example.myapplication.performRequestWithRetry
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import retrofit2.Response
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Calendar

// ---------- Модели ----------

/** Позиция старого заказа для «Повторить заказ»: бренд, номер, количество, старая цена за штуку. */
data class RepeatSource(val brand: String, val number: String, val qty: Int, val oldPrice: Double) {
    val title get() = "$brand $number".trim()
}

/**
 * Что нашлось сейчас: лучшее предложение (или null — нет в продаже) и количество с учётом упаковки.
 * checkFailed — выдачу получить не удалось (сеть): это не «нет в продаже».
 * capped — количество урезано остатком поставщика (в заказе было больше, чем сейчас есть).
 */
data class RepeatLine(
    val source: RepeatSource, val offer: Offer?, val qty: Int,
    val checkFailed: Boolean = false, val capped: Boolean = false
)

/** Строка «Повторить заказ» по выдаче: found = null — выдачу получить не удалось. */
internal fun repeatLine(src: RepeatSource, found: List<Offer>?): RepeatLine {
    val fix = cleanNumber(src.number)
    // Бренд в заказе и в выдаче пишут по-разному (MANN-FILTER / MANN) — сравниваем нормализованные
    val best = found.orEmpty()
        .filter { offerBrandKey(it.brand) == offerBrandKey(src.brand) && it.numberFix.equals(fix, true) }
        .minWithOrNull(compareBy<Offer> { !it.inStore }.thenBy { it.deliveryHours }.thenBy { it.price })
    val need = best?.let { offer ->
        val pack = offer.packing.coerceAtLeast(1)
        ((src.qty.coerceAtLeast(1) + pack - 1) / pack) * pack
    }
    val max = best?.let(::maxOrderQuantity)
    val qty = when {
        best == null || need == null -> src.qty
        max != null && need > max -> max
        else -> need
    }
    return RepeatLine(src, best, qty, checkFailed = found == null, capped = best != null && need != null && qty < need)
}

/** Итог голосования по брендам номера: кого открыть сразу (или null) и у скольких поставщиков каждый проверенный. */
data class BrandVotes(val pick: BrandHit?, val suppliers: Map<String, Int>)

data class BrandHit(
    val brand: String,
    val number: String,
    val description: String,
    /** ABCP: «есть в наличии» у этого бренда с этим номером */
    val available: Boolean = false,
    /** advices/batch: сколько заказов содержат это сочетание товаров */
    val total: Int = 0
)

/**
 * Какой бренд открыть сразу, минуя список: единственный; совпавший с известным заранее
 * (Hyundai-KIA ≈ KIA, Mahle/Knecht ≈ Knecht); единственный в наличии. Иначе null — показать список.
 */
fun autoPickBrand(found: List<BrandHit>, preferred: String?): BrandHit? {
    found.singleOrNull()?.let { return it }
    val pref = preferred?.let(::brandKey).orEmpty()
    if (pref.isNotEmpty()) {
        found.firstOrNull { brandKey(it.brand) == pref }?.let { return it }
        found.filter { val k = brandKey(it.brand); k.contains(pref) || pref.contains(k) }.singleOrNull()?.let { return it }
    }
    return found.filter { it.available }.singleOrNull()
}

private fun brandKey(b: String) = b.uppercase().filter { it.isLetterOrDigit() }

/** Одна строка истории поиска: бренд + номер без пробелов и регистра */
private fun historyKey(h: BrandHit): String = cleanNumber(h.brand) + cleanNumber(h.number)

/** Сколько других брендов в списке упоминают этот бренд в описании («ан. MAHLE OC90» → голос за MAHLE). */
internal fun brandMentions(h: BrandHit, found: List<BrandHit>): Int {
    // «Mahle/Knecht» в описаниях пишут по частям: «ан. MAHLE OC90», «OC90_ KNECHT» (телефон 10.11: упоминаний было 0)
    val keys = (h.brand.split('/', ',', '(', ')').map(::brandKey) + brandKey(h.brand)).filter { it.length >= 3 }.toSet()
    if (keys.isEmpty()) return 0
    return found.count { other -> other !== h && brandKey(other.description).let { d -> keys.any { d.contains(it) } } }
}

/**
 * Кого проверять (каждый — запрос выдачи): брендов по номеру бывает несколько десятков по алфавиту, и все
 * «в наличии». Первыми — кого упоминают другие, потом в наличии; до 8.
 */
internal fun brandCandidates(found: List<BrandHit>): List<BrandHit> =
    found.sortedWith(compareByDescending<BrandHit> { brandMentions(it, found) }.thenByDescending { it.available })
        .take(8)

/** Порог как в Прайсере (search.choose_brand): лидер у половины ответивших поставщиков и в 1,5 раза впереди второго. */
internal const val BRAND_AUTO_SHARE = 0.5
internal const val BRAND_AUTO_LEAD = 1.5

/**
 * Выбор бренда голосованием, как в Прайсере: голос — поставщик, который даёт этот бренд с этим номером
 * ([votes] — бренд → разные поставщики), плюс упоминания в описаниях других вариантов. Лидер по баллу
 * (голоса + упоминания) берётся сам, если его дают не меньше половины всех ответивших поставщиков и балл
 * в 1,5 раза выше второго; иначе null — выбирает клиент. Прайсер на записи 02.10: W71295 — MANN 7 против
 * Redskin 4 берёт сам, OC90 — MAHLE 7+2 против AM POINT 7 спрашивает.
 */
internal fun pickDominant(found: List<BrandHit>, votes: List<Pair<BrandHit, Set<String>>>): BrandHit? {
    val answered = votes.flatMap { it.second }.toSet().size
    if (answered == 0) return null
    data class Row(val hit: BrandHit, val votes: Int, val score: Int)
    val rows = votes.map { (h, providers) -> Row(h, providers.size, providers.size + brandMentions(h, found)) }
        .sortedWith(compareByDescending<Row> { it.score }.thenByDescending { it.votes })
    val first = rows.firstOrNull() ?: return null
    if (rows.size == 1) return first.hit.takeIf { first.votes > 0 }
    val second = rows[1]
    return first.hit.takeIf {
        first.votes >= BRAND_AUTO_SHARE * answered && first.score >= BRAND_AUTO_LEAD * maxOf(second.score.toDouble(), 0.5)
    }
}

data class Offer(
    val brand: String,
    val number: String,
    val numberFix: String,
    val description: String,
    val price: Double,
    /** >0 — штук на складе; <=0 — ABCP не знает точного количества */
    val availability: Int,
    val packing: Int,
    val deliveryHours: Int,
    val deliveryHoursMax: Int,
    val supplierCode: String,
    val itemKey: String,
    /** Короткий код поставщика (distributorCode), если задан */
    val supplier: String,
    val noReturn: Boolean,
    /** Метки из HTML-описания поставщика на сайте: «Надежный поставщик», «Сторонний склад»… */
    val badges: List<SupplierBadge> = emptyList(),
    /** Подпись вместо срока, например «Хрусталева 111 (самовывоз)» (deadlineReplace) */
    val deadlineLabel: String? = null,
    /** Цвет поставщика из ABCP (#RRGGBB) */
    val supplierColor: String? = null,
    /** Полные URL картинок, если ABCP их отдаёт */
    val images: List<String> = emptyList(),
    /** Вероятность поставки, % (null — ABCP не сообщил) */
    val probability: Int? = null,
    /** Пояснение к вероятности поставки */
    val probabilityText: String? = null,
    val isUsed: Boolean = false,
    /** Когда обновлён прайс поставщика */
    val updatedAt: String? = null,
    /** Поставщик в ABCP (distributorId) — для подсчёта ★ */
    val distributorId: String = "",
    /** ★N: у скольких разных поставщиков есть этот бренд+артикул (гостям считает сервер) */
    val confirm: Int = 0
) {
    /** Товар лежит в нашем магазине — забрать можно сегодня */
    val inStore: Boolean get() = deliveryHours <= 0
}

enum class BadgeKind { Good, Bad, Info }

/** icon — класс Font Awesome из HTML ABCP (house-circle-check…), color — его цвет на сайте (blue/red/yellow). */
data class SupplierBadge(val text: String, val kind: BadgeKind, val icon: String? = null, val color: String? = null)

data class BasketItem(
    val brand: String,
    val number: String,
    val description: String,
    val price: Double,
    val quantity: Int,
    val deadlineHours: Int,
    val deadlineHoursMax: Int,
    val supplierCode: String,
    val itemKey: String,
    val positionId: String,
    val errorMessage: String?,
    /** Кратность (мин. партия) */
    val packing: Int = 1,
    /** Корзина при мультикорзине (null — основная) */
    val basketId: String? = null,
    val basketName: String? = null,
    /** Код детали на сайте — запасной способ удалить позицию */
    val code: String = "",
    /** Подпись склада/поставщика из ABCP: «Хрусталева 111 (самовывоз)», «ПОР20»… */
    val originLabel: String? = null,
    /** ABCP: позицию нельзя вернуть или обменять (для предупреждения в корзине и оформлении) */
    val noReturn: Boolean = false
)

/** Самовывоз из другого офиса внутри города (Хрусталёва ↔ ПОР): деталь лежит не там — добавляем сутки на перевозку. */
const val PICKUP_TRANSFER_HOURS = 24

/** Деталь лежит в другом магазине, а забрать её выбрали в этом офисе. */
fun isCrossOfficePickup(item: BasketItem, pickupOfficeId: String?): Boolean {
    if (pickupOfficeId.isNullOrBlank()) return false
    val ownPickup = item.deadlineHours <= 0 || item.originLabel?.contains("самовывоз", ignoreCase = true) == true
    if (!ownPickup) return false
    val origin = com.example.myapplication.storeForLabel(item.originLabel)?.abcpOfficeId
    return !origin.isNullOrBlank() && origin != pickupOfficeId
}

/** Срок для «Можно забрать»: самая долгая позиция; перекрёстному самовывозу — не меньше суток. */
fun readyDeliveryHours(items: List<BasketItem>, pickup: Boolean, pickupOfficeId: String?): Int =
    items.maxOfOrNull { b ->
        val base = maxOf(b.deadlineHours, b.deadlineHoursMax)
        val extra = if (pickup && isCrossOfficePickup(b, pickupOfficeId)) PICKUP_TRANSFER_HOURS else 0
        maxOf(base, extra)
    } ?: 0

data class IdName(val id: String, val name: String)

data class ShipmentDate(val date: String, val name: String)

data class CheckoutOptions(
    val payments: List<IdName>,
    val shipmentMethods: List<IdName>,
    val offices: List<IdName>,
    val addresses: List<IdName>,
    val dates: List<ShipmentDate>,
    /** ABCP не запрещает создавать новые адреса доставки (опция basket/options) */
    val canAddAddress: Boolean = true
)

/** Результат оформления: номера созданных заказов и корзины, которые не удалось оформить (частичный сбой). */
data class OrderPlacement(val numbers: List<String>, val failedBasketIds: List<String?> = emptyList())

data class OrderChoice(
    val paymentId: String?,
    val shipmentMethodId: String?,
    /** "0" — самовывоз */
    val addressId: String,
    val officeId: String?,
    val date: String?,
    val comment: String,
    /** Галочка «разрешить проверку менеджером»: уходит заметкой в заказ (и полем API, если включён siteFields). */
    val allowCheckingManager: Boolean = false,
    /** Галочка согласия с условиями: заметка в заказ (и additionalOrderTermsAccepted при siteFields). */
    val termsAccepted: Boolean = false,
    /**
     * Передавать ли поля сайта allow_checking_manager / additionalOrderTermsAccepted прямо в basket/order.
     * В публичном API ABCP они не описаны — по умолчанию выключено, включается настройкой checkout.site_fields
     * только после проверки, что ABCP их принимает.
     */
    val passSiteFields: Boolean = false
)

open class AbcpException(message: String) : Exception(message)

/** Нет связи или таймаут: запрос мог дойти до ABCP, а мог и нет — в отличие от отказа самого ABCP.
 * [originalCause] — исходное исключение (UnknownHostException, ConnectException, SocketTimeoutException и т.п.)
 * для диагностики: есть ли интернет вообще, проблемы с DNS или сервер просто молчит. */
class AbcpNetworkError(message: String, val originalCause: Throwable? = null) : AbcpException(message)

/** Меняли количество (удалить + добавить), а вернуть позицию в корзину не вышло. Экран показывает это диалогом. */
class BasketPositionLost(message: String) : AbcpException(message)

/** Корзины, которые надо очистить и собрать заново: только те, где лежат удаляемые позиции. Остальные не трогаем. */
internal fun basketsToRebuild(all: List<BasketItem>, drop: Set<BasketItem>): Map<String?, List<BasketItem>> {
    val ids = drop.map { it.basketId }.toSet()
    return all.filter { it.basketId in ids }.groupBy { it.basketId }
}

/**
 * Одно ли это предложение поставщика (без itemKey: ABCP меняет его между поисками одного и того же предложения).
 * Пустой/нулевой supplierCode НЕ считаем признаком того же поставщика: иначе склеим два разных оффера.
 */
internal fun sameBasketOffer(brandA: String, numberA: String, supplierA: String,
                              brandB: String, numberB: String, supplierB: String): Boolean {
    val a = cleanSupplierCode(supplierA)
    val b = cleanSupplierCode(supplierB)
    return a.isNotEmpty() && a == b &&
        offerBrandKey(brandA) == offerBrandKey(brandB) && cleanNumber(numberA) == cleanNumber(numberB)
}

/** Сколько штук этой позиции лежит в корзине (itemKey у ABCP меняется между поисками — сверяем бренд, номер и поставщика). */
internal fun basketQuantity(content: List<BasketItem>, b: BasketItem): Int = content.filter {
    it.basketId == b.basketId && sameBasketOffer(it.brand, it.number, it.supplierCode, b.brand, b.number, b.supplierCode)
}.sumOf { it.quantity }

/** Конкретная строка корзины (для проверки результата операции над одной позицией, когда есть дубли). */
internal fun sameBasketLine(a: BasketItem, b: BasketItem): Boolean =
    a.basketId == b.basketId &&
        if (a.positionId.isNotBlank() && b.positionId.isNotBlank()) a.positionId == b.positionId
        else a.itemKey.isNotBlank() && a.itemKey == b.itemKey

internal fun basketLineQuantity(content: List<BasketItem>, b: BasketItem): Int =
    content.filter { sameBasketLine(it, b) }.sumOf { it.quantity }

/**
 * Та же позиция корзины для подсчёта остатка/проверки операции: бренд+номер и либо одинаковый
 * непустой код поставщика, либо (код неизвестен) та же строка/itemKey. Разных поставщиков с пустым кодом не склеиваем.
 */
internal fun basketItemSameOffer(a: BasketItem, b: BasketItem): Boolean {
    if (a.basketId != b.basketId) return false
    if (offerBrandKey(a.brand) != offerBrandKey(b.brand) || cleanNumber(a.number) != cleanNumber(b.number)) return false
    val ca = cleanSupplierCode(a.supplierCode)
    val cb = cleanSupplierCode(b.supplierCode)
    if (ca.isNotEmpty() && cb.isNotEmpty()) return ca == cb
    return sameBasketLine(a, b) || (a.itemKey.isNotBlank() && a.itemKey == b.itemKey)
}

internal fun basketItemQuantity(content: List<BasketItem>, b: BasketItem): Int =
    content.filter { basketItemSameOffer(it, b) }.sumOf { it.quantity.coerceAtLeast(0) }

/** То же ли это предложение поставщика, что и позиция корзины. itemKey не сравниваем при известном коде поставщика. */
internal fun offerMatchesItem(o: Offer, b: BasketItem): Boolean {
    if (offerBrandKey(o.brand) != offerBrandKey(b.brand) || cleanNumber(o.number) != cleanNumber(b.number)) return false
    val oc = cleanSupplierCode(o.supplierCode)
    val bc = cleanSupplierCode(b.supplierCode)
    if (oc.isNotEmpty() && bc.isNotEmpty()) return oc == bc
    // Код хотя бы у одной стороны неизвестен: пустой с пустым не склеиваем, верим только точному itemKey.
    return o.itemKey.isNotBlank() && o.itemKey == b.itemKey
}

/**
 * Сколько всего можно заказать у поставщика: остаток [Offer.availability] вниз до кратности [Offer.packing].
 * null — ABCP остаток не знает (availability <= 0). Если остаток меньше упаковки, разрешаем одну упаковку —
 * меньше поставщик не продаёт.
 */
internal fun maxOrderQuantity(offer: Offer): Int? {
    val avail = offer.availability
    if (avail <= 0) return null
    val pack = offer.packing.coerceAtLeast(1)
    return ((avail / pack) * pack).takeIf { it > 0 } ?: pack
}

/** Сколько ещё можно добавить к уже лежащему в корзине; null — остаток неизвестен, 0 — всё наличие уже там. */
internal fun remainingStock(offer: Offer, alreadyInCart: Int): Int? {
    val max = maxOrderQuantity(offer) ?: return null
    val pack = offer.packing.coerceAtLeast(1)
    return ((max - alreadyInCart.coerceAtLeast(0)).coerceAtLeast(0) / pack) * pack
}

/** Проверка перед добавлением в корзину: уже лежащее количество + новая порция не больше остатка поставщика. */
internal fun ensureCanAdd(offer: Offer, alreadyInCart: Int, quantity: Int) {
    val max = maxOrderQuantity(offer) ?: return   // availability <= 0 — ABCP остаток не сообщил
    if (alreadyInCart.coerceAtLeast(0) + quantity > max) throw QuantityLimitExceeded(max)
}

/** Остаток предложения кешируем на пару минут: «+» в корзине не должен дёргать выдачу на каждое нажатие. */
private const val STOCK_TTL_MS = 2 * 60 * 1000L

/** Разбор ответа не удался (ABCP прислал другой вид данных) — это не «нет интернета». */
internal fun isParseError(e: Throwable): Boolean = e is com.google.gson.JsonParseException || e is IllegalStateException

/** 103: клиенту ещё не включены права на API (включает менеджер по заявке). */
class NoApiAccess(message: String) : AbcpException(message)

/** ABCP ответил на basket/add, но позицию не принял (status=0) — в отличие от сбоя связи. */
class BasketRejected(message: String) : AbcpException(message)

/** Позиция в корзине устарела, и ABCP не удаляет её поштучно — только очисткой корзины. */
class StaleBasketItem(reason: String?) : AbcpException(
    AppConfig.text(
        "cart.stale_item",
        "Цены у поставщика изменились, и удалить эту позицию отдельно не получается"
    ) + (reason?.takeIf { it.isNotBlank() }?.let { ".\n$it" } ?: ".")
)

/** Количество сверх остатка у поставщика: корзина не меняется, экран показывает сообщение. */
class QuantityLimitExceeded(val maxQty: Int) : AbcpException(
    AppConfig.text("cart.stock_limit", "Доступно к заказу {0} шт. — больше добавить нельзя.", maxQty)
)

// ---------- Репозиторий ----------

class AbcpShop(private val session: SessionManager) {

    companion object {
        /** Справочник статусов на час — один на всё приложение */
        @Volatile private var statusCache: Pair<Long, Set<String>>? = null
        /** Поиск вошедшего клиента ушёл на гостевые цены (нет доступа к API) — показать пометку над выдачей */
        @Volatile var guestPrices = false
        /** Запрос получил 103 «нет прав». Назначает App: так этот файл не зависит от экрана заявки на доступ */
        @Volatile var onNoAccess: (() -> Unit)? = null
    }

    private val api = ApiClient.create()
    private val login get() = session.login()
    private val psw get() = session.passMd5()

    /** Гость — не вошёл в аккаунт: поиск идёт через наш сервер с ценами гостевого профиля */
    val isGuest: Boolean get() = !session.isLoggedIn()
    private val server by lazy { com.example.myapplication.server.AppServer(session.context) }
    /** Максимум к заказу по свежей выдаче: ключ offer → Timed(max; 0 — остаток неизвестен) */
    private val stockCache = java.util.concurrent.ConcurrentHashMap<String, Timed<Int>>()
    /** Позиции noReturn из выдачи: переживают перезапуск (ключи с логином), чтобы не пропустить подтверждение */
    private val noReturnKeys: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply {
        addAll(session.noReturnKeys())
    }

    private fun stockKey(brand: String, number: String, itemKey: String, supplierCode: String): String {
        val code = cleanSupplierCode(supplierCode)
        // itemKey у ABCP меняется между поиском и корзиной; при известном коде поставщика ключуем по стабильному признаку
        return if (code.isNotEmpty()) "$login|${offerBrandKey(brand)}|${cleanNumber(number)}|$code"
        else "$login|${offerBrandKey(brand)}|${cleanNumber(number)}|$itemKey"
    }

    private fun noReturnKey(brand: String, number: String, supplierCode: String): String =
        "$login|${offerBrandKey(brand)}|${cleanNumber(number)}|${cleanSupplierCode(supplierCode)}"

    private fun noReturnAnySupplierKey(brand: String, number: String): String =
        "$login|${offerBrandKey(brand)}|${cleanNumber(number)}|*"

    /** Запомнить noReturn из выдачи (включая скрытые строки): basket/content не всегда присылает это поле. */
    private fun rememberNoReturn(offers: List<Offer>) {
        val added = offers.filter { it.noReturn }.flatMap {
            listOf(noReturnKey(it.brand, it.number, it.supplierCode), noReturnAnySupplierKey(it.brand, it.number))
        }
        if (added.isEmpty()) return
        val before = noReturnKeys.size
        noReturnKeys.addAll(added)
        if (noReturnKeys.size > 5000) {
            // не стираем всё: убираем только лишние старые записи
            val iter = noReturnKeys.iterator()
            var remove = noReturnKeys.size - 4000
            while (remove-- > 0 && iter.hasNext()) { iter.next(); iter.remove() }
        }
        if (noReturnKeys.size != before) session.saveNoReturnKeys(noReturnKeys.toSet())
    }

    suspend fun brands(number: String): List<BrandHit> = emptyIfNoResults {
        items(if (isGuest) server.guestBrands(number) else orGuest({ server.guestBrands(number) }) { call { api.searchBrands(login, psw, number) } })
            .mapNotNull { it.toBrandHit() }
    }

    /**
     * Доступ к поиску ещё не включён (заявка у менеджера) — не тупик с ошибкой, а цены гостевого профиля через наш
     * сервер, как без входа. Корзина заработает, когда менеджер включит доступ ([guestPrices] — для пометки на экране).
     */
    private suspend fun orGuest(guest: suspend () -> JsonElement, own: suspend () -> JsonElement): JsonElement = try {
        // Свой поиск прошёл — доступ уже включили: пометку «цены гостя» снимаем, не дожидаясь проверки прав
        own().also { guestPrices = false }
    } catch (e: NoApiAccess) {
        guestPrices = true
        guest()
    }

    suspend fun offers(number: String, brand: String, all: Boolean = false): List<Offer> = emptyIfNoResults {
        items(
            if (isGuest) server.guestOffers(number, brand, all)
            else orGuest({ server.guestOffers(number, brand, all) }) {
                call { api.searchArticles(login, psw, number, brand, disableFiltering = if (all) 1 else 0) }
            }
        )
            .mapNotNull { it.toOffer() }
            .also { rememberNoReturn(it) }
            // Помним noReturn позиции из прошлых выдач: в свежем ответе поле может не прийти, а предупредить нужно
            .map { o ->
                if (!o.noReturn && (noReturnKey(o.brand, o.number, o.supplierCode) in noReturnKeys ||
                        noReturnAnySupplierKey(o.brand, o.number) in noReturnKeys)) o.copy(noReturn = true) else o
            }
            // Цена 0 или меньше — ошибка прайса, отрицательный остаток — аномалия ABCP (резерв/пересорт):
            // клиенту такие строки не показываем. Ноль оставляем как «остаток неизвестен».
            .filter(::offerVisible)
            .sortedWith(compareBy<Offer> { it.price }.thenBy { it.deliveryHours })
    }

    /**
     * «Ничего не нашлось» ABCP присылает ошибкой «No results». Для клиента это пустой список
     * («Предложений не найдено»), а не красная ошибка по-английски (AppMetrica: 563 таких «ошибки» за месяц).
     */
    private inline fun <T> emptyIfNoResults(block: () -> List<T>): List<T> = try {
        block()
    } catch (e: Exception) {
        if (e.message?.contains("no results", ignoreCase = true) == true) emptyList() else throw e
    }

    /**
     * Брендов по номеру несколько, а однозначного нет: голосование поставщиков, как в Прайсере. Кандидаты —
     * [brandCandidates]; по каждому — какие поставщики дают именно этот бренд и номер; выбор — [pickDominant].
     * null — клиент выбирает сам.
     */
    suspend fun dominantBrand(found: List<BrandHit>): BrandVotes =
        // Сервер знает больше (синонимы ABCP «Mahle/Knecht» = MAHLE, уровень фирм, все поставщики) и отвечает одним
        // запросом; недоступен — голосуем здесь, по тем же правилам
        runCatching { serverChoice(found) }.getOrNull() ?: localVotes(found)

    private suspend fun serverChoice(found: List<BrandHit>): BrandVotes? {
        val number = found.firstOrNull()?.number ?: return null
        val o = server.brandChoice(number)
        val brand = o.get("brand")?.takeIf { !it.isJsonNull }?.asString
        val suppliers = o.getAsJsonObject("suppliers")?.entrySet()?.associate { (k, v) -> k to v.asInt }.orEmpty()
        return BrandVotes(found.firstOrNull { it.brand == brand }, suppliers)
    }

    private suspend fun localVotes(found: List<BrandHit>): BrandVotes = kotlinx.coroutines.coroutineScope {
        val counts = brandCandidates(found).map { h ->
            async {
                val fix = cleanNumber(h.number)
                val providers = runCatching { offers(h.number, h.brand) }.getOrDefault(emptyList())
                    .filter { offerBrandKey(it.brand) == offerBrandKey(h.brand) && it.numberFix.equals(fix, true) }
                    .map(::offerProvider).toSet()
                h to providers
            }
        }.awaitAll()
        BrandVotes(pickDominant(found, counts), counts.associate { (h, p) -> h.brand to p.size })
    }

    /** id статусов, которые в ABCP отмечены как конечные (выдано, отказ, возврат…) */
    suspend fun finalStatusIds(): Set<String> {
        statusCache?.let { (at, ids) -> if (System.currentTimeMillis() - at < 3_600_000L) return ids }
        return loadFinalStatusIds().also { statusCache = System.currentTimeMillis() to it }
    }

    private suspend fun loadFinalStatusIds(): Set<String> =
        items(call { api.orderStatuses(login, psw) }).mapNotNull {
            val o = it.asJsonObjectOrNull() ?: return@mapNotNull null
            val fin = o.str("isFinalStatus")
            if (fin == "1" || fin.equals("true", ignoreCase = true)) o.str("id") else null
        }.toSet()

    /**
     * Что клиент искал раньше — без повторов, свежие сверху. В ABCP — раз в 30 минут (раньше — при каждом показе
     * поиска); новые поиски между чтениями дописывает [noteSearched].
     */
    suspend fun history(): List<BrandHit> {
        val owner = login
        MemoryCache.history?.fresh(MemoryCache.HISTORY_TTL_MS, owner)?.let { return it }
        val list = try {
            items(call { api.searchHistory(owner, psw) }).mapNotNull { it.toBrandHit() }.distinctBy(::historyKey)
        } catch (e: NoApiAccess) {
            // Права ещё не включены — не спрашиваем при каждом показе поиска; включат — кэш сбросит проверка прав
            emptyList()
        }
        MemoryCache.history = Timed(list, owner)
        return list
    }

    /** История поиска, если она уже загружена, — показать без запроса (возврат на экран поиска). */
    fun cachedHistory(): List<BrandHit>? = MemoryCache.history?.takeIf { it.owner == login }?.value

    /**
     * Клиент открыл выдачу — дописываем её в «Вы искали» сами, без запроса. Историю ещё не читали — ничего не делаем:
     * ABCP запомнил этот поиск и отдаст его при первом чтении.
     */
    fun noteSearched(brand: String, number: String, description: String) {
        val owner = login
        val old = MemoryCache.history?.takeIf { it.owner == owner } ?: return
        if (brand.isBlank() || number.isBlank()) return
        val list = (listOf(BrandHit(brand, number, description)) + old.value).distinctBy(::historyKey)
        // Время загрузки прежнее: раз в 30 минут история всё равно сверяется с ABCP
        MemoryCache.history = Timed(list, owner, old.at)
    }

    /** «С этим товаром покупают» — статистика магазина меняется медленно: по бренду и номеру помним 30 минут */
    suspend fun advices(brand: String, number: String): List<BrandHit> {
        val key = offerBrandKey(brand) + "|" + cleanNumber(number)
        val owner = login
        MemoryCache.advices[key]?.fresh(MemoryCache.ADVICES_TTL_MS, owner)?.let { return it }
        val list = try {
            // «No results» — тоже ответ: запоминаем пустой список, а не спрашиваем заново
            emptyIfNoResults { items(call { api.advices(owner, psw, brand, number) }).mapNotNull { it.toBrandHit() } }
        } catch (e: NoApiAccess) {
            emptyList()
        }
        // Пока шёл запрос, могли выйти из аккаунта — чужому клиенту ответ не кладём
        if (login == owner) MemoryCache.putAdvices(key, list, owner)
        return list
    }

    /**
     * Все позиции из всех корзин. Если в магазине включена мультикорзина, без basketId ABCP отдаёт
     * только основную — поэтому обходим каждую. (При опции «частичное оформление» ABCP отдаёт только отмеченные.)
     */
    /** Добавить машину в гараж ABCP. kind — что ввёл человек: vin / frame / plate. */
    suspend fun addToGarage(name: String, value: String, kind: String) {
        val key = when (kind) { "vin" -> "vin"; "plate" -> "vehicleRegPlate"; else -> "frame" }
        val fields = auth() + mapOf("name" to name.ifBlank { value }, key to value)
        call(retry = false) { api.garageAdd(fields) }
    }

    suspend fun deleteFromGarage(carId: String) {
        call(retry = false) { api.garageDelete(auth() + mapOf("carId" to carId)) }
    }

    /** Запрос на отмену позиции; возвращает текст ответа ABCP. */
    suspend fun cancelPosition(positionId: String): String {
        val r = call(retry = false) { api.cancelPosition(auth() + mapOf("positionId" to positionId)) }
        return r.asJsonObjectOrNull()?.str("message") ?: AppConfig.text("order.cancel_sent", "Запрос на отмену отправлен")
    }

    suspend fun basket(): List<BasketItem> {
        val baskets = try {
            idNames(call { api.basketMultibasket(login, psw) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: AbcpNetworkError) {
            throw e   // сеть пропала: не подменяем все корзины одной основной
        } catch (e: AbcpException) {
            // «мультикорзины нет»/метод не поддерживается — можно читать основную; сбой/отказ — показываем ошибку
            val m = e.message.orEmpty().lowercase()
            if (m.contains("no results") || m.contains("not found") || m.contains("unknown") ||
                m.contains("not support") || m.contains("не найден") || m.contains("не поддерж")) emptyList()
            else throw e
        }
        if (baskets.size <= 1) return basketContent(baskets.firstOrNull())
        return baskets.flatMap { basketContent(it) }
    }

    private suspend fun basketContent(b: IdName?): List<BasketItem> =
        items(call { api.basketContent(login, psw, b?.id) })
            .mapNotNull { it.toBasketItem()?.copy(basketId = b?.id, basketName = b?.name) }
            .map { withKnownNoReturn(it) }

    /** Одна корзина по её id (null — основная) — для сверки после сбоя. */
    private suspend fun basketContentById(basketId: String?): List<BasketItem> =
        items(call { api.basketContent(login, psw, basketId) })
            .mapNotNull { it.toBasketItem()?.copy(basketId = basketId) }
            .map { withKnownNoReturn(it) }

    private fun withKnownNoReturn(b: BasketItem): BasketItem =
        if (!b.noReturn && (noReturnKey(b.brand, b.number, b.supplierCode) in noReturnKeys ||
                noReturnAnySupplierKey(b.brand, b.number) in noReturnKeys)) b.copy(noReturn = true) else b

    private suspend fun basketItemMatchesOffer(o: Offer, b: BasketItem): Boolean {
        if (offerBrandKey(o.brand) != offerBrandKey(b.brand) || cleanNumber(o.number) != cleanNumber(b.number)) return false
        val oc = cleanSupplierCode(o.supplierCode)
        val rawBc = cleanSupplierCode(b.supplierCode)
        val bc = if (rawBc.isNotEmpty()) rawBc else supplierCodeOrLookup(b)
        return if (oc.isNotEmpty() && bc.isNotEmpty()) oc == bc
        else o.itemKey.isNotBlank() && o.itemKey == b.itemKey
    }

    /**
     * «Повторить заказ», шаг 1 — только подбор, в корзину ничего не кладём: для каждой позиции то же
     * предложение по бренду и номеру, лучшее сейчас (в магазине → быстрее → дешевле), количество — с учётом упаковки.
     * Цены и сроки — сегодняшние; клиент видит их рядом со старой ценой и сам решает, что добавить.
     */
    suspend fun findRepeat(positions: List<RepeatSource>): List<RepeatLine> = coroutineScope {
        // Заказ на 30 позиций по одной ждать долго, а все разом — упрёмся в ограничения ABCP
        val gate = Semaphore(4)
        positions.map { src ->
            async {
                gate.withPermit {
                    val found = try {
                        offers(src.number, src.brand)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Сбой связи — не «нет в продаже»: строка получит checkFailed
                        null
                    }
                    if (found != null) rememberAvailability(found)
                    repeatLine(src, found)
                }
            }
        }.awaitAll()
    }

    /** Шаг 2 — отмеченные строки в корзину. Возвращает, что не добавилось. */
    suspend fun addRepeat(lines: List<RepeatLine>): List<String> =
        lines.filter { it.offer != null }.mapNotNull { l ->
            try {
                addToBasket(l.offer!!, l.qty)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                l.source.title
            }
        }

    /** Запомнить остаток из свежей выдачи: корзина потом не спрашивает ABCP лишний раз. */
    fun rememberAvailability(offers: List<Offer>) {
        if (isGuest) return
        offers.forEach { o ->
            if (o.itemKey.isBlank()) return@forEach
            val max = maxOrderQuantity(o) ?: return@forEach
            stockCache[stockKey(o.brand, o.number, o.itemKey, o.supplierCode)] = Timed(max, login)
        }
    }

    /** Сколько штук этого предложения уже в основной корзине; null — не удалось прочитать корзину. */
    suspend fun countInBasket(o: Offer): Int? {
        if (o.itemKey.isBlank()) return null
        return try {
            basketContentById(null).filter { basketItemMatchesOffer(o, it) }.sumOf { it.quantity }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Максимум к заказу для позиции корзины по текущему предложению того же поставщика.
     * null — предложение не нашлось или остаток неизвестен: не мешаем менять количество.
     */
    private suspend fun maxOrderableFor(b: BasketItem): Int? {
        val key = stockKey(b.brand, b.number, b.itemKey, b.supplierCode)
        val hit = stockCache[key]?.fresh(STOCK_TTL_MS, login)
        if (hit != null) return hit.takeIf { it > 0 }
        val found = try {
            offers(b.number, b.brand)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        val o = found.firstOrNull { basketItemMatchesOffer(it, b) } ?: return null
        val max = maxOrderQuantity(o)
        stockCache[key] = Timed(max ?: 0, login)
        return max
    }

    suspend fun addToBasket(o: Offer, quantity: Int) {
        rememberAvailability(listOf(o))
        // Ошибку чтения корзины пробрасываем: иначе создадим вторую строку с новым itemKey и обойдём остаток.
        val content = basketContentById(null)
        val existing = content.filter { basketItemMatchesOffer(o, it) }
        val totalExisting = existing.sumOf { it.quantity.coerceAtLeast(0) }
        ensureCanAdd(o, totalExisting, quantity)
        if (existing.isEmpty()) {
            setBasketQuantity(o.brand, o.number, o.itemKey, o.supplierCode, quantity)
            return
        }
        val base = existing.firstOrNull { it.errorMessage.isNullOrBlank() && it.quantity > 0 } ?: existing.first()
        // Только увеличиваем существующую строку (её itemKey ABCP знает); старые дубли не удаляем здесь,
        // чтобы сбой на середине не потерял их количество — они останутся отдельными строками до ручного удаления.
        setBasketQuantity(base.brand, base.number, base.itemKey, supplierCodeOrLookup(base), quantity, base.basketId)
    }

    /**
     * Новое количество позиции. ABCP при повторном basket/add прибавляет количество,
     * поэтому увеличение — добавлением разницы, уменьшение — удалением и добавлением заново (как советует документация).
     */
    suspend fun changeQuantity(b: BasketItem, newQty: Int) {
        when {
            newQty == b.quantity -> Unit
            newQty > b.quantity -> {
                val max = maxOrderableFor(b)
                if (max != null) {
                    val content = basketContentById(b.basketId)
                    // Учитываем и дубли той же позиции (старые версии могли создать вторую строку с другим itemKey)
                    val sameTotal = basketItemQuantity(content, b)
                    val others = (sameTotal - b.quantity.coerceAtLeast(0)).coerceAtLeast(0)
                    if (others + newQty > max) throw QuantityLimitExceeded(max)
                }
                setBasketQuantity(b.brand, b.number, b.itemKey, supplierCodeOrLookup(b), newQty - b.quantity, b.basketId)
            }
            newQty <= 0 -> removeFromBasket(b)
            // Между удалением и добавлением уходить нельзя: уйдёт клиент с экрана — позиция пропадёт
            else -> withContext(NonCancellable) {
                try {
                    removeFromBasket(b)
                } catch (e: AbcpNetworkError) {
                    // Ответ на удаление потерялся: позиция на месте — ничего не изменилось, отдаём ошибку;
                    // пропала — удаление прошло, возвращаем её с новым количеством
                    val content = try {
                        basketContentById(b.basketId)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (c: Exception) {
                        throw e
                    }
                    if (basketLineQuantity(content, b) > 0) throw e
                }
                val title = "${b.brand} ${b.number}".trim()
                when (addChecked(b, newQty, byLine = true)) {
                    true -> Unit
                    false -> throw BasketPositionLost(
                        AppConfig.text(
                            "cart.qty_lost",
                            "Изменить количество не получилось, и позиции «{0}» сейчас нет в корзине. " +
                                "Сейчас обновим корзину — добавьте позицию заново.",
                            title
                        )
                    )
                    null -> throw BasketPositionLost(
                        AppConfig.text(
                            "cart.qty_unknown",
                            "Связь прервалась, и мы не успели проверить корзину. Сейчас обновим её — " +
                                "если позиции «{0}» нет, добавьте её заново.",
                            title
                        )
                    )
                }
            }
        }
    }

    /**
     * Добавить позицию с проверкой. Запрос упал — ответ мог потеряться, а позиция лечь в корзину, и слепой повтор
     * задвоил бы количество. Поэтому перечитываем корзину и повторяем (один раз), только если позиции там нет.
     * [already] — сколько таких же штук уже лежит. true — в корзине, false — нет, null — проверить не удалось.
     */
    private suspend fun addChecked(b: BasketItem, qty: Int, already: Int = 0, byLine: Boolean = false): Boolean? {
        repeat(2) {
            try {
                setBasketQuantity(b.brand, b.number, b.itemKey, supplierCodeOrLookup(b), qty, b.basketId)
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val content = try {
                    basketContentById(b.basketId)
                } catch (c: CancellationException) {
                    throw c
                } catch (c: Exception) {
                    return null
                }
                val have = if (byLine) basketLineQuantity(content, b) else basketItemQuantity(content, b)
                if (have > already) return true
            }
        }
        return false
    }

    /**
     * Удаление — тем же набором бренд/номер/itemKey/код поставки с количеством 0. У устаревшей позиции
     * (прайс поставщика обновился) ABCP по этому набору её может не найти — тогда пробуем по коду детали.
     * Не вышло и так — бросаем [StaleBasketItem]: удалить её можно только очисткой корзины ([rebuildBasket]).
     */
    suspend fun removeFromBasket(b: BasketItem) {
        val first = runCatching { setBasketQuantity(b.brand, b.number, b.itemKey, supplierCodeOrLookup(b), 0, b.basketId) }
        if (first.isSuccess) return
        // Нет связи и прочие сбои — не «устарела», показываем как есть
        first.exceptionOrNull()?.let { if (it !is BasketRejected) throw it }
        if (b.code.isNotBlank() && runCatching { removeByCode(b) }.isSuccess) return
        throw StaleBasketItem(first.exceptionOrNull()?.message)
    }

    private suspend fun removeByCode(b: BasketItem) {
        val fields = auth() + (b.basketId?.let { mapOf("basketId" to it) } ?: emptyMap()) + mapOf(
            "positions[0][code]" to b.code,
            "positions[0][itemKey]" to b.itemKey,
            "positions[0][quantity]" to "0"
        )
        val r = call(retry = false) { api.basketAdd(fields) }.asJsonObjectOrNull()
        if (r?.str("status") == "0") throw AbcpException(AppConfig.text("cart.delete_error", "Не удалось удалить позицию"))
    }

    /**
     * Очистить корзину (basket/clear) и положить обратно всё, кроме [drop]. Трогаем только корзины, где есть
     * позиции из [drop]. Возвращает то, что вернуть не удалось (устарело само или подвела связь).
     * Для позиций, которые ABCP не удаляет поштучно.
     */
    suspend fun rebuildBasket(all: List<BasketItem>, drop: Set<BasketItem>): List<String> =
        // Прерывать нельзя: корзина уже очищена, уход с экрана на полпути оставил бы клиента без товаров
        withContext(NonCancellable) {
            val failed = mutableListOf<String>()
            try {
                basketsToRebuild(all, drop).forEach { (basketId, items) ->
                    clearBasket(basketId)
                    val restored = mutableListOf<BasketItem>()
                    items.filter { it !in drop }.forEach { b ->
                        if (addChecked(b, b.quantity, basketItemQuantity(restored, b)) == true) {
                            restored.add(b)
                        } else {
                            failed.add("${b.brand} ${b.number}".trim())
                        }
                    }
                }
            } catch (e: Exception) {
                // Упали на следующей корзине — не теряем список того, что не вернулось в предыдущей
                if (failed.isEmpty()) throw e
                throw AbcpException(
                    com.example.myapplication.ui.userMessage(e, AppConfig.text("cart.clear_error_short", "Не удалось очистить корзину")) +
                        "\n" + AppConfig.text("cart.return_failed", "Не удалось вернуть в корзину: {0}", failed.joinToString())
                )
            }
            failed
        }

    private suspend fun clearBasket(basketId: String?) {
        var lastNet: AbcpNetworkError? = null
        // Очистка идемпотентна: если ответ потерялся, повтор безопасен и подтверждает, что корзина действительно пуста
        repeat(3) { attempt ->
            val r = try {
                call(retry = false) {
                    api.basketClear(auth() + (basketId?.let { mapOf("basketId" to it) } ?: emptyMap()))
                }.asJsonObjectOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AbcpNetworkError) {
                lastNet = e
                if (attempt < 2) {
                    kotlinx.coroutines.delay(400L * (attempt + 1))
                    return@repeat
                }
                // Все повторы не дошли: корзина могла очиститься. Проверяем; не вышло прочитать — считаем,
                // что очистилась, и всё равно пробуем вернуть позиции (иначе клиент остался бы с пустой корзиной)
                val left = try {
                    basketContentById(basketId)
                } catch (c: CancellationException) {
                    throw c
                } catch (c: Exception) {
                    return
                }
                if (left.isEmpty()) return
                throw e
            }
            if (r?.str("status") == "0") throw AbcpException(
                cleanAbcpMessage(r.str("errorMessage")) ?: AppConfig.text("cart.clear_error_short", "Не удалось очистить корзину")
            )
            return
        }
        throw lastNet ?: AbcpException(AppConfig.text("cart.clear_error_short", "Не удалось очистить корзину"))
    }

    /** Код поставки из корзины; если ABCP отдал 0/пусто — пробуем поднять настоящий код из выдачи (сначала точный itemKey). */
    private suspend fun supplierCodeOrLookup(b: BasketItem): String {
        val code = cleanSupplierCode(b.supplierCode)
        if (code.isNotEmpty()) return code
        return try {
            val found = offers(b.number, b.brand)
            val exact = if (b.itemKey.isNotBlank()) found.firstOrNull { it.itemKey == b.itemKey } else null
            if (exact != null) return cleanSupplierCode(exact.supplierCode)
            // По бренду+номеру подставляем код, только если поставщик один — иначе можно взять чужой оффер
            val codes = found.filter {
                offerBrandKey(it.brand) == offerBrandKey(b.brand) && cleanNumber(it.number) == cleanNumber(b.number)
            }.map { cleanSupplierCode(it.supplierCode) }.filter { it.isNotEmpty() }.distinct()
            codes.singleOrNull().orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
    }

    private suspend fun setBasketQuantity(
        brand: String, number: String, itemKey: String, supplierCode: String, quantity: Int,
        basketId: String? = null
    ) {
        val fields = basketQuantityFields(auth(), brand, number, itemKey, supplierCode, quantity, basketId)
        val r = call(retry = false) { api.basketAdd(fields) }.asJsonObjectOrNull()
        if (r?.str("status") == "0") {
            val pos = r.get("positions")?.let { items(it) }?.firstOrNull()?.asJsonObjectOrNull()
            throw BasketRejected(
                explainAbcpError(cleanAbcpMessage(pos?.str("errorMessage")) ?: AppConfig.text("cart.change_error_short", "Не удалось изменить корзину"))
            )
        }
    }

    suspend fun checkoutOptions(basket: List<BasketItem>): CheckoutOptions {
        val minH = basket.minOfOrNull { it.deadlineHours } ?: 0
        val maxH = basket.maxOfOrNull { maxOf(it.deadlineHours, it.deadlineHoursMax) } ?: 0
        // Справочники меняются редко — 30 минут из памяти: повторный заход на оформление — один запрос (даты)
        val owner = login
        val lists = MemoryCache.checkoutLists?.fresh(MemoryCache.CHECKOUT_TTL_MS, owner) ?: CheckoutLists(
            payments = idNames(call { api.paymentMethods(owner, psw) }),
            shipmentMethods = idNames(call { api.shipmentMethods(owner, psw) }),
            offices = idNames(call { api.shipmentOffices(owner, psw) }),
            addresses = idNames(call { api.shipmentAddresses(owner, psw) }),
            // basket/options спрашиваем только при включённой настройке checkout.add_address:
            // у ABCP жёсткие лимиты на «прочие» операции, лишний запрос на каждое оформление не нужен
            canAddAddress = if (AppConfig.text("checkout.add_address", "нет").trim().lowercase() !in setOf("нет", "off", "-", "")) {
                // Опция необязательна: если метод не ответил, считаем, что новый адрес создать можно
                runCatching { basketAddAddressAllowed(call { api.basketOptions(owner, psw) }) }.getOrDefault(true)
            } else false
        ).also { MemoryCache.checkoutLists = Timed(it, owner) }
        return CheckoutOptions(
            payments = lists.payments,
            shipmentMethods = lists.shipmentMethods,
            offices = lists.offices,
            addresses = lists.addresses,
            canAddAddress = lists.canAddAddress,
            // Даты не запоминаем: они зависят от корзины и времени
            dates = items(call { api.shipmentDates(login, psw, minH, maxH) }).mapNotNull {
                val o = it.asJsonObjectOrNull() ?: return@mapNotNull null
                val d = o.str("date") ?: return@mapNotNull null
                ShipmentDate(d, o.str("name") ?: d)
            }
        )
    }

    /**
     * Добавить новый адрес доставки (basket/shipmentAddress) и вернуть его id.
     * В интерфейсе включается настройкой checkout.add_address (по умолчанию выключено).
     */
    suspend fun addShipmentAddress(address: String): String {
        val r = call(retry = false) { api.shipmentAddress(auth() + mapOf("address" to address.trim())) }.asJsonObjectOrNull()
        val id = r?.str("shipmentAddressId")
        if (id.isNullOrBlank()) throw AbcpException(
            cleanAbcpMessage(r?.str("errorMessage")) ?: AppConfig.text("checkout.address_error", "Не удалось добавить адрес")
        )
        // Справочник адресов изменился — следующий заход на оформление перечитает список
        MemoryCache.checkoutLists = null
        return id
    }

    /**
     * Пакетный «с этим товаром покупают» (advices/batch) для списка пар «бренд — номер».
     * Пока не используется в UI: задел на рекомендации в корзине/заказе. Лимит ABCP — 100 позиций.
     * Возвращает map: «бренд|очищенный номер» → список сопутствующих товаров.
     */
    suspend fun advicesBatch(items: List<Pair<String, String>>, limit: Int = 5): Map<String, List<BrandHit>> {
        val list = items.map { it.first.trim() to cleanNumber(it.second) }
            .filter { it.first.isNotBlank() && it.second.isNotBlank() }.distinct().take(100)
        if (list.isEmpty()) return emptyMap()
        val body = JsonObject().apply {
            addProperty("userlogin", login)
            addProperty("userpsw", psw)
            addProperty("limit", limit)
            add("articles", JsonArray().apply {
                list.forEach { (brand, number) ->
                    add(JsonObject().apply {
                        addProperty("brand", brand)
                        addProperty("number", number)
                    })
                }
            })
        }
        val response = try {
            call { api.advicesBatch(body) }
        } catch (e: NoApiAccess) {
            return emptyMap()
        } catch (e: AbcpException) {
            if (e.message?.contains("no results", ignoreCase = true) == true) return emptyMap()
            throw e
        }
        val out = mutableMapOf<String, List<BrandHit>>()
        items(response).forEach { el ->
            val o = el.asJsonObjectOrNull() ?: return@forEach
            val brand = o.str("brand") ?: return@forEach
            val number = o.str("number") ?: return@forEach
            val advices = o.get("advices")?.let { items(it) }.orEmpty().mapNotNull { a ->
                val ao = a.asJsonObjectOrNull() ?: return@mapNotNull null
                val ab = ao.str("brand") ?: return@mapNotNull null
                val an = ao.str("number") ?: return@mapNotNull null
                BrandHit(ab, an, ao.str("description").orEmpty(), total = ao.int("total"))
            }
            out[offerBrandKey(brand) + "|" + cleanNumber(number)] = advices
        }
        return out
    }

    /** Оформляет каждую корзину, где есть позиции. Возвращает номера созданных заказов и список неоформленных корзин. */
    suspend fun placeOrder(c: OrderChoice, basketIds: List<String?> = listOf(null)): OrderPlacement {
        val numbers = mutableListOf<String>()
        val failed = mutableListOf<String?>()
        var lastError: Exception? = null
        for (id in basketIds.distinct()) {
            try {
                numbers += placeOrderOne(c, id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.example.myapplication.Analytics.error("Оформление → basket/order", e)
                lastError = e
                failed += id
            }
        }
        if (numbers.isEmpty()) {
            // Отказ мог быть из-за устаревшего справочника (способ оплаты или адрес убрали) — перечитаем его
            MemoryCache.checkoutLists = null
            throw lastError ?: AbcpException(AppConfig.text("checkout.not_placed", "Заказ не оформлен"))
        }
        return OrderPlacement(numbers, failed)
    }

    private suspend fun placeOrderOne(c: OrderChoice, basketId: String?): List<String> {
        val fields = buildMap {
            basketId?.let { put("basketId", it) }
            putAll(auth())
            c.paymentId?.let { put("paymentMethod", it) }
            c.shipmentMethodId?.let { put("shipmentMethod", it) }
            put("shipmentAddress", c.addressId)
            c.officeId?.let { put("shipmentOffice", it) }
            c.date?.let { put("shipmentDate", it) }
            if (c.comment.isNotBlank()) put("comment", c.comment)
            // Поля формы сайта. В документации basket/order их нет: включаются только настройкой
            // checkout.site_fields=on — после проверки, что ABCP их принимает, иначе заказ может не пройти.
            if (c.passSiteFields) {
                put("allow_checking_manager", if (c.allowCheckingManager) "1" else "0")
                if (c.termsAccepted) put("additionalOrderTermsAccepted", "on")
            }
        }
        val r = call(retry = false) { api.basketOrder(fields) }.asJsonObjectOrNull()
            ?: throw AbcpException(AppConfig.text("checkout.empty_order_response", "Пустой ответ при оформлении заказа"))
        // Даже при status=0 часть позиций может уйти в заказ — смотрим orders
        val numbers = r.get("orders")?.let { items(it) }.orEmpty()
            .mapNotNull { it.asJsonObjectOrNull()?.str("number") }
        if (numbers.isEmpty()) throw AbcpException(
            explainAbcpError(cleanAbcpMessage(r.str("errorMessage")) ?: AppConfig.text("checkout.not_placed", "Заказ не оформлен"))
        )
        return numbers
    }

    private fun auth() = mapOf("userlogin" to login, "userpsw" to psw)

    /** retry только для чтения: повтор basket/add или basket/order задвоил бы позицию/заказ. */
    private suspend fun call(
        retry: Boolean = true,
        request: suspend () -> Response<JsonElement>
    ): JsonElement {
        val resp = try {
            if (retry) performRequestWithRetry { request() } else request()
        } catch (e: java.io.IOException) {
            // Сохраняем причину (DNS, таймаут, отказ соединения) и шлём в метрику с контекстом:
            // тип исключения, включён ли VPN, тип сети (Wi-Fi/мобильная). Так понятно,
            // где именно рвётся связь — у пользователя или у магазина.
            val ctx = session.context
            val err = AbcpNetworkError(networkErrorText(e, ctx), e)
            com.example.myapplication.Analytics.event("network_error", mapOf(
                "where" to "basket_api",
                "kind" to e.javaClass.simpleName,
                "vpn" to com.example.myapplication.Vpn.active,
                "net" to networkType(ctx)
            ))
            throw err
        }
        if (!resp.isSuccessful) {
            val raw = resp.errorBody()?.string()
            val text = prettifyAbcpError(raw, resp.code())
            if (abcpErrorCode(raw) == 103) {
                runCatching { onNoAccess?.invoke() }
                throw NoApiAccess(text)
            }
            throw AbcpException(text)
        }
        return resp.body() ?: throw AbcpException(AppConfig.text("server.empty_response", "Пустой ответ сервера"))
    }
}

// ---------- Разбор JSON ----------

/** Массив или объект-словарь {"0": {...}, "1": {...}} → список элементов. */
internal fun items(e: JsonElement): List<JsonElement> = when {
    e.isJsonArray -> e.asJsonArray.toList()
    e.isJsonObject -> e.asJsonObject.entrySet().map { it.value }.filter { it.isJsonObject }
    else -> emptyList()
}

/**
 * basket/options → можно ли создавать новые адреса доставки.
 * ABCP может прислать options объектом {"disallow_new_shipment_address":"0"} или массивом
 * [{"name":"disallow_new_shipment_address","value":"0"}] — понимаем оба вида; непонятный ответ — «можно».
 */
internal fun basketAddAddressAllowed(e: JsonElement): Boolean {
    val opts = e.takeIf { it.isJsonObject }?.asJsonObject?.get("options") ?: return true
    fun truthy(v: String?): Boolean {
        val s = v?.trim()?.lowercase() ?: return false
        return s == "1" || s == "true" || s == "on" || s == "да" || s == "вкл"
    }
    fun flagFromObject(o: JsonObject): String? {
        o.entrySet().firstOrNull { it.key.equals("disallow_new_shipment_address", ignoreCase = true) }
            ?.value?.takeIf { it.isJsonPrimitive }?.let { return it.asString }
        if (o.entrySet().none { it.value.isJsonPrimitive && it.value.asString.equals("disallow_new_shipment_address", ignoreCase = true) }) return null
        return o.entrySet().firstOrNull {
            it.value.isJsonPrimitive && !it.value.asString.equals("disallow_new_shipment_address", ignoreCase = true)
        }?.value?.asString
    }
    val value: String? = when {
        opts.isJsonObject -> flagFromObject(opts.asJsonObject)
        opts.isJsonArray -> opts.asJsonArray.mapNotNull { it.takeIf { j -> j.isJsonObject }?.asJsonObject }
            .firstNotNullOfOrNull { flagFromObject(it) }
        else -> null
    }
    return !truthy(value)
}

private fun idNames(e: JsonElement): List<IdName> = items(e).mapNotNull {
    val o = it.asJsonObjectOrNull() ?: return@mapNotNull null
    val id = o.str("id") ?: return@mapNotNull null
    IdName(id, o.str("name") ?: id)
}

private fun JsonElement.asJsonObjectOrNull(): JsonObject? = if (isJsonObject) asJsonObject else null

private fun JsonObject.str(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.num(key: String): Double = parseAbcpNumber(str(key))

private fun JsonObject.int(key: String): Int = num(key).toInt()

private fun JsonElement.toBrandHit(): BrandHit? {
    val o = asJsonObjectOrNull() ?: return null
    return BrandHit(
        brand = o.str("brand") ?: return null,
        number = o.str("number") ?: return null,
        description = o.str("description").orEmpty(),
        available = o.str("availability").let { it == "1" || it.equals("true", true) || (it?.toIntOrNull() ?: 0) > 0 }
    )
}

private fun JsonElement.toOffer(): Offer? {
    val o = asJsonObjectOrNull() ?: return null
    val number = o.str("number") ?: return null
    return Offer(
        brand = o.str("brand").orEmpty(),
        number = number,
        numberFix = o.str("numberFix") ?: cleanNumber(number),
        description = o.str("description").orEmpty(),
        price = o.num("price"),
        availability = o.int("availability"),
        packing = o.int("packing").coerceAtLeast(1),
        deliveryHours = o.int("deliveryPeriod"),
        deliveryHoursMax = o.int("deliveryPeriodMax"),
        supplierCode = cleanSupplierCode(o.str("supplierCode")),
        itemKey = o.str("itemKey").orEmpty(),
        supplier = o.str("distributorCode").orEmpty(),
        noReturn = parseNoReturn(o.str("noReturn")),
        badges = parseSupplierBadges(o.str("supplierDescription")),
        deadlineLabel = o.str("deadlineReplace")?.let(::stripHtml)?.takeIf { it.isNotBlank() },
        supplierColor = o.str("supplierColor"),
        images = parseImages(o),
        probability = o.str("deliveryProbability")?.replace(',', '.')?.toDoubleOrNull()
            ?.let { if (it <= 1.0) it * 100 else it }?.toInt()?.takeIf { it > 0 },
        probabilityText = o.str("descriptionOfDeliveryProbability")?.let(::stripHtml)?.takeIf { it.isNotBlank() },
        isUsed = o.str("isUsed").let { it == "1" || it.equals("true", true) },
        updatedAt = o.str("lastUpdateTime"),
        distributorId = o.str("distributorId").orEmpty(),
        confirm = o.int("confirmCount")
    )
}

// ---------- ★N: сколько разных поставщиков предлагают тот же бренд+артикул ----------

/** Бренды, которые разные поставщики пишут по-разному (ключ — после нормализации). */
private val BRAND_ALIASES = mapOf(
    "MANNFILTER" to "MANN", "HYUNDAIKIA" to "HYUNDAIKIA", "HYUNDAIMOBIS" to "HYUNDAIKIA", "MOBIS" to "HYUNDAIKIA",
    "GENERALMOTORS" to "GM", "MERCEDESBENZ" to "MERCEDES", "LEMFORDER" to "LEMFOERDER", "TRW" to "TRW",
)

fun offerArticleKey(s: String) = s.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' || it in 'А'..'Я' || it == 'Ё' }

fun offerBrandKey(s: String): String {
    val k = s.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' || it in 'А'..'Я' || it == 'Ё' }
    return BRAND_ALIASES[k] ?: k
}

/** Склады АвтоДруг (Хрусталёва, ПОР) в ABCP — разные поставщики, но для ★ это один поставщик. */
fun offerProvider(o: Offer): String =
    if (o.inStore && o.deadlineLabel?.contains("самовывоз", ignoreCase = true) == true) "AVTODRUG"
    else o.distributorId.ifBlank { o.supplierCode }

/**
 * ★N по всей выдаче сразу (до сворачивания «ещё N»): для каждого бренда+артикула — сколько разных
 * поставщиков. Нет данных о поставщиках (гость) — оставляем посчитанное сервером.
 */
fun withConfirmations(offers: List<Offer>): List<Offer> {
    if (offers.all { it.distributorId.isBlank() }) return offers
    val groups = HashMap<Pair<String, String>, MutableSet<String>>()
    offers.forEach { o ->
        val key = offerBrandKey(o.brand) to offerArticleKey(o.number)
        if (key.first.isNotEmpty() && key.second.isNotEmpty()) groups.getOrPut(key) { HashSet() } += offerProvider(o)
    }
    return offers.map { o -> o.copy(confirm = groups[offerBrandKey(o.brand) to offerArticleKey(o.number)]?.size ?: 0) }
}

/** ABCP иногда отдаёт supplierCode числом 0 (JsonPrimitive.asString → «0»); basket/add такой код отвергает. */
internal fun cleanSupplierCode(raw: String?): String = raw?.trim()?.takeIf { it != "0" }.orEmpty()

/** ABCP noReturn: «1»/«true»/true → true; пусто/«0»/false → false. */
internal fun parseNoReturn(raw: String?): Boolean =
    raw?.trim()?.let { it == "1" || it.equals("true", ignoreCase = true) } == true

/** Строка выдачи, которую можно показать клиенту: цена > 0 и остаток не отрицательный (отрицательный — аномалия ABCP). */
internal fun offerVisible(o: Offer): Boolean = o.price > 0 && o.availability >= 0

/** Поля basket/add для изменения количества; при отсутствии кода поставки поле не отправляем вовсе. */
internal fun basketQuantityFields(
    auth: Map<String, String>,
    brand: String, number: String, itemKey: String, supplierCode: String, quantity: Int,
    basketId: String? = null
): Map<String, String> {
    val code = cleanSupplierCode(supplierCode).takeIf { it.isNotEmpty() }
    return auth + (basketId?.let { mapOf("basketId" to it) } ?: emptyMap()) + mapOf(
        "positions[0][brand]" to brand,
        "positions[0][number]" to number,
        "positions[0][itemKey]" to itemKey,
        "positions[0][quantity]" to quantity.toString()
    ) + (code?.let { mapOf("positions[0][supplierCode]" to it) } ?: emptyMap())
}

private fun JsonElement.toBasketItem(): BasketItem? {
    val o = asJsonObjectOrNull() ?: return null
    return BasketItem(
        brand = o.str("brand").orEmpty(),
        number = o.str("number") ?: return null,
        description = o.str("description").orEmpty(),
        price = o.num("priceInSiteCurrency").takeIf { it > 0 } ?: o.num("price"),
        quantity = o.int("quantity"),
        deadlineHours = o.int("deadline"),
        deadlineHoursMax = o.int("deadlineMax"),
        supplierCode = cleanSupplierCode(o.str("supplierCode")),
        itemKey = o.str("itemKey").orEmpty(),
        positionId = o.str("positionId").orEmpty(),
        packing = o.int("packing").coerceAtLeast(1),
        errorMessage = cleanAbcpMessage(o.str("errorMessage")),
        code = o.str("code").orEmpty(),
        originLabel = listOf("deadlineReplace", "deadlineLabel", "distributorName", "supplierName", "supplier", "distributor")
            .firstNotNullOfOrNull { key -> o.str(key)?.let(::stripHtml)?.takeIf { it.isNotBlank() } },
        noReturn = parseNoReturn(o.str("noReturn"))
    )
}

/**
 * supplierDescription — HTML-значки с сайта: <i class="… red" data-original-title="Сторонний склад">.
 * Берём подсказку (data-original-title/title) и цвет по классу; если значков нет — просто текст без тегов.
 */
fun parseSupplierBadges(html: String?): List<SupplierBadge> {
    if (html.isNullOrBlank()) return emptyList()
    val icons = Regex("<i\\b[^>]*>").findAll(html).mapNotNull { m ->
        val tag = m.value
        val title = Regex("data-original-title=\"([^\"]*)\"").find(tag)?.groupValues?.get(1)
            ?.takeIf { it.isNotBlank() }
            ?: Regex("\\btitle=\"([^\"]*)\"").find(tag)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val cls = Regex("class=\"([^\"]*)\"").find(tag)?.groupValues?.get(1).orEmpty()
        val kind = when {
            Regex("\\b(red|danger)\\b").containsMatchIn(cls) -> BadgeKind.Bad
            Regex("\\b(blue|green|success)\\b").containsMatchIn(cls) -> BadgeKind.Good
            else -> BadgeKind.Info
        }
        val icon = Regex("\\bfa-(?!solid|regular|brands)([a-z0-9-]+)").find(cls)?.groupValues?.get(1)
        val color = Regex("\\b(red|blue|yellow|green|orange|gray|grey)\\b").find(cls)?.groupValues?.get(1)
        SupplierBadge(unescape(title), kind, icon, color)
    }.toList()
    if (icons.isNotEmpty()) return icons
    val text = stripHtml(html)
    return if (text.isBlank()) emptyList() else listOf(SupplierBadge(text, BadgeKind.Info))
}

/**
 * Текст ошибки ABCP для человека: сайт присылает HTML («Внимание!<br> цена и/или наличие…»)
 * и служебную приписку «The resource is blocked». Переносы <br> сохраняем, остальную разметку убираем.
 */
fun cleanAbcpMessage(s: String?): String? {
    if (s.isNullOrBlank()) return null
    val text = unescape(
        s.replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>"), "\n").replace(Regex("<[^>]+>"), " ")
    ).replace(Regex("(?i)the resource is blocked\\.?"), "")
    return text.lines().map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
        .joinToString("\n").ifBlank { null }
}

/** ABCP не оформил заказ, потому что у позиций в корзине изменились цена или наличие. */
fun isBasketChanged(message: String?): Boolean {
    val m = message?.lowercase() ?: return false
    return ("изменил" in m || "изменились" in m) && ("цен" in m || "налич" in m)
}

fun stripHtml(s: String): String =
    unescape(s.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim()

private fun unescape(s: String) = s.replace("&nbsp;", " ").replace("&quot;", "\"")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&#039;", "'").replace("&amp;", "&")

/** Картинки: ABCP может отдать images (строки или объекты с name/url). Имя файла → imgcdn.abcp.ru. */
private fun parseImages(o: JsonObject): List<String> {
    val raw = listOf("images", "image", "imageUrl", "photos").firstNotNullOfOrNull { o.get(it) } ?: return emptyList()
    val names = when {
        raw.isJsonPrimitive -> raw.asString.split(',')
        else -> items(raw).ifEmpty { if (raw.isJsonArray) raw.asJsonArray.toList() else emptyList() }.mapNotNull { e ->
            when {
                e.isJsonPrimitive -> e.asString
                e.isJsonObject -> e.asJsonObject.str("url") ?: e.asJsonObject.str("name")
                else -> null
            }
        }
    }
    return names.map { it.trim() }.filter { it.isNotBlank() }.map { n ->
        when {
            n.startsWith("http") -> n
            n.startsWith("//") -> "https:$n"
            else -> "https://imgcdn.abcp.ru/p/full/${n.removePrefix("/")}"
        }
    }.distinct()
}

// ---------- Форматирование ----------

/** Как numberFix у ABCP: только буквы и цифры, верхний регистр. */
fun cleanNumber(s: String): String = s.uppercase().filter { it.isLetterOrDigit() }

private val rub = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale("ru")).apply { groupingSeparator = ' ' })
private val rubWhole = DecimalFormat("#,##0", DecimalFormatSymbols(Locale("ru")).apply { groupingSeparator = ' ' })

/** Целые суммы — без копеек («820 ₽»), дробные — с копейками («820,50 ₽»). */
fun formatRub(v: Double): String {
    val kopecks = Math.round(v * 100)
    return (if (kopecks % 100 == 0L) rubWhole.format(kopecks / 100) else rub.format(v)) + " ₽"
}

private val MONTHS_SHORT: List<String> get() = listOf(
    AppConfig.text("date.month.1", "янв."), AppConfig.text("date.month.2", "февр."),
    AppConfig.text("date.month.3", "мар."), AppConfig.text("date.month.4", "апр."),
    AppConfig.text("date.month.5", "мая"), AppConfig.text("date.month.6", "июн."),
    AppConfig.text("date.month.7", "июл."), AppConfig.text("date.month.8", "авг."),
    AppConfig.text("date.month.9", "сент."), AppConfig.text("date.month.10", "окт."),
    AppConfig.text("date.month.11", "нояб."), AppConfig.text("date.month.12", "дек.")
)
private val ABCP_DATE_RU = Regex("^(\\d{2})\\.(\\d{2})\\.(\\d{4})(?:[ T](\\d{2}):(\\d{2})(?::\\d{2})?)?$")
private val ABCP_DATE = Regex("^(\\d{4})-(\\d{2})-(\\d{2})(?:[ T](\\d{2}):(\\d{2})(?::\\d{2})?)?$")

/**
 * Дата ABCP для человека: «2026-11-10 14:23:05» → «10 нояб., 14:23», «2026-11-10» → «10 нояб.».
 * Год — только если не текущий («10 нояб. 2025»). Нераспознанное возвращаем как есть. now — для тестов.
 */
fun formatAbcpDate(raw: String?, now: Long = System.currentTimeMillis()): String {
    val s = raw?.trim().orEmpty()
    // Дату статуса позиции ABCP отдаёт по-русски: «25.09.2026» или «25.09.2026 17:03» (телефон 13.11)
    val ru = ABCP_DATE_RU.find(s)
    val m = ABCP_DATE.find(s) ?: ru ?: return s
    val year = (if (ru != null) m.groupValues[3] else m.groupValues[1]).toInt()
    val month = m.groupValues[2].toInt()
    val day = (if (ru != null) m.groupValues[1] else m.groupValues[3]).toInt()
    if (month !in 1..12 || day !in 1..31) return s
    val thisYear = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
    val date = "$day ${MONTHS_SHORT[month - 1]}" + if (year != thisYear) " $year" else ""
    val time = if (m.groupValues[4].isNotEmpty()) ", ${m.groupValues[4]}:${m.groupValues[5]}" else ""
    return date + time
}

/** Срок предложения: подпись магазина (deadlineReplace) важнее часов. */
fun Offer.deliveryText(): String = deadlineLabel ?: formatDelivery(deliveryHours, deliveryHoursMax)

/**
 * Срок как на сайте — датой: сейчас + часы поставки («25 сент.», «3–5 окт.»).
 * Сегодня/завтра — словами. now передаётся для тестов.
 */
fun formatDelivery(hours: Int, hoursMax: Int = 0, now: Long = System.currentTimeMillis()): String {
    if (hours <= 0) return AppConfig.text("date.today", "сегодня")
    val from = dateAfter(now, hours)
    val to = if (hoursMax > hours) dateAfter(now, hoursMax) else from
    val a = dayLabel(now, from)
    val b = dayLabel(now, to)
    return when {
        a == b -> a
        // один месяц: «3–5 окт.»
        monthFmt.format(from.time) == monthFmt.format(to.time) && a.first().isDigit() ->
            "${from.get(Calendar.DAY_OF_MONTH)}–$b"
        else -> "$a – $b"
    }
}

private val dayFmt get() = SimpleDateFormat("d MMM", Locale("ru"))
private val monthFmt get() = SimpleDateFormat("MMM yyyy", Locale("ru"))

private fun dateAfter(now: Long, hours: Int): Calendar =
    Calendar.getInstance().apply { timeInMillis = now + hours * 3_600_000L }

private fun dayLabel(now: Long, c: Calendar): String {
    val today = Calendar.getInstance().apply { timeInMillis = now }
    val days = daysBetween(today, c)
    return when (days) {
        0 -> AppConfig.text("date.today", "сегодня")
        1 -> AppConfig.text("date.tomorrow", "завтра")
        else -> dayFmt.format(c.time)
    }
}

private fun daysBetween(a: Calendar, b: Calendar): Int {
    fun startOfDay(c: Calendar) = (c.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return ((startOfDay(b) - startOfDay(a)) / 86_400_000L).toInt()
}

fun formatAvailability(a: Int): String =
    if (a > 0) AppConfig.text("stock.available", "Наличие {0} шт.", a)
    else AppConfig.text("stock.checking", "Наличие уточняется")


/** ABCP отдаёт числа по-разному: 4630, "4630.00", "4 630,00" (пробел — разделитель тысяч, бывает неразрывный). */
fun parseAbcpNumber(s: String?): Double =
    s?.filterNot { it == ' ' || it == '\u00A0' || it == '\u202F' }?.replace(',', '.')?.toDoubleOrNull() ?: 0.0

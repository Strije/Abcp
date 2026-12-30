package com.example.myapplication

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** Настройки как они пришли с сервера; значения по умолчанию — то, с чем приложение живёт без сервера. */
internal data class AppConfigData(
    val minVersion: Int = 0,
    val updateText: String = "",
    val noticeText: String = "",
    val noticeLink: String = "",
    val hoursText: String = DEFAULT_HOURS_TEXT,
    val schedule: Schedule = DEFAULT_SCHEDULE,
    val stores: List<Store> = DEFAULT_STORES,
    val city: String = DEFAULT_CITY,
    val chatUrl: String = DEFAULT_CHAT_URL,
    val consultUrl: String = "",
    val webScreens: Map<String, String> = emptyMap(),
    val maxUrl: String = DEFAULT_MAX_URL,
    val flags: Map<String, Boolean> = DEFAULT_FLAGS,
    /** Тексты экранов: «ключ → строка». Меняются с сервера или страницей avtodrug92.ru/api, без выпуска версии. */
    val texts: Map<String, String> = emptyMap()
)

private const val DEFAULT_HOURS_TEXT = "Пн–Пт 9:00–19:00 · Сб–Вс 9:00–17:00"
private const val DEFAULT_CITY = "Севастополь"
/** Онлайн-чат открытой линии Битрикс24 (тот же, что виджет на сайте) — сообщения идут в CRM */
private const val DEFAULT_CHAT_URL = "https://bitrix.freno.ru/online/avtodrug"
/** Запасной канал — MAX (ссылка с сайта) */
private const val DEFAULT_MAX_URL = "https://max.ru/u/f9LHodD0cOLBKIaHZWQOl7LRIia77YiAfQxW7VJqyO8pcPEmbXQwXlarPNY"

/** abcpOfficeId — офис в ABCP (cp/offices): «Первый офис» = Хрусталёва, «Второй офис» = Окт. Революции */
private val DEFAULT_STORES = listOf(
    Store("ул. Хрусталёва, 111", "+79782195625", "+7 (978) 219-56-25", "27993", "Хрусталёва, 111", DEFAULT_CITY, 44.561812, 33.521239),
    Store("пр. Октябрьской Революции, 20", "+79785407888", "+7 (978) 540-78-88", "60602", "Октябрьской Революции, 20", DEFAULT_CITY, 44.593816, 33.453569)
)

private val WEEKDAY = DayHours(9 * 60, 19 * 60)
private val WEEKEND = DayHours(9 * 60, 17 * 60)
internal val DEFAULT_SCHEDULE = Schedule(
    week = listOf(WEEKDAY, WEEKDAY, WEEKDAY, WEEKDAY, WEEKDAY, WEEKEND, WEEKEND),
    closed = emptySet(),
    arrivals = listOf(15 * 60)
)

private val DEFAULT_FLAGS = mapOf(
    "brand_autopick" to true, "vpn_warning" to true, "guest_prices" to true,
    // Список заказов с позициями (частичная готовность). off — старый запрос без позиций, если что-то пойдёт не так
    "orders_format_p" to true
)

/**
 * Настройки, которые меняются без выпуска версии: контакты и часы магазинов, объявление на главной,
 * минимальная версия, переключатели функций и тексты экранов. Сервер отдаёт их в GET /v1/app-config;
 * нет сети или метода — живём на последней удачной копии, а до неё — на значениях по умолчанию.
 */
object AppConfig {
    private const val PREFS = "app_config" // не abcp_session: выход из аккаунта настройки не сбрасывает
    private const val KEY = "json"
    private const val KEY_PAGE = "page"
    private const val EVERY = 30 * 60_000L
    /** Неудачный запрос настроек повторяем через минуту, а не ждём полчаса */
    private const val FAIL_RETRY_MS = 60_000L

    private var app: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    @Volatile private var lastTry = 0L

    // Настройки с сервера и строки со страницы магазина avtodrug92.ru/api (страница важнее — см. PageConfig.kt)
    @Volatile private var serverData = AppConfigData()
    @Volatile private var pageData: Map<String, String> = emptyMap()

    // Состояние Compose: экраны, которые читают настройки, перерисуются сами, когда придёт свежая копия
    private var data by mutableStateOf(AppConfigData())

    private fun rebuild() {
        data = applyPageConfig(serverData, pageData)
    }

    /** Страницу магазина прочитали (это делает ServerAddress): применяем её строки настроек и запоминаем их. */
    fun applyPage(pageText: String) {
        val map = parsePageConfig(pageText)
        pageData = map
        rebuild()
        runCatching {
            app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
                ?.putString(KEY_PAGE, com.google.gson.Gson().toJson(map))?.apply()
        }
    }

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        app = c
        val prefs = runCatching { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }.getOrNull()
        prefs?.getString(KEY, null)?.let { parseAppConfig(it) }?.let { serverData = it }
        prefs?.getString(KEY_PAGE, null)?.let { saved ->
            runCatching {
                JsonParser.parseString(saved).asJsonObject.entrySet()
                    .filter { it.value.isJsonPrimitive }.associate { it.key to it.value.asString }
            }.getOrNull()
        }?.let { pageData = it }
        rebuild()
        refresh()
    }

    /**
     * Обновить в фоне, не чаще раза в 30 минут. Любая ошибка — молча остаёмся на прежних настройках
     * и пробуем снова через минуту (раньше одна сетевая ошибка блокировала обновление на полчаса).
     * force — проверить сейчас (например, экран не нашёл свой адрес в настройках).
     */
    fun refresh(force: Boolean = false) {
        val ctx = app ?: return
        val now = System.currentTimeMillis()
        if (!force && lastTry != 0L && now - lastTry < EVERY) return
        if (!running.compareAndSet(false, true)) return
        lastTry = now
        scope.launch {
            var saved = false
            try {
                val text = com.example.myapplication.server.AppServer(ctx).appConfig()
                val fresh = parseAppConfig(text) ?: return@launch
                serverData = fresh
                rebuild()
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, text).apply()
                saved = true
            } catch (_: Exception) {
                // нет сети, 404 (метода ещё нет), мусор в ответе — не страшно
            } finally {
                if (!saved) lastTry = System.currentTimeMillis() - EVERY + FAIL_RETRY_MS
                running.set(false)
            }
        }
    }

    /** Переключатель функции; о незнакомом имени сервер не знает — берём default. */
    fun flag(name: String, default: Boolean = true): Boolean = data.flags[name] ?: default

    /** Сколько заказов запрашивать у ABCP (настройка `orders.limit`, 50..500, по умолчанию 200). */
    fun ordersLimit(): Int = parseOrdersLimit(data.texts["orders.limit"])

    /** Сколько позиций запрашивать за раз у /v1/images (настройка `images.batch`, 1..40, по умолчанию 10). */
    fun imagesBatch(): Int = parseImagesBatch(data.texts["images.batch"])

    /**
     * Текст экрана: что пришло с сервера или со страницы avtodrug92.ru/api, иначе — зашитый в код default.
     * Ключи латинские, через точку: home.search_hint, onboarding.1.title, tile.orders.sub.
     * В тексте можно писать {0}, {1} — подставятся args: «Показать ещё {0}» + 5.
     * Читается в Compose как обычное состояние: придёт свежая копия — экран перерисуется сам.
     */
    fun text(key: String, default: String, vararg args: Any): String =
        formatText(data.texts[key] ?: default, args)

    /**
     * Русское склонение по числу: 1 цифра, 2 цифры, 5 цифр. Сервер может задать все три формы
     * ключами «ключ.one», «ключ.few», «ключ.many» — тогда формулировку можно менять без релиза.
     */
    fun pluralText(
        key: String, one: String, few: String, many: String, count: Int, vararg args: Any
    ): String {
        val form = pluralForm(count)
        val default = when (form) { "one" -> one; "few" -> few; else -> many }
        return text("$key.$form", default, count, *args)
    }

    /** Версии ниже этой показываем просьбу обновиться */
    val minVersion: Int get() = data.minVersion
    val updateText: String get() = data.updateText
    /** Объявление на главной (пусто — нет) и ссылка по нажатию (пусто — без перехода) */
    val noticeText: String get() = data.noticeText
    val noticeLink: String get() = data.noticeLink
    val hoursText: String get() = data.hoursText
    val stores: List<Store> get() = data.stores
    val city: String get() = data.city
    val chatUrl: String get() = data.chatUrl
    val consultUrl: String get() = data.consultUrl
    val webScreens: Map<String, String> get() = data.webScreens
    val maxUrl: String get() = data.maxUrl
    /** Часы работы, закрытые дни и время привоза — для расчёта, когда можно забрать заказ ([pickupEstimate]) */
    val schedule: Schedule get() = data.schedule

    /** Адрес магазина по номеру офиса ABCP; null — такого офиса в настройках нет. */
    fun officeName(officeId: String): String? =
        data.stores.firstOrNull { it.abcpOfficeId.isNotBlank() && it.abcpOfficeId == officeId }?.address
}

// ---------- разбор ответа сервера ----------

private fun JsonElement?.cfgString(): String? =
    this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

private fun JsonObject.cfgObj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.cfgArr(key: String): JsonArray? = get(key)?.takeIf { it.isJsonArray }?.asJsonArray

/** Настройка `orders.limit`: число 50..500, мусор/пусто — 200. */
internal fun parseOrdersLimit(raw: String?): Int =
    raw?.trim()?.toIntOrNull()?.coerceIn(50, 500) ?: 200

/** Настройка `images.batch`: число 1..40, мусор/пусто — 10. */
internal fun parseImagesBatch(raw: String?): Int =
    raw?.trim()?.toIntOrNull()?.coerceIn(1, 40) ?: 10

/** Ключ текста: латиница, цифры, точка и подчёркивание — чтобы на странице сайта не появилось что попало. */
private val TEXT_KEY = Regex("^[a-z0-9_.]{1,60}$")
private const val TEXT_MAX = 500

/** Форма слова после числа: 1 — one, 2–4 — few, остальные — many (11–14 тоже many). */
internal fun pluralForm(count: Int): String {
    val n = kotlin.math.abs(count)
    val mod10 = n % 10
    val mod100 = n % 100
    return when {
        mod10 == 1 && mod100 != 11 -> "one"
        mod10 in 2..4 && mod100 !in 12..14 -> "few"
        else -> "many"
    }
}

/**
 * «Показать ещё {0}» + 5 → «Показать ещё 5». Лишние аргументы не мешают, неизвестные {N} остаются как есть:
 * ошибка в настройке не должна превращать кнопку в пустую строку.
 */
internal fun formatText(template: String, args: Array<out Any>): String {
    if (args.isEmpty()) return template
    var out = template
    args.forEachIndexed { i, a -> out = out.replace("{$i}", a.toString()) }
    return out
}

/** «texts»: {«home.search_hint»: «…»}. Значения не-строки, пустые и ключи не по правилам пропускаем. */
private fun parseTexts(o: JsonObject?): Map<String, String> = o?.entrySet().orEmpty().mapNotNull { (k, v) ->
    val value = v.cfgString()?.trim()?.take(TEXT_MAX) ?: return@mapNotNull null
    val key = k.trim().lowercase()
    if (value.isEmpty() || !TEXT_KEY.matches(key)) null else key to value
}.toMap()

/** «09:00» → минуты от полуночи; null — не время. */
internal fun parseClock(s: String?): Int? {
    val m = Regex("^(\\d{1,2}):(\\d{2})$").find(s?.trim() ?: return null) ?: return null
    val h = m.groupValues[1].toInt()
    val min = m.groupValues[2].toInt()
    return if (h <= 24 && min <= 59 && h * 60 + min <= 24 * 60) h * 60 + min else null
}

/** Неделя целиком или никак: семь дней, каждый — null (выходной) или [«с», «до»]. */
private fun parseWeek(arr: JsonArray?): List<DayHours?>? {
    if (arr == null || arr.size() != 7) return null
    return arr.map { e ->
        if (e.isJsonNull) return@map null
        if (!e.isJsonArray || e.asJsonArray.size() != 2) return null
        val open = parseClock(e.asJsonArray[0].cfgString()) ?: return null
        val close = parseClock(e.asJsonArray[1].cfgString()) ?: return null
        if (close <= open) return null
        DayHours(open, close)
    }
}

/** Координата из JSON: число или строка («44.561812», можно с запятой); мусор и выход за пределы — null. */
private fun JsonObject.coord(key: String, limit: Double): Double? {
    val el = get(key)?.takeIf { it.isJsonPrimitive } ?: return null
    val p = el.asJsonPrimitive
    val v = if (p.isNumber) runCatching { p.asDouble }.getOrNull()
    else p.asString.trim().replace(',', '.').toDoubleOrNull()
    return v?.takeIf { it.isFinite() && it in -limit..limit }
}

/** Свой график магазина из необязательного объекта schedule: text + week + closed + arrivals. */
private fun parseStoreHours(o: JsonObject?): StoreHours? {
    if (o == null) return null
    val week = parseWeek(o.cfgArr("week")) ?: return null
    val closed = o.cfgArr("closed")
        ?.mapNotNull { it.cfgString()?.trim()?.takeIf { d -> Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(d) } }?.toSet()
        ?: emptySet()
    val arrivals = o.cfgArr("arrivals")?.mapNotNull { parseClock(it.cfgString()) }?.sorted() ?: emptyList()
    val text = o.get("text").cfgString()?.trim().orEmpty()
    return StoreHours(text, Schedule(week, closed, arrivals))
}

private fun parseStores(arr: JsonArray?): List<Store>? = arr?.mapNotNull { e ->
    val o = e.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
    val address = o.get("address").cfgString()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    val phone = o.get("phone").cfgString()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    Store(
        address = address,
        phone = phone,
        phoneDisplay = o.get("phone_display").cfgString()?.takeIf { it.isNotBlank() } ?: phone,
        abcpOfficeId = o.get("office_id").cfgString().orEmpty(),
        name = o.get("name").cfgString()?.takeIf { it.isNotBlank() } ?: address,
        city = o.get("city").cfgString()?.trim().orEmpty(),
        lat = o.coord("lat", 90.0),
        lon = o.coord("lon", 180.0),
        hours = parseStoreHours(o.get("schedule")?.takeIf { it.isJsonObject }?.asJsonObject)
    )
}?.takeIf { it.isNotEmpty() }

/**
 * Ответ /v1/app-config → настройки. Каждое поле разбирается отдельно: нет поля или оно не того вида —
 * для него остаётся значение по умолчанию, остальные применяются. null — это вообще не объект JSON
 * (страница ошибки, обрывок): такой ответ не должен затереть прежние настройки.
 */
internal fun parseAppConfig(json: String): AppConfigData? {
    val root = runCatching { JsonParser.parseString(json) }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val def = AppConfigData()
    val notice = root.cfgObj("notice")
    val hours = root.cfgObj("hours")
    val closed = hours?.cfgArr("closed")
        ?.mapNotNull { it.cfgString()?.trim()?.takeIf { d -> Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(d) } }?.toSet()
    // Пустой список привозов — тоже настройка («привозов нет»); а список из одного мусора — ошибка, берём обычный
    val arrivalsRaw = root.cfgArr("arrivals")
    val arrivals: List<Int>? = if (arrivalsRaw == null) null else {
        val times = arrivalsRaw.mapNotNull { parseClock(it.cfgString()) }.sorted()
        if (times.isNotEmpty() || arrivalsRaw.size() == 0) times else null
    }
    val flags = root.cfgObj("flags")?.entrySet()
        ?.filter { it.value.isJsonPrimitive && it.value.asJsonPrimitive.isBoolean }
        ?.associate { it.key to it.value.asBoolean }
    fun url(key: String) = root.get(key).cfgString()?.trim()?.takeIf { it.startsWith("https://") }
    return AppConfigData(
        minVersion = root.get("min_version")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.let { runCatching { it.asInt }.getOrNull() } ?: def.minVersion,
        updateText = root.get("update_text").cfgString()?.trim() ?: def.updateText,
        noticeText = notice?.get("text").cfgString()?.trim() ?: def.noticeText,
        noticeLink = notice?.get("link").cfgString()?.trim() ?: def.noticeLink,
        hoursText = hours?.get("text").cfgString()?.takeIf { it.isNotBlank() } ?: def.hoursText,
        schedule = Schedule(
            week = parseWeek(hours?.cfgArr("week")) ?: def.schedule.week,
            closed = closed ?: def.schedule.closed,
            arrivals = arrivals ?: def.schedule.arrivals
        ),
        stores = parseStores(root.cfgArr("stores")) ?: def.stores,
        city = root.get("city").cfgString()?.trim()?.takeIf { it.isNotEmpty() } ?: def.city,
        chatUrl = url("chat_url") ?: def.chatUrl,
        consultUrl = url("consult_url") ?: def.consultUrl,
        webScreens = root.cfgObj("web_screens")?.entrySet()
            ?.associate { it.key to it.value.cfgString()?.trim().orEmpty() }
            ?.filter { (k, v) -> Regex("^[a-z0-9_-]{1,40}$").matches(k) && v.startsWith("https://") && !v.contains(' ') }
            ?: def.webScreens,
        maxUrl = url("max_url") ?: def.maxUrl,
        flags = def.flags + flags.orEmpty(),
        texts = parseTexts(root.cfgObj("texts"))
    )
}

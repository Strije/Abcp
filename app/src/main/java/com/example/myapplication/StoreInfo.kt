package com.example.myapplication

import android.net.Uri
import java.util.Locale

/**
 * Магазин. abcpOfficeId — офис в ABCP (cp/offices): «Первый офис» = Хрусталёва, «Второй офис» = Окт. Революции.
 * name — короткое название (по умолчанию — адрес). lat/lon — точные координаты для карты; null — искать по адресу.
 */
data class Store(
    val address: String,
    val phone: String,
    val phoneDisplay: String,
    val abcpOfficeId: String,
    val name: String = address,
    /** Город магазина; пусто — берётся общий city из настроек (старые конфиги без города). */
    val city: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    /** Свой график магазина; null — общий график из настроек. */
    val hours: StoreHours? = null
)

/** Город магазина: своё поле, а если его нет — общий город из настроек. */
fun Store.cityIn(defaultCity: String): String = city.ifBlank { defaultCity }

/** Город, адрес и (если заданы в настройках) координаты магазина для карты. */
data class RoutePlace(
    val city: String,
    val address: String,
    val lat: Double? = null,
    val lon: Double? = null
) {
    val query: String get() = if (address.startsWith(city, ignoreCase = true)) address else "$city, $address"

    /**
     * geo-ссылка для карты: есть координаты — ставим точку ровно по ним (label — подпись метки),
     * нет координат — ищем по «город, адрес». geo: понимают Яндекс.Карты, Google Карты и другие.
     */
    fun geoUri(label: String? = null): String {
        val latitude = lat
        val longitude = lon
        if (latitude != null && longitude != null && latitude in -90.0..90.0 && longitude in -180.0..180.0) {
            val point = String.format(Locale.US, "%.6f,%.6f", latitude, longitude)
            val title = label?.trim().orEmpty().ifEmpty { query }
            return "geo:$point?q=$point(${Uri.encode(title)})"
        }
        return "geo:0,0?q=${Uri.encode(query)}"
    }
}

fun routePlace(address: String, fallbackCity: String): RoutePlace {
    val a = address.trim()
    if (a.isEmpty()) return RoutePlace(fallbackCity.trim(), "")
    val store = AppConfig.stores.firstOrNull {
        it.address.equals(a, ignoreCase = true) || it.name.equals(a, ignoreCase = true)
    }
    val city = store?.cityIn(AppConfig.city)?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackCity.trim()
    // Если адрес уже начинается с города — не повторяем его в запросе
    val clean = if (city.isNotEmpty() && a.startsWith(city, ignoreCase = true)) {
        a.substring(city.length).trimStart(' ', ',', '-').ifEmpty { a }
    } else a
    return RoutePlace(city, clean, store?.lat, store?.lon)
}

fun routeQuery(address: String, fallbackCity: String): String = routePlace(address, fallbackCity).query

/**
 * Магазин по подписи склада из ABCP: «Хрусталева 111 (самовывоз)», «ПОР20 (самовывоз)»,
 * «Автодруг26 (самовывоз)». Нужен, чтобы понять, лежит ли деталь в выбранном офисе или её надо везти.
 */
fun storeForLabel(label: String?): Store? {
    fun norm(s: String) = s.replace('ё', 'е').replace('Ё', 'Е').lowercase()
    val raw = norm(label?.trim().orEmpty())
    if (raw.isEmpty()) return null
    val stores = AppConfig.stores
    // 1. Название или адрес магазина целиком входит в подпись (или наоборот)
    stores.firstOrNull { st ->
        listOf(st.name, st.address).map(::norm).filter { it.length >= 3 }.any { n ->
            raw.contains(n) || n.contains(raw)
        }
    }?.let { return it }
    // 2. «ПОР» / «ПОР20» — так ABCP сокращает Октябрьской Революции, 20
    if (Regex("(^|[^a-zа-я])пор(\\d|\\b|[^a-zа-я])").containsMatchIn(raw)) {
        stores.firstOrNull { norm(it.name + " " + it.address).contains("октябр") }?.let { return it }
    }
    // 3. Общее слово от 5 букв: «хрусталева» в «Хрусталева 111»
    return stores.firstOrNull { st ->
        Regex("[a-zа-я0-9]{5,}").findAll(norm(st.name + " " + st.address)).map { it.value }.any { it in raw }
    }
}

/**
 * Контакты магазинов — как на avtodrug92.ru. Значения приходят с сервера ([AppConfig]) и меняются без выпуска
 * версии; то, что зашито в приложение, — в AppConfig.kt. Геттеры, а не const: настройки обновляются на ходу.
 * При включённом выборе города (флаг city_choice) stores и city — только выбранного города.
 */
object StoreInfo {
    /** Выбор города сделан (флаг включён и город есть в настройках) — тогда работаем по его магазинам. */
    private val cityPicked: Boolean
        get() = CityChoice.active && CityChoice.selected?.let { it in CityChoice.cities } == true

    private fun visibleStores(): List<Store> {
        val all = AppConfig.stores
        if (!cityPicked) return all
        val chosen = CityChoice.current
        return all.filter { it.cityIn(AppConfig.city) == chosen }.ifEmpty { all }
    }

    val stores: List<Store> get() = visibleStores()
    val cities: List<String> get() = CityChoice.cities
    val city: String get() = CityChoice.current
    /** Часы работы: у выбранного города — из его магазина (если задан свой график), иначе общие. */
    val hours: String
        get() = if (cityPicked) {
            visibleStores().firstNotNullOfOrNull { it.hours?.text?.takeIf { t -> t.isNotBlank() } } ?: AppConfig.hoursText
        } else AppConfig.hoursText
    /** Расписание для расчёта выдачи в оформлении — по выбранному городу, иначе общее. */
    val schedule: Schedule
        get() = if (cityPicked) {
            visibleStores().firstNotNullOfOrNull { it.hours?.schedule } ?: AppConfig.schedule
        } else AppConfig.schedule

    /** Онлайн-чат открытой линии Битрикс24 (тот же, что виджет на сайте) — сообщения идут в CRM */
    val managerChatUrl: String get() = AppConfig.chatUrl

    /** Запасной канал — MAX (ссылка с сайта) */
    val maxChatUrl: String get() = AppConfig.maxUrl
}

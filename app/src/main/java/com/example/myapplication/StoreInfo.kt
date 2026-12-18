package com.example.myapplication

/**
 * Магазин. abcpOfficeId — офис в ABCP (cp/offices): «Первый офис» = Хрусталёва, «Второй офис» = Окт. Революции.
 * name — короткое название (по умолчанию — адрес).
 */
data class Store(
    val address: String,
    val phone: String,
    val phoneDisplay: String,
    val abcpOfficeId: String,
    val name: String = address,
    /** Город магазина; пусто — берётся общий city из настроек (старые конфиги без города). */
    val city: String = ""
)

/** Город магазина: своё поле, а если его нет — общий город из настроек. */
fun Store.cityIn(defaultCity: String): String = city.ifBlank { defaultCity }

/** Город и адрес для карты: магазин узнаём по адресу, чтобы не подставить чужой город. */
data class RoutePlace(val city: String, val address: String) {
    val query: String get() = if (address.startsWith(city, ignoreCase = true)) address else "$city, $address"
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
    return RoutePlace(city, clean)
}

fun routeQuery(address: String, fallbackCity: String): String = routePlace(address, fallbackCity).query

/**
 * Контакты магазинов — как на avtodrug92.ru. Значения приходят с сервера ([AppConfig]) и меняются без выпуска
 * версии; то, что зашито в приложение, — в AppConfig.kt. Геттеры, а не const: настройки обновляются на ходу.
 * При включённом выборе города (флаг city_choice) stores и city — только выбранного города.
 */
object StoreInfo {
    val stores: List<Store> get() {
        val all = AppConfig.stores
        if (!CityChoice.active) return all
        val chosen = CityChoice.current
        return all.filter { it.cityIn(AppConfig.city) == chosen }.ifEmpty { all }
    }
    val cities: List<String> get() = CityChoice.cities
    val city: String get() = CityChoice.current
    val hours: String get() = AppConfig.hoursText

    /** Онлайн-чат открытой линии Битрикс24 (тот же, что виджет на сайте) — сообщения идут в CRM */
    val managerChatUrl: String get() = AppConfig.chatUrl

    /** Запасной канал — MAX (ссылка с сайта) */
    val maxChatUrl: String get() = AppConfig.maxUrl
}

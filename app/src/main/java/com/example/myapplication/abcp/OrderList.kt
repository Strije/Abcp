package com.example.myapplication.abcp

import com.example.myapplication.AppConfig
import com.example.myapplication.OrderDto
import com.example.myapplication.OrderPositionDto
import com.example.myapplication.performRequestWithRetry
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import retrofit2.Response

/**
 * Запрос заказов с позициями с безопасным fallback по лимиту: если ABCP не принял увеличенный
 * `limit` (HTTP-ошибка, таймаут или обрыв), повторяем с проверенным 50.
 */
internal suspend fun fetchOrdersWithPositions(
    api: AbcpApi, login: String, psw: String, limit: Int
): Response<JsonElement> {
    suspend fun request(l: Int): Response<JsonElement> = performRequestWithRetry {
        api.ordersWithPositions(userlogin = login, userpsw = psw, limit = l)
    }
    if (limit <= 50) return request(limit)
    return try {
        val first = request(limit)
        if (first.isSuccessful) first else request(50)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        request(50)
    }
}

/**
 * Разбор ответа orders?format=p для списка заказов. В отличие от типизированного ответа без format
 * позиции здесь приходят то массивом, то объектом {"0": {...}} — нормализуем их перед Gson,
 * чтобы не потерять весь список из-за формата позиций.
 */
internal fun parseOrdersWithPositions(body: JsonElement?, gson: Gson): List<OrderDto> {
    body ?: return emptyList()
    if (!body.isJsonObject && !body.isJsonArray) return emptyList()
    val root = body
    val itemsEl: JsonElement = if (root.isJsonObject) {
        val o = root.asJsonObject
        when {
            o.has("items") -> o.get("items")
            o.has("number") -> JsonArray().apply { add(o) }
            else -> o
        }
    } else root
    return items(itemsEl).mapNotNull { el ->
        val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
        val copy = o.deepCopy()
        // Позиции разбираем сами: в них много необязательных полей разного вида, и ошибка в одном
        // не должна выкидывать весь заказ из списка. Для списка нужны только статус и цвет позиции.
        val positionsEl = copy.remove("positions")
        val base = runCatching { gson.fromJson(copy, OrderDto::class.java) }.getOrNull()
            ?: return@mapNotNull null
        val positionList = positionsEl?.let { items(it) }.orEmpty().mapNotNull { pe ->
            val po = pe.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            fun s(k: String): String = po.get(k)?.takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asString }.getOrNull() }?.trim().orEmpty()
            val status = s("status")
            if (status.isBlank()) return@mapNotNull null
            OrderPositionDto(
                brand = s("brand").ifBlank { null },
                number = s("number").ifBlank { null },
                description = s("description").ifBlank { null },
                status = status,
                statusColor = s("statusColor").ifBlank { s("color") }.ifBlank { null }
            )
        }
        base.copy(positions = positionList.takeIf { it.isNotEmpty() })
    }
}

/** Что показать в карточке заказа в списке: статус, цвет, пометка и частичная готовность. */
internal data class OrderListDisplay(
    val status: String?,
    val statusColor: String?,
    val note: String?,
    /** «Уже можно забрать: 2 из 5 позиций» — часть готова, остальные ещё в работе */
    val partlyReady: String? = null
)

/**
 * Статус для списка заказов. Если позиции в разных статусах — показываем статус самой «отстающей»
 * и сколько уже можно забрать (как в карточке заказа): общий статус ABCP «Готово к выдаче» обманывал бы,
 * когда часть позиций ещё едет.
 */
internal fun orderListDisplay(order: OrderDto): OrderListDisplay {
    val raw = order.status?.takeIf { it.isNotBlank() }
    // Флаг с сервера: выключили format=p — показываем как раньше, по общему статусу заказа
    val positions = if (AppConfig.flag("orders_format_p", true)) order.positions.orEmpty() else emptyList()
    val positionStatuses = positions.mapNotNull { it.status?.takeIf { s -> s.isNotBlank() } }
    if (positionStatuses.isEmpty()) {
        val note = raw?.let { s -> statusNote(s)?.takeIf { !s.contains(it, ignoreCase = true) } }
        return OrderListDisplay(raw, order.statusColor, note)
    }
    val stage = orderStage(positionStatuses)
    val partlyReady = stage.stage in 1..3 && stage.ready > 0
    val shownStatus = if (partlyReady) stage.lead ?: AppConfig.text("order.in_progress", "Заказ в работе")
        else raw ?: stage.lead ?: AppConfig.text("order.in_progress", "Заказ в работе")
    val note = statusNote(shownStatus)?.takeIf { shownStatus?.contains(it, ignoreCase = true) != true }
    val color = if (partlyReady) {
        positions.firstOrNull { it.status?.trim() == stage.lead?.trim() }?.statusColor?.takeIf { it.isNotBlank() }
            ?: order.statusColor
    } else order.statusColor
    val partlyText = if (partlyReady) AppConfig.text(
        "order.ready_partial", "Уже можно забрать: {0} из {1} {2}",
        stage.ready, stage.active,
        AppConfig.pluralText("order.positions_word", "позиции", "позиций", "позиций", stage.active)
    ) else null
    return OrderListDisplay(shownStatus, color, note, partlyText)
}

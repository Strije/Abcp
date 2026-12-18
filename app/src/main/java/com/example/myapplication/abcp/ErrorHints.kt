package com.example.myapplication.abcp

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.myapplication.AppConfig
import com.example.myapplication.Vpn

/**
 * Ошибки ABCP — понятным языком и с подсказкой, что делать. Незнакомые оставляем как есть (очищенными),
 * они уходят в AppMetrica — по отчётам добавляем сюда новые случаи.
 */
fun explainAbcpError(message: String?, httpCode: Int = 0): String {
    val m = message?.trim().orEmpty()
    val l = m.lowercase()
    return when {
        isBasketChanged(m) -> AppConfig.text(
            "error.basket_changed",
            "У некоторых позиций изменились цена или наличие с тех пор, как вы положили их в корзину. " +
                "Проверьте позиции с ⚠ и подтвердите заказ ещё раз."
        )
        "кредит" in l && ("лимит" in l || "превыш" in l) -> AppConfig.text(
            "error.credit_limit",
            "Заказ не принят: превышен кредитный лимит. Оплатите долг в разделе «Заказы» (там есть кнопка «Оплатить») " +
                "или позвоните менеджеру."
        )
        "стоп" in l && "лист" in l -> AppConfig.text(
            "error.stop_list",
            "Оформление заказов для вашего аккаунта приостановлено. Позвоните менеджеру — он подскажет, что сделать."
        )
        "минимальн" in l && ("сумм" in l || "заказ" in l) ->
            AppConfig.text("error.min_sum", m + "\n" + AppConfig.text("error.min_sum_hint", "Добавьте товаров в корзину или позвоните менеджеру."))
        "кратн" in l || "упаков" in l ->
            AppConfig.text("error.multiplicity", m + "\n" + AppConfig.text("error.multiplicity_hint", "Измените количество кнопками − / + в корзине — они подбирают его кратно упаковке."))
        "нет в наличии" in l || "закончил" in l || "недоступ" in l && "позиц" in l ->
            AppConfig.text("error.not_available", m + "\n" + AppConfig.text("error.not_available_hint", "Удалите эту позицию из корзины и выберите другое предложение."))
        "корзина пуста" in l || "пустая корзина" in l -> AppConfig.text(
            "error.empty_basket", "Корзина пуста — возможно, заказ уже оформлен. Проверьте раздел «Заказы»."
        )
        httpCode >= 500 || "internal server error" in l || "502 bad gateway" in l -> AppConfig.text(
            "error.service_down", "Сервис магазина временно недоступен. Попробуйте через пару минут."
        )
        m.isBlank() -> AppConfig.text(
            "error.common", "Что-то пошло не так. Попробуйте ещё раз или напишите менеджеру в чат."
        )
        else -> m
    }
}

/** Сетевые сбои (нет интернета, таймаут) — одним понятным текстом; включён VPN — просим выключить. */
fun networkErrorText(e: Throwable, ctx: Context): String = when (e) {
    is java.net.UnknownHostException, is java.net.ConnectException ->
        AppConfig.text("error.offline", "Нет связи с магазином. Проверьте интернет и попробуйте ещё раз.")
    is java.io.InterruptedIOException ->
        AppConfig.text("error.timeout", "Магазин отвечает слишком долго. Попробуйте ещё раз.")
    else -> AppConfig.text("error.connection_lost", "Связь прервалась. Проверьте интернет и попробуйте ещё раз.")
} + networkHint(ctx) + com.example.myapplication.Vpn.hint()

/** Тип сети для диагностики в метрике: wifi, mobile, vpn, unknown. */
fun networkType(ctx: Context): String = runCatching {
    val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return@runCatching "unknown"
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching "unknown"
    when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
        else -> "other"
    }
}.getOrDefault("unknown")

/** Подсказка о типе сети для пользователя (Wi-Fi / мобильная). Пустая — если не удалось определить. */
fun networkHint(ctx: Context): String = when (networkType(ctx)) {
    "wifi" -> "\n" + AppConfig.text("error.net_wifi", "Вы в Wi-Fi.")
    "mobile" -> "\n" + AppConfig.text("error.net_mobile", "Вы в мобильном интернете.")
    "vpn" -> "\n" + AppConfig.text("error.net_vpn", "Вы в VPN.")
    else -> ""
}

package com.example.myapplication

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Выбор города при нескольких магазинах в разных городах. Включается флагом сервера city_choice
 * (по умолчанию выключен) и только если в настройках магазинов больше одного города. Выбор хранится
 * на телефоне и переживает перезапуск; при выключенном флаге или одном городе экран выбора не показывается.
 */
object CityChoice {
    private const val PREFS = "city_choice"
    private const val KEY = "city"
    private var app: Context? = null

    var selected: String? by mutableStateOf(null)
        private set

    fun init(ctx: Context) {
        app = ctx.applicationContext
        selected = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY, null)
            ?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun choose(city: String) {
        val value = city.trim().takeIf { it.isNotEmpty() } ?: return
        selected = value
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY, value)?.apply()
    }

    /** Города из настроек магазинов: своё поле city, иначе общий city. */
    val cities: List<String> get() = AppConfig.cities

    /** Флаг включён и городов больше одного — только тогда выбор города вообще нужен. */
    val active: Boolean get() = AppConfig.flag("city_choice", false) && cities.size > 1

    /** Нужно спросить город: функция включена, городов несколько, а сохранённый выбор пуст или устарел. */
    val needsChoice: Boolean get() = active && selected?.let { it in cities } != true

    /** Текущий город: выбранный (если выбор включён и город есть в настройках), иначе общий из настроек. */
    val current: String
        get() = if (active) selected?.takeIf { it in cities } ?: AppConfig.city else AppConfig.city
}

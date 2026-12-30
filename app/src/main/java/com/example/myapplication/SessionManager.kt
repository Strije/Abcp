package com.example.myapplication

import android.content.Context

class SessionManager(val context: Context) {
    private val prefs = context.getSharedPreferences("abcp_session", Context.MODE_PRIVATE)

    fun save(login: String, passMd5: String) {
        prefs.edit().putString("login", login).putString("pass_md5", passMd5).apply()
        hints.edit().putString("last_login", login).apply()
    }

    /** Отдельно от сессии: переживает выход, чтобы подставить логин на экране входа. Пароль не храним. */
    private val hints = context.getSharedPreferences("login_hint", Context.MODE_PRIVATE)
    fun lastLogin(): String = hints.getString("last_login", "") ?: ""

    /** Признаки noReturn из выдачи: переживают перезапуск, ключи уже содержат логин. */
    private val noReturnPrefs = context.getSharedPreferences("abcp_no_return", Context.MODE_PRIVATE)
    fun noReturnKeys(): Set<String> = noReturnPrefs.getStringSet("keys", emptySet())?.toSet() ?: emptySet()
    fun saveNoReturnKeys(keys: Set<String>) { noReturnPrefs.edit().putStringSet("keys", keys).apply() }

    fun login(): String = prefs.getString("login", "") ?: ""
    fun passMd5(): String = prefs.getString("pass_md5", "") ?: ""
    fun isLoggedIn(): Boolean = login().isNotBlank() && passMd5().isNotBlank()

    /** Профиль с прошлого входа — чтобы приложение открывалось сразу, без ожидания ABCP. */
    fun saveUser(json: String) { prefs.edit().putString("user_json", json).apply() }
    fun userJson(): String? = prefs.getString("user_json", null)

    fun clear() {
        prefs.edit().clear().apply()
    }
}
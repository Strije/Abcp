package com.example.myapplication.abcp

import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.example.myapplication.AppConfig
import com.example.myapplication.SessionManager

/** Количество позиций в корзине — общее для всех экранов, чтобы счётчик обновлялся сразу. */
object CartState {
    private val shown = mutableIntStateOf(0)
    /** Когда счётчик последний раз стал известен (0 — ещё ни разу) */
    @Volatile private var knownAt = 0L
    /** Поколение обновлений: устаревший ответ не должен перезаписать более свежий счётчик */
    @Volatile private var generation = 0L

    var count: Int
        get() = shown.intValue
        set(value) { shown.intValue = value; knownAt = System.currentTimeMillis() }

    /** Сбросить счётчик, например при выходе из аккаунта: старые запросы больше не применятся. */
    fun reset() {
        generation++
        shown.intValue = 0
        knownAt = 0L
    }

    /** Перечитать корзину сейчас — после того, как её изменили. */
    suspend fun refresh(shop: AbcpShop) {
        val token = ++generation
        val basket = try {
            shop.basket()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        if (token == generation) count = basket.size
    }

    /** Для значка в шапке: счётчик свежий (моложе 20 секунд) — корзину на каждом экране заново не читаем. */
    suspend fun refreshIfStale(shop: AbcpShop) {
        if (knownAt != 0L && System.currentTimeMillis() - knownAt in 0 until 20_000L) return
        refresh(shop)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CartIconButton() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { CartState.refreshIfStale(AbcpShop(SessionManager(ctx))) }
    val count = CartState.count
    // Значок с числом TalkBack читал бы как «Корзина, 2» без пояснения — озвучиваем словами
    val desc = if (count > 0) AppConfig.pluralText(
        "cart.badge_qty", "Корзина, {0} позиция", "Корзина, {0} позиции", "Корзина, {0} позиций", count
    ) else AppConfig.text("tab.cart", "Корзина")
    IconButton(onClick = { ctx.startActivity(Intent(ctx, CartActivity::class.java)) }) {
        BadgedBox(badge = {
            if (count > 0) Badge { Text(count.toString(), Modifier.clearAndSetSemantics {}) }
        }) {
            Icon(Icons.Default.ShoppingCart, contentDescription = desc)
        }
    }
}

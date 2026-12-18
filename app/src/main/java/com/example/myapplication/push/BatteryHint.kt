package com.example.myapplication.push

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.myapplication.Analytics
import com.example.myapplication.AppConfig
import com.example.myapplication.Tips

/**
 * Экономия батареи задерживает push («Заказ готов к выдаче» приходит через полчаса).
 * Один раз — после оформления заказа, когда уведомления человеку реально нужны, — предлагаем снять ограничения.
 */
object BatteryHint {
    private const val KEY = "battery"

    fun isRestricted(ctx: Context): Boolean =
        !(ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)

    fun shouldShow(ctx: Context) = !Tips.seen(ctx, KEY) && isRestricted(ctx)

    @SuppressLint("BatteryLife")
    fun open(ctx: Context) {
        // Системный вопрос «Разрешить работу в фоне?» — если прошивка его не поддерживает, открываем список настроек
        val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))
        runCatching { ctx.startActivity(ask) }.recoverCatching {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))
        }
    }

    fun dismiss(ctx: Context) = Tips.markSeen(ctx, KEY)
}

/** Карточка на экране «Заказ оформлен»: один раз, и только если ограничения батареи действительно включены. */
@Composable
fun BatteryHintCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var visible by remember { mutableStateOf(BatteryHint.shouldShow(ctx)) }
    if (!visible) return
    LaunchedEffect(Unit) { BatteryHint.dismiss(ctx); Analytics.event("battery_hint_shown") }
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(AppConfig.text("battery.title", "Чтобы уведомления приходили сразу"), style = MaterialTheme.typography.titleSmall)
            Text(
                AppConfig.text(
                    "battery.text",
                    "Телефон экономит заряд и может задерживать уведомления — «Заказ готов к выдаче» может прийти с опозданием. " +
                        "Разрешите «Автодругу» работать в фоне: заряд это почти не тратит."
                ),
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    // Полная настройка под марку телефона: фон, автозапуск, RuStore и проверка
                    ctx.startActivity(Intent(ctx, NotificationSetupActivity::class.java))
                    visible = false
                }) { Text(AppConfig.text("battery.setup", "Настроить")) }
                TextButton(onClick = { visible = false }) { Text(AppConfig.text("battery.later", "Не сейчас")) }
            }
        }
    }
}

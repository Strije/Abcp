package com.example.myapplication

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.ui.FaGlyph
import com.example.myapplication.ui.FaIcons
import com.example.myapplication.ui.theme.AvtodrugTheme
import kotlinx.coroutines.launch

/** Обучение: приветствие при первом запуске и разовые подсказки на экранах. */
object Tips {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tips", Context.MODE_PRIVATE)
    fun onboardingDone(ctx: Context) = prefs(ctx).getBoolean("onboarding", false)
    fun setOnboardingDone(ctx: Context) = prefs(ctx).edit().putBoolean("onboarding", true).apply()
    /** На обучении нажали «Начать без уведомлений» — сразу после входа разрешение повторно не спрашиваем */
    fun notificationsDeclined(ctx: Context) = prefs(ctx).getBoolean("notifications_declined", false)
    fun setNotificationsDeclined(ctx: Context, declined: Boolean) =
        prefs(ctx).edit().putBoolean("notifications_declined", declined).apply()
    fun seen(ctx: Context, key: String) = prefs(ctx).getBoolean("hint_$key", false)
    fun markSeen(ctx: Context, key: String) = prefs(ctx).edit().putBoolean("hint_$key", true).apply()
}

private data class Slide(val glyph: String, val title: String, val text: String)

/**
 * Тексты приветствия — из настроек приложения (AppConfig), с зашитыми значениями по умолчанию.
 * Владелец меняет их на странице avtodrug92.ru/api или командой /config в боте — без выпуска версии.
 */
private fun onboardingSlides() = listOf(
    Slide(FaIcons.Search, AppConfig.text("onboarding.1.title", "Ищите как удобно"),
        AppConfig.text("onboarding.1.text", "Артикул, VIN, номер кузова или госномер — в одном поле на главной. Приложение само поймёт, что вы ввели.")),
    Slide(FaIcons.Camera, AppConfig.text("onboarding.2.title", "Фото вместо ввода"),
        AppConfig.text("onboarding.2.text", "Сфотографируйте табличку VIN, СТС или упаковку детали — номер распознается прямо на телефоне.")),
    Slide(FaIcons.Car, AppConfig.text("onboarding.3.title", "Моя машина"),
        AppConfig.text("onboarding.3.text", "Добавьте машину в гараж и отметьте ★ — на главной появятся фильтры, тормоза и другие разделы в одно касание.")),
    Slide(FaIcons.Bell, AppConfig.text("onboarding.4.title", "Заказы под контролем"),
        AppConfig.text("onboarding.4.text", "Сообщим, когда заказ готов к выдаче, и покажем маршрут до магазина. Оплатить долг или пополнить баланс — прямо в приложении."))
)

/** Приветствие: 4 экрана с листанием. На последнем — зачем уведомления, и только потом запрос Android. */
@Composable
fun OnboardingScreen(onFinish: () -> Unit) {
    val ctx = LocalContext.current
    // Читаем настройки в композиции: текст поменяли на сервере — экран перерисуется сам
    val slides = onboardingSlides()
    val pager = rememberPagerState { slides.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == slides.lastIndex
    fun finish() { Tips.setOnboardingDone(ctx); Analytics.event("onboarding_done", mapOf("page" to pager.currentPage + 1)); onFinish() }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Отказ в системном окне запоминаем, чтобы главный экран не спрашивал разрешение сразу ещё раз
        Tips.setNotificationsDeclined(ctx, !granted)
        finish()
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (!last) TextButton(onClick = { Tips.setNotificationsDeclined(ctx, true); finish() }) { Text(AppConfig.text("onboarding.skip", "Пропустить")) }
        }
        HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { i ->
            val s = slides[i]
            Column(
                // Крупный шрифт: текст слайда не обрезается, а прокручивается (короткий — по-прежнему по центру)
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    Modifier.size(140.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) { FaGlyph(s.glyph, contentDescription = null, size = 56.sp, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                Spacer(Modifier.height(32.dp))
                Text(s.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text(s.text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Точки — где мы; TalkBack слышит «Слайд 2 из 4»
        Row(
            Modifier.fillMaxWidth().padding(vertical = 16.dp).semantics(mergeDescendants = true) {
                contentDescription = AppConfig.text("onboarding.slide_of", "Слайд {0} из {1}", pager.currentPage + 1, slides.size)
            },
            horizontalArrangement = Arrangement.Center
        ) {
            slides.indices.forEach { i ->
                Box(
                    Modifier.padding(4.dp).size(if (i == pager.currentPage) 10.dp else 8.dp)
                        .background(
                            if (i == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape
                        )
                )
            }
        }
        Button(
            onClick = {
                when {
                    !last -> scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED -> {
                        Tips.setNotificationsDeclined(ctx, false) // передумал — спрашиваем
                        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    else -> finish()
                }
            },
            // heightIn, а не height: на 150% длинная подпись переносится на две строки и не обрезается
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        ) { Text(if (last) AppConfig.text("onboarding.start", "Включить уведомления и начать") else AppConfig.text("onboarding.next", "Далее")) }
        if (last) TextButton(
            // Отказ запоминаем: главный экран не должен тут же спросить разрешение ещё раз
            onClick = { Tips.setNotificationsDeclined(ctx, true); finish() },
            modifier = Modifier.fillMaxWidth()
        ) { Text(AppConfig.text("onboarding.start_no_push", "Начать без уведомлений")) }
    }
}

/** «Как пользоваться» из профиля — то же приветствие ещё раз. */
class OnboardingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AvtodrugTheme { Surface { OnboardingScreen(onFinish = { finish() }) } } }
    }
}

/** Разовая подсказка на экране: показывается, пока не нажали «Понятно». */
@Composable
fun OneTimeHint(key: String, text: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var visible by remember { mutableStateOf(!Tips.seen(ctx, key)) }
    if (!visible) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            FaGlyph(
                FaIcons.Lightbulb, null, size = 18.sp, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 10.dp)
            )
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { Tips.markSeen(ctx, key); visible = false }) { Text(AppConfig.text("common.understood", "Понятно")) }
        }
    }
}

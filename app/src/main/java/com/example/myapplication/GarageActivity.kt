package com.example.myapplication

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapplication.abcp.GarageCache
import com.example.myapplication.abcp.GarageCar
import com.example.myapplication.abcp.GarageFavorite
import com.example.myapplication.ui.EmptyState
import com.example.myapplication.ui.FaGlyph
import com.example.myapplication.ui.FaIcons
import com.example.myapplication.ui.OnResume
import com.example.myapplication.ui.RefreshableContent
import com.example.myapplication.ui.theme.AccentColors
import com.example.myapplication.ui.theme.AvtodrugTheme
import com.example.myapplication.ui.userMessage
import kotlinx.coroutines.launch

class GarageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AvtodrugTheme { GarageScreen() } }
    }
}

/** Гараж из ABCP; нажатие на машину — подбор запчастей по VIN/кузову/госномеру. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GarageScreen(unread: Int = -1) {
    val ctx = LocalContext.current
    // Бейдж колокольчика: в MainShellActivity приходит из общей ленты, в отдельной GarageActivity — свой
    val bellUnread = if (unread >= 0) unread else com.example.myapplication.ui.rememberUnreadNotifications()
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    // Прошлый список (из памяти или с диска) показываем сразу
    var cars by remember { mutableStateOf(GarageCache.peek(ctx)) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var favorite by remember { mutableStateOf(GarageFavorite.get(ctx)) }
    var toDelete by remember { mutableStateOf<GarageCar?>(null) }

    val loadGeneration = remember { intArrayOf(0) }
    LaunchedEffect(reload) {
        val my = ++loadGeneration[0]
        loading = true
        error = null
        try {
            val list = loadGarage(ctx)
            if (my == loadGeneration[0]) cars = list
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (my != loadGeneration[0]) return@LaunchedEffect
            com.example.myapplication.Analytics.error("Гараж → загрузка", e)
            error = AppConfig.text("garage.load_error", "Не удалось загрузить гараж. Проверьте интернет.")
        } finally {
            if (my == loadGeneration[0]) loading = false
        }
    }
    // Вернулись из подбора, где могли добавить машину: перечитываем, только если кэш сброшен или устарел
    OnResume { if (GarageCache.isStale(ctx)) reload++ }

    toDelete?.let { car ->
        DeleteCarDialog(car, onDismiss = { toDelete = null }) {
            toDelete = null
            scope.launch {
                try {
                    com.example.myapplication.abcp.AbcpShop(SessionManager(ctx)).deleteFromGarage(car.id)
                    if (favorite == car.key) { favorite = null; GarageFavorite.set(ctx, null) }
                    GarageCache.invalidate(ctx)
                    reload++
                } catch (e: Exception) {
                    com.example.myapplication.Analytics.error("Гараж → удалить", e)
                    android.widget.Toast.makeText(
                        ctx,
                        userMessage(e, AppConfig.text("garage.delete_error", "Не удалось удалить")),
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { com.example.myapplication.ui.BackButton() },
                title = { Text(AppConfig.text("garage.title", "Мой гараж")) },
                actions = {
                    // Колокольчик уведомлений с бейджем и поиск — в одной шапке на всех вкладках
                    com.example.myapplication.ui.NotificationsAction(bellUnread)
                    Spacer(Modifier.width(8.dp))
                    com.example.myapplication.ui.SearchAction()
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { ctx.startActivity(Intent(ctx, VinSearchActivity::class.java)) },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text(AppConfig.text("garage.find", "Найти авто")) }
            )
        }
    ) { padding ->
        RefreshableContent(
            hasData = cars != null, loading = loading, error = error,
            // Потянули вниз — человек хочет свежий список, кэш не в счёт
            onRefresh = { GarageCache.invalidate(ctx); reload++ }, modifier = Modifier.padding(padding),
            loadingLabel = AppConfig.text("garage.loading", "Загружаем гараж…")
        ) {
            val list = cars.orEmpty()
            // Любимая машина — первой; сортировка не на каждую рекомпозицию
            val sorted = remember(list, favorite) { list.sortedByDescending { it.key == favorite } }
            if (list.isEmpty()) EmptyState(
                AppConfig.text("garage.empty_title", "В гараже пока нет машин"),
                hint = AppConfig.text(
                    "garage.empty_hint",
                    "Найдите свою машину по VIN, номеру кузова или госномеру и нажмите «＋ В мой гараж» — дальше запчасти можно будет подбирать в одно касание."
                ),
                action = AppConfig.text("garage.find", "Найти авто"),
                modifier = Modifier.padding(bottom = 88.dp),
                onAction = { ctx.startActivity(Intent(ctx, VinSearchActivity::class.java)) }
            ) else LazyColumn(
                modifier = Modifier.fillMaxSize(),
                // Снизу место под кнопку «Найти авто», чтобы она не закрывала последнюю машину
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Обновить не вышло, а список уже показан — говорим об этом, а не молчим
                error?.let { msg ->
                    item {
                        Text(
                            AppConfig.text("garage.stale_list", "{0} Показан прежний список — потяните вниз, чтобы обновить.", msg),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                item { com.example.myapplication.OneTimeHint("garage_star", AppConfig.text("garage.star_hint", "Нажмите ☆ у машины — она появится на главной как «Моя машина». Запчасти для неё — в одно касание.")) }
                // Индекс в ключе: две машины с одинаковыми VIN/номером (или без них) не должны ронять список
                items(sorted.withIndex().toList(), key = { (i, car) -> "$i|${car.key}" }) { (_, car) ->
                    GarageCarCard(
                        car = car,
                        favorite = car.key == favorite,
                        onToggleFavorite = {
                            favorite = if (favorite == car.key) null else car.key
                            GarageFavorite.set(ctx, favorite)
                        },
                        onDelete = { toDelete = car }
                    )
                }
            }
        }
    }
}

/** Карточка машины в гараже: все поля ABCP, копирование VIN/кузова/госномера, ★ и удаление в правом верхнем углу. */
@Composable
private fun GarageCarCard(
    car: GarageCar,
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit
) {
    val ctx = LocalContext.current
    val title = car.title.ifBlank { AppConfig.text("garage.untitled", "Машина из гаража") }
    // Доп. данные из карточки ABCP: не дублируем то, что уже есть в названии (год, марка, модель)
    val extra = buildList {
        if (car.brand.isNotBlank() && !title.contains(car.brand, ignoreCase = true)) add(car.brand)
        if (car.model.isNotBlank() && !title.contains(car.model, ignoreCase = true)) add(car.model)
        if (car.modification.isNotBlank() && !title.contains(car.modification, ignoreCase = true)) add(car.modification)
        if (car.year.isNotBlank() && !title.contains(car.year, ignoreCase = true)) add(AppConfig.text("garage.year", "{0} г.", car.year))
        if (car.mileage.isNotBlank()) add(AppConfig.text("garage.mileage", "Пробег: {0} км", car.mileage))
    }
    // Вся карточка — переход к подбору, если есть VIN/кузов/госномер; машину без них показываем без ложной кнопки
    val openModifier = if (car.canPick) Modifier.clickable(
        onClickLabel = AppConfig.text("garage.pick_open", "Подобрать запчасти по этой машине"),
        role = Role.Button
    ) { openCar(ctx, car) } else Modifier
    ElevatedCard(Modifier.fillMaxWidth().then(openModifier)) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(Modifier.weight(1f).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (car.vin.isNotBlank()) IdentifierRow(AppConfig.text("garage.field.vin", "VIN"), car.vin)
                if (car.frame.isNotBlank()) IdentifierRow(AppConfig.text("garage.field.frame", "Кузов"), car.frame)
                if (car.plate.isNotBlank()) IdentifierRow(AppConfig.text("garage.field.plate", "Госномер"), car.plate)
                if (extra.isNotEmpty()) Text(
                    extra.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (car.comment.isNotBlank()) Text(
                    car.comment,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (favorite) Text(
                    AppConfig.text("garage.favorite_hint", "На главной — «Моя машина»"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (car.canPick) Text(
                    AppConfig.text("garage.pick", "Подобрать запчасти →"),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                ) else Text(
                    AppConfig.text("garage.no_id_hint", "Нет VIN, кузова или госномера — подобрать запчасти по этой машине пока нельзя."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // ★ и «Удалить» — в правом верхнем углу, с зазором ≥ 8 dp между целями (случайное удаление мимо ★)
            Spacer(Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (car.canPick) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape)
                            .toggleable(value = favorite, role = Role.Switch, onValueChange = { onToggleFavorite() })
                            .semantics {
                                contentDescription = AppConfig.text("garage.favorite", "Моя машина на главной")
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (favorite) "★" else "☆",
                            style = MaterialTheme.typography.headlineSmall,
                            color = if (favorite) AccentColors.star else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clearAndSetSemantics {}
                        )
                    }
                }
                if (car.id.isNotBlank()) IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        AppConfig.text("garage.delete", "Удалить из гаража"),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** Номер машины с подписью и кнопкой копирования 48 dp; TalkBack слышит, что именно копирует. */
@Composable
private fun IdentifierRow(label: String, value: String) {
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
        IconButton(onClick = { copyToClipboard(ctx, label, value) }) {
            FaGlyph(
                FaIcons.Copy,
                AppConfig.text("garage.copy", "Скопировать {0}: {1}", label, value),
                size = 20.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/** В буфер и короткое подтверждение «Скопировано». */
private fun copyToClipboard(ctx: Context, label: String, value: String) {
    val clipboard = ctx.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
    android.widget.Toast.makeText(ctx, AppConfig.text("common.copied", "Скопировано"), android.widget.Toast.LENGTH_SHORT).show()
}

@Composable
private fun DeleteCarDialog(car: GarageCar, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val lines = (listOf(car.title) + car.identifiers).filter { it.isNotBlank() }.distinct()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(AppConfig.text("garage.delete_title", "Удалить из гаража?")) },
        text = { Text(lines.joinToString("\n")) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(AppConfig.text("common.delete", "Удалить")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(AppConfig.text("common.cancel", "Отмена")) } }
    )
}

/** Гараж через общий кэш: в ABCP — не чаще раза в 10 минут и после изменения гаража. */
suspend fun loadGarage(ctx: Context): List<GarageCar> = GarageCache.load(ctx)

fun openCar(ctx: Context, car: GarageCar) {
    val q = car.query
    if (q.isNotBlank()) ctx.startActivity(Intent(ctx, VinSearchActivity::class.java).putExtra("prefillVin", q))
}

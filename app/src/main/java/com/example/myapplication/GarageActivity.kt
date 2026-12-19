package com.example.myapplication

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.myapplication.abcp.GarageCache
import com.example.myapplication.abcp.GarageCar
import com.example.myapplication.ui.EmptyState
import com.example.myapplication.ui.OnResume
import com.example.myapplication.ui.RefreshableContent
import com.example.myapplication.ui.theme.AccentColors
import com.example.myapplication.ui.theme.AvtodrugTheme

class GarageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AvtodrugTheme { GarageScreen() } }
    }
}

/** Гараж из ABCP; нажатие на машину — подбор запчастей по VIN/кузову/госномеру. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GarageScreen() {
    val ctx = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    // Прошлый список (из памяти или с диска) показываем сразу
    var cars by remember { mutableStateOf(GarageCache.peek(ctx)) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var favorite by remember { mutableStateOf(com.example.myapplication.abcp.GarageFavorite.get(ctx)) }
    var toDelete by remember { mutableStateOf<GarageCar?>(null) }

    LaunchedEffect(reload) {
        loading = true
        error = null
        try {
            cars = loadGarage(ctx)
        } catch (e: Exception) {
            com.example.myapplication.Analytics.error("Гараж → загрузка", e)
            error = AppConfig.text("garage.load_error", "Не удалось загрузить гараж. Проверьте интернет.")
        } finally {
            loading = false
        }
    }
    // Вернулись из подбора, где могли добавить машину: добавление сбрасывает кэш, иначе в сеть не идём
    OnResume { reload++ }

    toDelete?.let { car ->
        DeleteCarDialog(car, onDismiss = { toDelete = null }) {
            toDelete = null
            scope.launch {
                try {
                    com.example.myapplication.abcp.AbcpShop(SessionManager(ctx)).deleteFromGarage(car.id)
                    if (favorite == car.vin) { favorite = null; com.example.myapplication.abcp.GarageFavorite.set(ctx, null) }
                    GarageCache.invalidate(ctx)
                    reload++
                } catch (e: Exception) {
                    com.example.myapplication.Analytics.error("Гараж → удалить", e)
                    android.widget.Toast.makeText(ctx, e.message ?: AppConfig.text("garage.delete_error", "Не удалось удалить"), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { com.example.myapplication.ui.BackButton() },
                title = { Text(AppConfig.text("garage.title", "Мой гараж")) },
                actions = { com.example.myapplication.ui.SearchAction() }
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
            if (list.isEmpty()) EmptyState(
                AppConfig.text("garage.empty_title", "В гараже пока нет машин"),
                hint = AppConfig.text(
                    "garage.empty_hint",
                    "Найдите свою машину по VIN, номеру кузова или госномеру и нажмите «＋ В мой гараж» — дальше запчасти можно будет подбирать в одно касание."
                )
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
                items(list.sortedByDescending { it.vin == favorite }) { car ->
                    val isFav = car.vin == favorite
                    ElevatedCard(Modifier.fillMaxWidth().clickable { openCar(ctx, car) }) {
                        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(car.title, style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.height(4.dp))
                                Text(car.vin, style = MaterialTheme.typography.bodySmall)
                                if (isFav) Text(AppConfig.text("garage.favorite_hint", "На главной — «Моя машина»"), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(AppConfig.text("garage.pick", "Подобрать запчасти →"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            }
                            // ★ — избранная: её показывает главная
                            IconButton(onClick = {
                                favorite = if (isFav) null else car.vin
                                com.example.myapplication.abcp.GarageFavorite.set(ctx, favorite)
                            }) {
                                Text(if (isFav) "★" else "☆", style = MaterialTheme.typography.headlineSmall,
                                    color = if (isFav) AccentColors.star else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (car.id.isNotBlank()) IconButton(onClick = { toDelete = car }) {
                                Icon(Icons.Default.Delete, AppConfig.text("garage.delete", "Удалить из гаража"), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteCarDialog(car: GarageCar, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(AppConfig.text("garage.delete_title", "Удалить из гаража?")) },
        text = { Text("${car.title}\n${car.vin}") },
        confirmButton = { TextButton(onClick = onConfirm) { Text(AppConfig.text("common.delete", "Удалить")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(AppConfig.text("common.cancel", "Отмена")) } }
    )
}

/** Гараж через общий кэш: в ABCP — не чаще раза в 10 минут и после изменения гаража. */
suspend fun loadGarage(ctx: Context): List<GarageCar> = GarageCache.load(ctx)

fun openCar(ctx: Context, car: GarageCar) {
    ctx.startActivity(Intent(ctx, VinSearchActivity::class.java).putExtra("prefillVin", car.vin))
}

package com.example.myapplication

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import com.example.myapplication.abcp.CartScreen
import com.example.myapplication.abcp.CartState
import com.example.myapplication.abcp.GarageCar
import com.example.myapplication.abcp.NotificationsActivity
import com.example.myapplication.abcp.OrderStatusWatch
import com.example.myapplication.abcp.OrdersScreen
import com.example.myapplication.abcp.AbcpShop
import com.example.myapplication.abcp.formatRub
import com.example.myapplication.abcp.ApiClient
import com.example.myapplication.abcp.MemoryCache
import com.example.myapplication.abcp.ApiAccess
import com.example.myapplication.abcp.ApiAccessCard
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.example.myapplication.laximo.normalizeRuPlate
import com.example.myapplication.server.AppServer
import com.example.myapplication.server.Finance
import com.example.myapplication.server.AppUpdate
import com.example.myapplication.server.Release
import com.example.myapplication.server.UpdateDialog
import com.example.myapplication.ui.CityPickerDialog
import com.example.myapplication.ui.FaGlyph
import com.example.myapplication.ui.FaIcons
import kotlinx.coroutines.launch
import com.example.myapplication.ui.theme.AvtodrugTheme
import com.google.gson.Gson

/** Подписи вкладок — ключи AppConfig.text: меняются с сервера без выпуска версии. */
/**
 * Четыре вкладки нижнего меню: Главная, Гараж, Заказы, Корзина. Поиск живёт в шапках (🔍) и полем-триггером
 * на главной — отдельная вкладка дублировала его. Подписи — ключи AppConfig.text: меняются с сервера без выпуска.
 */
private enum class HomeTab(val titleKey: String, val titleDefault: String, val icon: ImageVector) {
    Home("tab.home", "Главная", Icons.Default.Home),
    Garage("tab.garage", "Гараж", Icons.Default.Build),
    Orders("tab.orders", "Заказы", Icons.Default.List),
    Cart("tab.cart", "Корзина", Icons.Default.ShoppingCart)
}

/** Основной экран после входа: нижнее меню (зона большого пальца) и вкладки. */
class MainShellActivity : ComponentActivity() {

    /** Непрочитанные в ленте уведомлений — перечитываем при каждом возврате на экран */
    private var unread by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        unread = OrderStatusWatch.unreadCount(this)
        AppConfig.refresh() // настройки с сервера — не чаще раза в полчаса
        // Push мог не дойти (Xiaomi усыпляет RuStore) — тихо сверяем статусы, не чаще раза в 5 минут
        if (SessionManager(this).isLoggedIn()) OrderStatusWatch.catchUpOnOpen(this) { n ->
            if (n > 0) runOnUiThread { unread = OrderStatusWatch.unreadCount(this) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = SessionManager(this)
        val guest = !session.isLoggedIn()
        if (guest && !intent.getBooleanExtra(EXTRA_GUEST, false)) {
            startActivity(Intent(this, MainActivity::class.java)); finish(); return
        }
        // Фоновая проверка статусов заказов + разрешение на уведомления (Android 13+) — только для вошедших
        // Статусы заказов: push RuStore/Google через наш сервер + своя проверка (20 мин без push, 2 часа — с push)
        if (!guest) com.example.myapplication.push.Push.register(this)
        // Вышли без сети — токен на сервере остался: дотираем, иначе гостю придут уведомления прежнего клиента
        else com.example.myapplication.push.Push.retryUnregister(this)
        // Версия из RuStore обновляется через RuStore (у прямой — своё автообновление)
        RuStoreStore.checkUpdate(this)
        // В обучении нажали «Начать без уведомлений» — не переспрашиваем сразу (включить можно в профиле)
        if (!guest && !Tips.notificationsDeclined(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val cachedUser = intent.getStringExtra(EXTRA_USER_JSON)?.let {
            runCatching { Gson().fromJson(it, UserInfoDto::class.java) }.getOrNull()
        }

        fun logout(message: String? = null) {
            clearClientData(this)
            message?.let { android.widget.Toast.makeText(this, it, android.widget.Toast.LENGTH_LONG).show() }
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }

        setContent {
            AvtodrugTheme {
                var user by remember { mutableStateOf(cachedUser) }
                // Экран открылся по сохранённому профилю — проверяем пароль и обновляем профиль в фоне
                LaunchedEffect(Unit) {
                    if (guest) return@LaunchedEffect
                    val resp = runCatching {
                        performRequestWithRetry { ApiClient.create().userInfo(session.login(), session.passMd5()) }
                    }.getOrNull() ?: return@LaunchedEffect // нет сети — работаем с сохранённым
                    val fresh = resp.body()
                    when {
                        resp.isSuccessful && fresh != null -> { user = fresh; session.saveUser(Gson().toJson(fresh)) }
                        // 102 — неверный логин/пароль (103 «нет прав» сюда не относится — это заявка на доступ)
                        com.example.myapplication.abcp.abcpErrorCode(resp.errorBody()?.string()) == 102 -> {
                            logout(AppConfig.text("profile.password_changed", "Пароль изменился — войдите заново."))
                            return@LaunchedEffect // сессии уже нет — права не проверяем
                        }
                    }
                    // Вход прошёл — проверяем, включены ли клиенту права на поиск/корзину/заказы
                    ApiAccess.check(this@MainShellActivity)
                }
                // Имя вкладки строкой: если после обновления сохранённая вкладка исчезла — откроется «Главная», а не упадёт
                var tabName by rememberSaveable { mutableStateOf(HomeTab.Home.name) }
                val tab = HomeTab.entries.firstOrNull { it.name == tabName } ?: HomeTab.Home
                val selectTab: (HomeTab) -> Unit = { tabName = it.name }
                // «Назад» с любой вкладки — сначала на Главную, а не сразу из приложения
                BackHandler(enabled = tab != HomeTab.Home) { tabName = HomeTab.Home.name }
                LaunchedEffect(tab) { Analytics.screen("Главная/" + tab.name) }
                LaunchedEffect(user?.id) { if (!guest) Analytics.client(user?.id) }
                // Каждая вкладка помнит своё (введённый номер, прокрутку) при переключении
                val tabState = rememberSaveableStateHolder()
                var visits by remember { mutableIntStateOf(0) } // для перечитывания корзины при входе на вкладку
                LaunchedEffect(Unit) { if (!guest) CartState.refresh(AbcpShop(session)) }
                val updater = remember { AppUpdate(this@MainShellActivity) }
                var update by remember { mutableStateOf<Release?>(null) }
                // Тихая проверка при запуске: ошибки сети здесь пользователю не показываем
                LaunchedEffect(Unit) { if (BuildConfig.SELF_UPDATE) update = runCatching { updater.check(force = false) }.getOrNull() }
                update?.let { r -> UpdateDialog(r) { updater.snooze(r); update = null } }
                val toLogin = {
                    startActivity(Intent(this@MainShellActivity, MainActivity::class.java)); finish()
                }

                Scaffold(
                    bottomBar = {
                        // На планшете/складном меню не растягиваем на всю ширину — держим по центру
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            NavigationBar(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
                                HomeTab.entries.forEach { t ->
                                    val title = AppConfig.text(t.titleKey, t.titleDefault)
                                    val cartCount = CartState.count
                                    val cartWithBadge = t == HomeTab.Cart && cartCount > 0
                                    // Число в значке TalkBack читал бы как «Корзина, 2» без пояснения — озвучиваем словами
                                    val cartDesc = if (cartWithBadge) AppConfig.pluralText(
                                        "cart.badge_qty", "Корзина, {0} позиция", "Корзина, {0} позиции", "Корзина, {0} позиций", cartCount
                                    ) else title
                                    NavigationBarItem(
                                        selected = tab == t,
                                        onClick = { if (t == HomeTab.Cart) visits++; selectTab(t) },
                                        icon = {
                                            // Подпись вкладки уже в label — иконка декоративная, иначе TalkBack читает её дважды
                                            if (cartWithBadge) {
                                                BadgedBox(badge = { Badge { Text(cartCount.toString(), Modifier.clearAndSetSemantics {}) } }) {
                                                    Icon(t.icon, null)
                                                }
                                            } else Icon(t.icon, null)
                                        },
                                        // Одна строка: при крупном шрифте «Главная» ломалась на «Главна-я» (телефон 13.11).
                                        // У корзины с числом подпись для TalkBack — «Корзина, N позиций»
                                        label = {
                                            Text(title, maxLines = 1, softWrap = false,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = if (cartWithBadge) Modifier.clearAndSetSemantics {
                                                    contentDescription = cartDesc
                                                } else Modifier)
                                        }
                                    )
                                }
                            }
                        }
                    }
                ) { padding ->
                    Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        // Контент не шире 720dp: на телефоне — вся ширина, на планшете — читаемая колонка по центру
                        Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                        tabState.SaveableStateProvider(tab.name) { when (tab) {
                            HomeTab.Home -> HomeScreen(
                                guest = guest,
                                onLogin = toLogin,
                                userName = user?.name,
                                unread = unread,
                                onOpenTab = selectTab,
                                onLogout = { logout() },
                                user = user,
                                onCheckUpdate = {
                                    val found = runCatching { updater.check(force = true) }
                                    update = found.getOrNull()
                                    when {
                                        found.isFailure -> found.exceptionOrNull()?.let {
                                            com.example.myapplication.ui.userMessage(it, AppConfig.text("update.check_failed", "Не удалось проверить"))
                                        } ?: AppConfig.text("update.check_failed", "Не удалось проверить")
                                        update == null -> AppConfig.text("update.up_to_date", "У вас последняя версия")
                                        else -> null
                                    }
                                }
                            )
                            HomeTab.Garage -> if (guest) LoginPrompt(AppConfig.text(HomeTab.Garage.titleKey, HomeTab.Garage.titleDefault), toLogin) else GarageScreen()
                            HomeTab.Orders -> if (guest) LoginPrompt(AppConfig.text(HomeTab.Orders.titleKey, HomeTab.Orders.titleDefault), toLogin) else OrdersScreen()
                            HomeTab.Cart -> if (guest) LoginPrompt(AppConfig.text(HomeTab.Cart.titleKey, HomeTab.Cart.titleDefault), toLogin) else CartScreen(visits)
                        } }
                        }
                    }
                }
                if (CityChoice.needsChoice) CityPickerDialog()
            }
        }
    }

    companion object {
        const val EXTRA_USER_JSON = "extra_user_json"
        const val EXTRA_GUEST = "extra_guest"
    }
}

/**
 * Выход из аккаунта — одно место на все случаи (кнопка «Выйти», «пароль изменился» здесь и на экране входа):
 * на телефоне не должно остаться ничего от прежнего клиента.
 */
fun clearClientData(ctx: Context) {
    val app = ctx.applicationContext
    Analytics.client(null)
    com.example.myapplication.push.Push.unregister(app)
    OrderStatusWatch.stop(app)
    AppServer.clearCache()
    MemoryCache.clear()
    // Гараж: список в памяти и его копия на диске (избранная машина — отдельное хранилище, чистится ниже)
    com.example.myapplication.abcp.GarageCache.clear(app)
    ApiAccess.reset()
    CartState.count = 0
    AbcpShop.guestPrices = false
    // Уведомления о заказах и чате прежнего клиента
    runCatching { NotificationManagerCompat.from(app).cancelAll() }
    // Избранная машина гаража
    app.getSharedPreferences("garage_fav", Context.MODE_PRIVATE).edit().clear().apply()
    // Переписка веб-чата (cookie и хранилище страницы); нет WebView на устройстве — пропускаем
    runCatching {
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        android.webkit.WebStorage.getInstance().deleteAllData()
    }
    SessionManager(app).clear()
}

// ---------------- Главная: плитки («бенто») ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    guest: Boolean,
    onLogin: () -> Unit,
    userName: String?,
    unread: Int,
    user: UserInfoDto?,
    onOpenTab: (HomeTab) -> Unit,
    onLogout: () -> Unit,
    /** Ручная проверка; возвращает текст для пользователя или null, если открылось окно обновления */
    onCheckUpdate: suspend () -> String?
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showProfile by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    val server = remember { AppServer(ctx) }
    var finance by remember { mutableStateOf<Finance?>(null) }
    var showTopup by remember { mutableStateOf(false) }
    var cityPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { if (server.enabled && !guest) finance = runCatching { server.finance() }.getOrNull() }


    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Вместо логотипа — приветствие: мы и так в приложении магазина, а имя делает экран «своим»
        Row(verticalAlignment = Alignment.CenterVertically) {
            val first = userName?.trim()?.substringBefore(' ')?.takeIf { it.isNotBlank() }
            Column(Modifier.weight(1f)) {
                if (first != null) {
                    Text(AppConfig.text("home.greeting", "Здравствуйте!"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "$first!", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                } else {
                    Text(AppConfig.text("home.greeting", "Здравствуйте!"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
            if (guest) TextButton(onClick = onLogin) { Text(AppConfig.text("home.login", "Войти")) }
            if (!guest) IconButton(onClick = { ctx.startActivity(Intent(ctx, NotificationsActivity::class.java)) }) {
                val bellDesc = if (unread > 0) AppConfig.pluralText(
                    "notifications.badge", "Уведомления, {0} новое", "Уведомления, {0} новых", "Уведомления, {0} новых", unread
                ) else AppConfig.text("notifications.title", "Уведомления")
                BadgedBox(badge = { if (unread > 0) Badge { Text(unread.toString(), Modifier.clearAndSetSemantics {}) } }) {
                    Icon(Icons.Default.Notifications, bellDesc)
                }
            }
            if (!guest) IconButton(onClick = { showProfile = true }) {
                Icon(Icons.Default.AccountCircle, AppConfig.text("profile.title", "Профиль"))
            }
        }

        // Версия старее, чем требует сервер, — просим обновиться (минимальная версия приходит в настройках)
        if (BuildConfig.VERSION_CODE < AppConfig.minVersion) UpdateRequiredCard(onCheckUpdate)
        if (AppConfig.flag("vpn_warning")) VpnWarningCard()
        if (!guest) ApiAccessCard()

        // Выбор города включён (city_choice) — текущий город виден сразу под приветствием: от него зависят
        // магазины, график и офисы самовывоза. Блок магазинов с «Сменить город» остаётся внизу
        if (CityChoice.active) {
            OutlinedButton(
                onClick = { cityPicker = true },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Place, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    AppConfig.text("home.city", "Город: {0}", StoreInfo.city),
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Icon(Icons.Default.ArrowDropDown, null)
            }
        }

        // Поле-триггер единого поиска: нажатие открывает экран поиска (артикул, VIN, кузов, госномер,
        // «Вы искали» и фото упаковки) с клавиатурой — вся логика поиска в одном месте
        Surface(
            onClick = {
                ctx.startActivity(
                    Intent(ctx, SearchActivity::class.java).putExtra(SearchActivity.EXTRA_FOCUS, true)
                )
            },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Search, null)
                Spacer(Modifier.width(12.dp))
                Text(
                    AppConfig.text("home.search_hint", "Артикул, VIN или госномер"),
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
        }

        // Объявление магазина из настроек сервера («31 декабря работаем до 15:00»)
        val noticeText = AppConfig.noticeText
        if (noticeText.isNotBlank()) NoticeCard(noticeText, AppConfig.noticeLink)

        // Быстрые действия — сразу под поиском: подбор по авто и чат с менеджером. Две полноширинные строки
        // вместо сетки 2×2: плитки «Мои заказы»/«Корзина» дублировали нижнее меню и резали текст при 130–150%
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionRow(
                AppConfig.text("home.tile.vin.title", "Подбор по авто"),
                AppConfig.text("home.tile.vin.sub", "VIN · кузов · госномер"),
                FaIcons.Car
            ) {
                ctx.startActivity(Intent(ctx, VinSearchActivity::class.java))
            }
            ActionRow(
                AppConfig.text("home.tile.chat.title", "Спросить менеджера"),
                AppConfig.text("home.tile.chat.sub", "Подберём по VIN или фото"),
                FaIcons.Comment
            ) {
                ctx.startActivity(Intent(ctx, ChatActivity::class.java))
            }
        }

        // Машина из гаража — подбор в одно касание, без ввода VIN
        if (!guest) MyCarCard(onOpenGarage = { onOpenTab(HomeTab.Garage) })

        // Баланс отдельно от пополнения; данные — с нашего сервера (в клиентском API ABCP их нет)
        finance?.let { f ->
            val value = f.balance - f.debt // долг по заказам — со знаком минус, как на счёте
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(
                    title = AppConfig.text("home.balance", "Баланс {0}", formatRub(value)),
                    subtitle = when {
                        f.debt > 0 -> AppConfig.text("home.debt", "Долг по заказам {0}", formatRub(f.debt))
                        f.creditLimit > 0 -> AppConfig.text("home.credit_limit", "Кредитный лимит {0}", formatRub(f.creditLimit))
                        else -> AppConfig.text("home.no_debt", "Задолженности нет")
                    },
                    icon = Icons.Default.AccountBox,
                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 104.dp)
                ) { onOpenTab(HomeTab.Orders) }
                Tile(
                    title = AppConfig.text("home.topup", "Пополнить"),
                    subtitle = AppConfig.text("home.topup_sub", "Оплата картой или СБП"),
                    icon = Icons.Default.Add,
                    accent = true,
                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 104.dp)
                ) { showTopup = true }
            }
        }

        // Новости и акции — ниже личного: страницы сайта news1…news4 (что положено на сайт, то и видно)
        NewsCarousel()

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "${AppConfig.text("home.stores.title", "Наши магазины")} · ${StoreInfo.city}",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (CityChoice.active) TextButton(onClick = { cityPicker = true }) {
                Text(AppConfig.text("city.change", "Сменить город"))
            }
        }
        Text(StoreInfo.hours, style = MaterialTheme.typography.bodySmall)
        StoreInfo.stores.forEach { s -> StoreCard(s) }
        Spacer(Modifier.height(8.dp))
    }

    if (showTopup) {
        TopupSheet(suggested = finance?.debt?.takeIf { it > 0 } ?: 1000.0, onDismiss = { showTopup = false }) { amount ->
            showTopup = false
            scope.launch {
                try {
                    com.example.myapplication.Analytics.event("topup")
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(server.topupLink(amount))))
                } catch (e: Exception) {
                    com.example.myapplication.Analytics.error("Главная → пополнение", e)
                    android.widget.Toast.makeText(ctx, com.example.myapplication.ui.userMessage(e, AppConfig.text("home.link_error", "Не удалось получить ссылку")), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    if (showProfile) {
        ModalBottomSheet(onDismissRequest = { showProfile = false }) {
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(user?.name ?: AppConfig.text("profile.title", "Профиль"), style = MaterialTheme.typography.titleLarge)
                user?.mobile?.let { Text(AppConfig.text("profile.phone", "Телефон: {0}", it)) }
                user?.email?.let { Text(AppConfig.text("profile.email", "Email: {0}", it)) }
                user?.organization?.takeIf { it.isNotBlank() }?.let { Text(AppConfig.text("profile.org", "Организация: {0}", it)) }
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = { ctx.startActivity(Intent(ctx, OnboardingActivity::class.java)) }) { Text(AppConfig.text("profile.how_to", "Как пользоваться")) }
                TextButton(onClick = { ctx.startActivity(Intent(ctx, com.example.myapplication.push.NotificationSetupActivity::class.java)) }) {
                    Text(AppConfig.text("profile.notifications", "Уведомления приходят вовремя?"))
                }
                TextButton(onClick = {
                    com.example.myapplication.ui.openExternal(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(DATA_PROTECTION_URL)))
                }) { Text(AppConfig.text("profile.privacy", "Политика обработки данных")) }
                AppVersionRow(onCheckUpdate)
                Text("Значки поставщиков: Font Awesome Free (CC BY 4.0, SIL OFL 1.1)",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(8.dp))
                // В самом конце и с подтверждением — чтобы не выйти случайным нажатием
                OutlinedButton(onClick = { confirmLogout = true }, modifier = Modifier.fillMaxWidth()) { Text(AppConfig.text("profile.logout", "Выйти")) }
            }
        }
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text(AppConfig.text("profile.logout_title", "Выйти из аккаунта?")) },
            text = { Text(AppConfig.text("profile.logout_hint", "Чтобы войти снова, понадобится пароль.")) },
            confirmButton = {
                TextButton(onClick = { confirmLogout = false; showProfile = false; onLogout() }) { Text(AppConfig.text("profile.logout", "Выйти")) }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text(AppConfig.text("common.cancel", "Отмена")) } }
        )
    }
    if (cityPicker) CityPickerDialog(allowDismiss = true) { cityPicker = false }
}

/** Версия ниже минимальной из настроек сервера: часть функций в ней может уже не работать. */
@Composable
private fun UpdateRequiredCard(onCheckUpdate: suspend () -> String?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(AppConfig.text("update.title", "Обновите приложение"), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
            Text(
                AppConfig.updateText.ifBlank { AppConfig.text("update.default_text", "Вышла новая версия — в старой часть функций может не работать.") },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer
            )
            Button(enabled = !checking, onClick = {
                Analytics.event("update_required_tap")
                if (BuildConfig.SELF_UPDATE) {
                    // Прямая версия: та же проверка, что «Проверить обновления» в профиле, — откроет окно обновления
                    checking = true
                    scope.launch {
                        val message = onCheckUpdate()
                        checking = false
                        if (message != null) android.widget.Toast.makeText(ctx, message, android.widget.Toast.LENGTH_LONG).show()
                    }
                } else {
                    // Версия из RuStore: страница приложения (откроется в RuStore, без него — в браузере)
                    com.example.myapplication.ui.openExternal(
                        ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.rustore.ru/catalog/app/" + BuildConfig.APPLICATION_ID))
                    )
                }
            }) { Text(if (checking) AppConfig.text("common.checking", "Проверяем…") else AppConfig.text("common.update", "Обновить")) }
        }
    }
}

/** Объявление магазина; со ссылкой — открывает её по нажатию. */
@Composable
private fun NoticeCard(text: String, link: String) {
    val ctx = LocalContext.current
    val open = Modifier.clickable(
        onClickLabel = AppConfig.text("home.notice_open", "Открыть ссылку из объявления"),
        role = Role.Button
    ) {
        Analytics.event("notice_tap")
        com.example.myapplication.ui.openExternal(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(link)))
    }
    Card(
        Modifier.fillMaxWidth().then(if (link.isNotBlank()) open else Modifier),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = MaterialTheme.shapes.large
    ) {
        Text(text, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
private fun AppVersionRow(onCheckUpdate: suspend () -> String?) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            message ?: AppConfig.text("profile.version", "Версия {0}", BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        // В версии из RuStore обновления — через RuStore, своей кнопки нет
        if (BuildConfig.SELF_UPDATE) TextButton(enabled = !checking, onClick = {
            checking = true
            scope.launch { message = onCheckUpdate(); checking = false }
        }) { Text(if (checking) AppConfig.text("common.checking", "Проверяем…") else AppConfig.text("profile.check_updates", "Проверить обновления")) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopupSheet(suggested: Double, onDismiss: () -> Unit, onPay: (Double) -> Unit) {
    var text by remember { mutableStateOf("%.0f".format(suggested)) }
    val amount = text.replace(',', '.').toDoubleOrNull()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(AppConfig.text("topup.title", "Пополнить счёт"), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = text, onValueChange = { text = it.filter { c -> c.isDigit() || c == ',' || c == '.' } },
                label = { Text(AppConfig.text("topup.amount", "Сумма, ₽")) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { amount?.let(onPay) },
                enabled = amount != null && amount >= 1,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text(AppConfig.text("topup.pay", "Перейти к оплате")) }
        }
    }
}

/** Строка-действие на главной: иконка, заголовок, подпись и «›» — нажимается целиком, высота ≥ 64dp. */
@Composable
private fun ActionRow(title: String, subtitle: String, glyph: String, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick, role = Role.Button),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FaGlyph(glyph, null, size = 22.sp, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Tile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    onClick: () -> Unit
) {
    val colors = if (accent) CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary
    ) else CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    Card(modifier.clickable(onClick = onClick), colors = colors, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            // На цветной плитке — цвет текста плитки: secondary (оранжевый) на синем давал контраст ~1.25:1
            Icon(icon, null, tint = if (accent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))  // плитка растёт по тексту — значок не должен прилипать к заголовку
            Column {
                // «Спросить менеджера» в одну строку обрезалось до «Спросить» (телефон 10.11): заголовок — до двух строк
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun StoreCard(s: Store) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(14.dp)) {
            Text(s.address, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(s.phoneDisplay, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    com.example.myapplication.ui.dial(ctx, s.phone)
                }) { Icon(Icons.Default.Call, null); Spacer(Modifier.width(6.dp)); Text(AppConfig.text("store.call", "Позвонить")) }
                OutlinedButton(onClick = {
                    val place = routePlace(s.address, s.cityIn(AppConfig.city))
                    val uri = place.geoUri(s.name.ifBlank { s.address })
                    com.example.myapplication.ui.openExternal(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                }) { Icon(Icons.Default.Place, null); Spacer(Modifier.width(6.dp)); Text(AppConfig.text("store.route", "Маршрут")) }
            }
        }
    }
}

/** Похоже на авто (госномер, VIN или номер кузова), а не на номер детали → подбор по машине. */
fun looksLikeVehicle(input: String): Boolean {
    val q = input.trim()
    return q.isNotBlank() && (normalizeRuPlate(q) != null || looksLikeVin(q) || looksLikeFrame(q))
}

/** VIN: 17 символов, без I/O/Q, есть и буквы, и цифры. */
fun looksLikeVin(s: String): Boolean {
    val v = s.uppercase().filter { it.isLetterOrDigit() }
    return v.length == 17 && v.none { it in "IOQ" } && v.any { it.isDigit() } && v.any { it.isLetter() }
}

/** Номер кузова японских авто: «SGL5-400683» — код кузова, дефис, номер. */
fun looksLikeFrame(s: String): Boolean =
    Regex("^[A-Z]{2,4}\\d{0,3}[A-Z]?-\\d{4,7}$").matches(s.trim().uppercase())


/** Раздел только для вошедших: гостю — объяснение и кнопка входа. */
@Composable
fun LoginPrompt(section: String, onLogin: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(section, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(AppConfig.text("login.prompt", "Войдите, чтобы заказывать, следить за заказами и хранить машины в гараже."))
        Spacer(Modifier.height(16.dp))
        Button(onClick = onLogin, modifier = Modifier.fillMaxWidth()) { Text(AppConfig.text("login.enter", "Войти")) }
    }
}

/** Разделы быстрого подбора: подпись меняется в настройках, слово для поиска по группам Laximo — нет. */
private val QUICK_PARTS: List<Pair<String, String>> get() = listOf(
    AppConfig.text("home.quick.filters", "Фильтры") to "фильтр",
    AppConfig.text("home.quick.brakes", "Тормоза") to "тормоз",
    AppConfig.text("home.quick.suspension", "Подвеска") to "подвеск",
    AppConfig.text("home.quick.plugs", "Свечи") to "свеч",
    AppConfig.text("home.quick.belts", "Ремни") to "ремень"
)

@Composable
private fun MyCarCard(onOpenGarage: () -> Unit) {
    val ctx = LocalContext.current
    fun pick(list: List<com.example.myapplication.abcp.GarageCar>?) =
        list?.let { com.example.myapplication.abcp.GarageFavorite.sorted(ctx, it) }?.firstOrNull { it.canPick }
    // Сразу — из памяти или с диска; в ABCP loadGarage идёт не чаще раза в 10 минут (и после изменения гаража)
    var car by remember { mutableStateOf(pick(com.example.myapplication.abcp.GarageCache.peek(ctx))) }
    LaunchedEffect(Unit) {
        runCatching { loadGarage(ctx) }.getOrNull()?.let { car = pick(it) }
    }
    val c = car ?: return
    fun open(query: String?) {
        val q = c.query
        if (q.isBlank()) return
        ctx.startActivity(
            Intent(ctx, VinSearchActivity::class.java).putExtra("prefillVin", q)
                .apply { if (query != null) putExtra("quickQuery", query) }
        )
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(AppConfig.text("home.my_car", "Моя машина"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(c.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                TextButton(onClick = onOpenGarage) { Text(AppConfig.text("home.garage", "Гараж")) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QUICK_PARTS.forEach { (title, q) -> AssistChip(onClick = { open(q) }, label = { Text(title) }) }
                AssistChip(onClick = { open(null) }, label = { Text(AppConfig.text("home.all_parts", "Все запчасти")) })
            }
        }
    }
}

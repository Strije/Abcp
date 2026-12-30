package com.example.myapplication.abcp

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import com.example.myapplication.AppConfig
import com.example.myapplication.R
import com.example.myapplication.SessionManager
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/** Статус одной позиции заказа. key — стабильный ключ позиции между проверками. */
data class PositionStatus(
    val key: String,
    val order: String,
    val title: String,
    val status: String,
    /** «Бренд номер» — так позицию называет сервер в push; по нему push и своя проверка узнают одно изменение */
    val code: String = title,
    /** Цвет статуса из ABCP (#RRGGBB), если сервер прислал его в push; пусто — нейтральная точка в ленте */
    val color: String = ""
)

/** Позиции всех заказов из ответа orders?format=p (items и positions — массив или объект). */
fun collectPositionStatuses(root: JsonElement): List<PositionStatus> {
    val ordersEl = if (root.isJsonObject && root.asJsonObject.has("items")) root.asJsonObject.get("items") else root
    return items(ordersEl).flatMap { oe ->
        val o = oe.takeIf { it.isJsonObject }?.asJsonObject ?: return@flatMap emptyList()
        val number = o.get("number")?.takeIf { it.isJsonPrimitive }?.asString ?: return@flatMap emptyList()
        val positions = o.get("positions")?.let { items(it) }.orEmpty()
        // Ключ — по бренду+номеру и порядковому номеру среди одинаковых позиций: перестановка разных
        // позиций в ответе ABCP не должна выглядеть сменой статусов
        val seen = mutableMapOf<String, Int>()
        positions.mapNotNull { pe ->
            val p = pe.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            fun s(k: String) = p.get(k)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            val status = s("status").ifBlank { return@mapNotNull null }
            val brand = s("brand"); val num = s("number")
            val base = "$number|$brand|$num"
            val idx = seen.getOrDefault(base, 0).also { seen[base] = it + 1 }
            PositionStatus(
                key = "$base|$idx",
                order = number,
                title = s("description").ifBlank { "$brand $num".trim() },
                status = status,
                code = "$brand $num".trim().ifBlank { s("description") }
            )
        }
    }
}

/** Изменившиеся позиции. Новые (которых не было в прошлый раз) не считаются — их заказал сам человек. */
fun changedStatuses(previous: Map<String, String>, now: List<PositionStatus>): List<PositionStatus> =
    now.filter { p -> previous[p.key].let { it != null && it != p.status } }

/** Одно и то же изменение для push и для своей проверки: заказ + «бренд номер» + новый статус. */
fun changeKey(p: PositionStatus): String =
    listOf(p.order, p.code, p.status).joinToString("|") { it.trim().lowercase().replace(Regex("\\s+"), " ") }

/** Сколько помним показанное изменение: дольше — статус мог честно вернуться (В пути → Отказ → В пути). */
const val SHOWN_TTL_MS = 14L * 24 * 3600 * 1000
private const val SHOWN_MAX = 500

/**
 * Отбирает изменения, которые ещё не показывали (ни push, ни своя проверка), и отмечает их.
 * Возвращает (новые, обновлённые отметки ключ → время). Отметки старше [SHOWN_TTL_MS] забываются.
 */
fun takeUnshown(shown: Map<String, Long>, changed: List<PositionStatus>, now: Long): Pair<List<PositionStatus>, Map<String, Long>> {
    val marks = shown.filterValues { now - it < SHOWN_TTL_MS }.toMutableMap()
    val fresh = mutableListOf<PositionStatus>()
    for (p in changed) {
        val k = changeKey(p)
        if (k in marks) continue
        // Помним только последний показанный статус позиции: иначе A→B→A→B в пределах 14 дней
        // считался бы уже показанным и последнее изменение терялось
        val base = k.substringBeforeLast('|')
        marks.keys.removeAll { it != k && it.startsWith("$base|") }
        marks[k] = now
        fresh += p
    }
    val kept = if (marks.size <= SHOWN_MAX) marks
        else marks.entries.sortedByDescending { it.value }.take(SHOWN_MAX).associate { it.key to it.value }
    return fresh to kept
}

/**
 * Статус, после которого позиция больше не меняется (выдано, отказ, возврат, отмена).
 * По названию: в снимке хранятся только названия статусов. Незнакомый статус считаем незавершённым.
 */
fun isClosedStatus(status: String): Boolean {
    val s = status.trim().lowercase().replace('ё', 'е')
    if (s.isEmpty()) return false
    // «Не выдан», «Отмена запрошена», «Ожидает возврата» — позиция ещё в работе, а не завершена
    if (Regex("(^|[^а-яa-z])не\\s+(выдан|отмен|возврат|аннулир|отказ)").containsMatchIn(s)) return false
    if ("запрошен" in s || "ожида" in s) return false
    // Слово статуса с начала слова, а не кусок другого слова
    return Regex("(^|[^а-яa-z])(выдан|отказ|возврат|отмен|аннулир)").containsMatchIn(s)
}

/** Есть ли в снимке (позиция → статус) хоть одна незавершённая позиция. Снимка ещё нет (null) — считаем, что есть. */
fun hasActiveOrders(snapshot: Map<String, String>?): Boolean =
    snapshot == null || snapshot.values.any { !isClosedStatus(it) }

/** Незавершённых заказов нет — проверяем редко */
internal const val WATCH_IDLE_MIN = 6L * 60
/** Push работает: статусы присылает сервер, своя проверка — только страховка (push не дошёл, Xiaomi усыпляет RuStore) */
internal const val WATCH_PUSH_MIN = 2L * 60
/** Push нет — узнать о статусе можно только своей проверкой */
internal const val WATCH_NO_PUSH_MIN = 20L

/**
 * Период фоновой проверки заказов, минуты. Каждая проверка — запрос к ABCP с каждой установки, а лимит общий
 * на магазин: нет незавершённых заказов — раз в 6 часов; есть и push работает — раз в 2 часа; push нет — раз в 20 минут.
 */
fun watchPeriodMinutes(hasActive: Boolean, pushWorks: Boolean): Long = when {
    !hasActive -> WATCH_IDLE_MIN
    pushWorks -> WATCH_PUSH_MIN
    else -> WATCH_NO_PUSH_MIN
}

/** Тип записи ленты: статус заказа, ответ менеджера в чате, акция или информационное сообщение. */
const val FEED_ORDER = "order"
const val FEED_CHAT = "chat"
const val FEED_PROMO = "promo"

/** Сколько записей храним локально в ленте уведомлений. */
internal const val FEED_MAX = 100

/**
 * Запись ленты: статус заказа, ответ менеджера или акция/инфо. Первые четыре поля — старый формат
 * (только статусы заказов); [parseFeed] читает и его, и новый формат с [kind]/[body]/[link].
 */
data class FeedItem(
    val time: Long,
    val order: String = "",
    val title: String = "",
    val status: String = "",
    val kind: String = FEED_ORDER,
    val body: String = "",
    val link: String = "",
    /** Цвет статуса из ABCP для точки в ленте; пусто — цвет темы */
    val statusColor: String = ""
)

/**
 * Разбор ленты из SharedPreferences. Старый формат без kind/body/link читается как статусы заказов;
 * незнакомый kind из будущих версий показываем как инфо. Битые элементы пропускаем, не теряя остальные.
 */
internal fun parseFeed(json: String?): List<FeedItem> {
    if (json.isNullOrBlank()) return emptyList()
    return runCatching {
        val root = JsonParser.parseString(json)
        if (!root.isJsonArray) return@runCatching emptyList()
        root.asJsonArray.mapNotNull { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            fun str(key: String): String = o.get(key)?.takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asString }.getOrNull() }.orEmpty()
            val time = o.get("time")?.takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asLong }.getOrNull() } ?: 0L
            val order = str("order")
            val title = str("title")
            val status = str("status")
            val body = str("body")
            val rawKind = str("kind")
            val kind = when (rawKind) {
                FEED_ORDER, FEED_CHAT, FEED_PROMO -> rawKind
                "" -> FEED_ORDER // старый формат до полной ленты — только статусы заказов
                else -> FEED_PROMO
            }
            if (title.isBlank() && body.isBlank() && order.isBlank()) return@mapNotNull null
            FeedItem(time, order, title, status, kind, body, str("link"), str("statusColor").ifBlank { str("color") })
        }
    }.getOrDefault(emptyList())
}

/** Новые записи сверху, помним не больше [max]. */
internal fun appendFeed(feed: List<FeedItem>, added: List<FeedItem>, max: Int = FEED_MAX): List<FeedItem> =
    (added + feed).take(max)

/** Непрочитанные — все записи ленты (статусы, чат, акции) новее последнего открытия экрана уведомлений. */
internal fun countUnread(feed: List<FeedItem>, seen: Long): Int = feed.count { it.time > seen }

// ---------------- Фоновая проверка ----------------

object OrderStatusWatch {
    private const val WORK = "order-status-watch"
    private const val PREFS = "order_status_snapshot"
    private const val KEY = "snapshot"
    private const val SHOWN = "shown"
    private const val LAST_CHECK = "last_check"
    /** Снимок сделан этой версией (раньше при работающем push снимок не обновлялся и мог устареть на недели) */
    private const val FRESH = "snapshot_v2"
    const val CHANNEL = "order_status"
    /** Не чаще раза в 5 минут — бережём ABCP (открыли-закрыли приложение десять раз подряд — один запрос) */
    const val MIN_INTERVAL_MS = 5L * 60 * 1000
    private const val NEWS_ID = 7003
    /** Как запланирована проверка: работает ли push и какой период стоит сейчас (минуты) */
    private const val PUSH_WORKS = "push_works"
    private const val PERIOD_MIN = "period_min"

    private val mutex = Mutex()   // один запрос orders?format=p за раз
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Поколение аккаунта: stop() увеличивает — ответы запросов, начатых до выхода, не применяются */
    @Volatile private var accountEpoch = 0L

    /**
     * Своя проверка по расписанию; период — [watchPeriodMinutes]. pushWorks — сервер принял токен устройства
     * и шлёт push (Push.send). UPDATE — поменять период у уже запланированной.
     */
    fun schedule(ctx: Context, pushWorks: Boolean = false) {
        val app = ctx.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val minutes = periodMinutes(app, pushWorks)
        p.edit().putBoolean(PUSH_WORKS, pushWorks).putLong(PERIOD_MIN, minutes).apply()
        val req = PeriodicWorkRequestBuilder<OrderStatusWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /**
     * Период проверки, минуты. По последнему снимку нет ни одного незавершённого заказа — раз в 6 часов
     * (иначе проверка шла бы у всех бессрочно); снимка ещё нет или он устарел — считаем, что заказы есть.
     */
    private fun periodMinutes(ctx: Context, pushWorks: Boolean): Long {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val snapshot = load(ctx).takeIf { p.getBoolean(FRESH, false) }
        return watchPeriodMinutes(hasActiveOrders(snapshot), pushWorks)
    }

    /**
     * После проверки: появился незавершённый заказ — возвращаем обычный период, все завершены — ставим редкий.
     * Работает, только если проверка уже запланирована (после входа её планирует Push.register).
     */
    private fun reschedule(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val planned = p.getLong(PERIOD_MIN, 0)
        if (planned <= 0) return
        val pushWorks = p.getBoolean(PUSH_WORKS, false)
        if (periodMinutes(ctx, pushWorks) != planned) schedule(ctx, pushWorks)
    }

    /**
     * Заказ только что оформлен: возвращаем обычный период проверки, не дожидаясь следующей сверки
     * (для экрана оформления; без вызова период вернётся при первой же сверке — при открытии главного экрана).
     */
    fun onOrderPlaced(ctx: Context) {
        val app = ctx.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getLong(PERIOD_MIN, 0) != WATCH_IDLE_MIN) return
        // Снимок устарел: в нём нет нового заказа — следующая сверка запомнит его заново
        p.edit().putBoolean(FRESH, false).apply()
        schedule(app, p.getBoolean(PUSH_WORKS, false))
    }

    /** Отмечает изменения как показанные; возвращает те, что ещё не показывали. Общий для push и проверки. */
    @Synchronized
    fun markShown(ctx: Context, changed: List<PositionStatus>): List<PositionStatus> {
        // После выхода из аккаунта запоздавший push не должен ничего отмечать и писать
        if (!SessionManager(ctx).isLoggedIn()) return emptyList()
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val shown = runCatching {
            Gson().fromJson<Map<String, Long>>(p.getString(SHOWN, null) ?: "{}", object : TypeToken<Map<String, Long>>() {}.type)
        }.getOrNull().orEmpty()
        val (fresh, kept) = takeUnshown(shown, changed, System.currentTimeMillis())
        p.edit().putString(SHOWN, Gson().toJson(kept)).apply()
        return fresh
    }

    /**
     * Сверка с ABCP: изменения с прошлой проверки, которых ещё не показывали (уже записаны в ленту).
     * null — не проверяли (рано, не вошли, нет сети). Первый раз — только запоминаем снимок.
     */
    suspend fun check(ctx: Context): Map<String, List<PositionStatus>>? = mutex.withLock {
        val app = ctx.applicationContext
        val session = SessionManager(app)
        if (!session.isLoggedIn()) return@withLock null
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val t = System.currentTimeMillis()
        if (t - p.getLong(LAST_CHECK, 0) in 0 until MIN_INTERVAL_MS) return@withLock null
        p.edit().putLong(LAST_CHECK, t).apply()  // и при ошибке: не долбить ABCP повторами

        val login = session.login()
        val epoch = accountEpoch
        val resp = runCatching {
            fetchOrdersWithPositions(
                ApiClient.create(), login, session.passMd5(),
                com.example.myapplication.AppConfig.ordersLimit()
            )
        }.getOrNull()
        val body = resp?.takeIf { it.isSuccessful }?.body() ?: return@withLock null
        val now = collectPositionStatuses(body)
        // Выход из аккаунта (или смена клиента), пока шёл запрос: результат прошлого клиента не сохраняем
        synchronized<Map<String, List<PositionStatus>>?>(this@OrderStatusWatch) {
            if (epoch != accountEpoch) return@synchronized null
            val cur = SessionManager(app)
            if (!cur.isLoggedIn() || cur.login() != login) return@synchronized null
            val stored = load(app)
            // Пустой ответ при уже известных заказах — сбой выдачи, а не «все заказы исчезли»:
            // не затираем снимок, иначе следующие смены статусов посчитаются новыми и не покажутся
            if (now.isEmpty() && !stored.isNullOrEmpty()) return@synchronized null
            val previous = stored.takeIf { p.getBoolean(FRESH, false) }
            save(app, now)
            p.edit().putBoolean(FRESH, true).apply()
            runCatching { reschedule(app) }
            // Первый раз — только запоминаем, чтобы не завалить уведомлениями по старым заказам
            if (previous == null) return@synchronized emptyMap<String, List<PositionStatus>>()

            val fresh = markShown(app, changedStatuses(previous, now))
            fresh.groupBy { it.order }.onEach { (order, list) -> addToFeed(app, order, list) }
        }
    }

    /** Открыли приложение: тихо подтянуть, что пропустили (push не дошёл), и показать одно уведомление. */
    fun catchUpOnOpen(ctx: Context, onDone: (Int) -> Unit = {}) {
        val app = ctx.applicationContext
        val session = SessionManager(app)
        val login = session.login()
        val epoch = accountEpoch
        scope.launch {
            val news = runCatching { check(app) }.getOrNull()
            val sameAccount = synchronized(this@OrderStatusWatch) {
                epoch == accountEpoch && SessionManager(app).let { it.isLoggedIn() && it.login() == login }
            }
            if (sameAccount && !news.isNullOrEmpty()) showNewsNotification(app, news.values.flatten())
            onDone(if (sameAccount) news?.values?.sumOf { it.size } ?: 0 else 0)
        }
    }

    /** При выходе из аккаунта: не следить и забыть статусы прошлого клиента. */
    @Synchronized
    fun stop(ctx: Context) {
        accountEpoch++
        WorkManager.getInstance(ctx).cancelUniqueWork(WORK)
        // Новости прошлого клиента новому не нужны
        runCatching { NotificationManagerCompat.from(ctx).cancel(NEWS_ID) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        feedRevision.intValue = feedRevision.intValue + 1
    }

    internal fun load(ctx: Context): Map<String, String>? {
        val json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return null
        return runCatching {
            Gson().fromJson<Map<String, String>>(json, object : TypeToken<Map<String, String>>() {}.type)
        }.getOrNull()
    }

    internal fun save(ctx: Context, now: List<PositionStatus>) {
        val json = Gson().toJson(now.associate { it.key to it.status })
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json).apply()
    }

    // ---- Лента уведомлений: история статусов, ответов менеджера и акций ----

    private const val FEED = "feed"
    private const val SEEN = "feed_seen"

    /** Меняется при любой записи в ленту и отметке «прочитано» — по нему экраны пересчитывают бейдж. */
    internal val feedRevision = mutableIntStateOf(0)

    fun feed(ctx: Context): List<FeedItem> =
        parseFeed(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(FEED, null))

    @Synchronized
    private fun addFeed(ctx: Context, added: List<FeedItem>) {
        if (added.isEmpty()) return
        val all = appendFeed(feed(ctx), added)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(FEED, Gson().toJson(all)).apply()
        feedRevision.intValue = feedRevision.intValue + 1
    }

    /** «Есть новости по заказам» — одно на все изменения, нажатие открывает ленту. */
    private fun showNewsNotification(ctx: Context, changed: List<PositionStatus>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(
            ctx, NEWS_ID,
            Intent(ctx, NotificationsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val lines = changed.take(8).joinToString("\n") {
            AppConfig.text("notification.position_line", "№ {0}: {1} — {2}", it.order, it.title, it.status)
        } + (if (changed.size > 8) "\n" + AppConfig.text("notification.more", "…и ещё {0}", changed.size - 8) else "")
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(AppConfig.text("notification.news_title", "Есть новости по заказам"))
            .setContentText(
                if (changed.size == 1) AppConfig.text("notification.news_one", "№ {0}: {1}", changed[0].order, changed[0].status)
                else AppConfig.text("notification.news_many", "Изменились статусы: {0} поз.", changed.size)
            )
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(NEWS_ID, n) }
    }

    internal fun addToFeed(ctx: Context, order: String, changed: List<PositionStatus>) {
        val now = System.currentTimeMillis()
        addFeed(ctx, changed.map {
            FeedItem(time = now, order = order, title = it.title, status = it.status, statusColor = it.color)
        })
    }

    /** Ответ менеджера (push type=chat). Текст режем — SharedPreferences не резиновые. */
    fun addChatToFeed(ctx: Context, title: String, body: String, link: String? = null) {
        val t = title.trim().ifBlank { AppConfig.text("push.chat_default", "Менеджер ответил") }.take(200)
        addFeed(ctx, listOf(FeedItem(
            time = System.currentTimeMillis(), title = t, kind = FEED_CHAT,
            body = body.trim().take(500), link = link.orEmpty().trim()
        )))
    }

    /** Акция или информационное сообщение (push type=promo или fallback без заказа). */
    fun addPromoToFeed(ctx: Context, title: String, body: String, link: String? = null) {
        val t = title.trim().ifBlank { AppConfig.text("push.fallback_title", "Автодруг92") }.take(200)
        addFeed(ctx, listOf(FeedItem(
            time = System.currentTimeMillis(), title = t, kind = FEED_PROMO,
            body = body.trim().take(500), link = link.orEmpty().trim()
        )))
    }

    fun unreadCount(ctx: Context): Int {
        val seen = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(SEEN, 0)
        return countUnread(feed(ctx), seen)
    }

    /** Отметить прочитанными показанные записи: до времени самой новой из них (а не «сейчас»). */
    fun markSeen(ctx: Context, shown: List<FeedItem> = feed(ctx)) {
        val newest = shown.maxOfOrNull { it.time } ?: return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (newest <= p.getLong(SEEN, 0)) return
        p.edit().putLong(SEEN, newest).apply()
        feedRevision.intValue = feedRevision.intValue + 1
    }

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL, AppConfig.text("notification.channel.orders", "Статусы заказов"), NotificationManager.IMPORTANCE_DEFAULT
            )
            ch.description = AppConfig.text("notification.channel.orders_desc", "Когда меняется статус позиции в заказе")
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }
}

class OrderStatusWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    // Без retry: не дошли до ABCP — следующая проверка по расписанию, лишних запросов не надо
    override suspend fun doWork(): Result {
        OrderStatusWatch.check(applicationContext)?.forEach { (order, list) -> notify(order, list) }
        // Процесс фоновой проверки живёт недолго — счётчик запросов ABCP пишем на диск сразу
        AbcpCallCounter.flush()
        return Result.success()
    }
    private fun notify(order: String, changed: List<PositionStatus>) = showOrderNotification(applicationContext, order, changed)
}

/** Уведомление о заказе: из фоновой проверки или из push. Нажатие — открыть заказ. */
fun showOrderNotification(
    ctx: Context, order: String?, changed: List<PositionStatus>,
    customTitle: String? = null, customText: String? = null,
    /** Адрес магазина — кнопка «Маршрут» в уведомлении «готово к выдаче» */
    routeAddress: String? = null,
    /** Ссылка из push (avtodrug92://… или https://) — нажатие открывает её вместо заказа */
    link: String? = null
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return
    OrderStatusWatch.ensureChannel(ctx)

    // Заказ открываем через общую точку входа для ссылок: она кладёт под заказ главный экран и проверяет вход
    // (раньше экран заказа открывался напрямую — «назад» вела на рабочий стол, гость видел пустой экран)
    val intent = linkIntent(ctx, link)
        ?: order?.let { linkIntent(ctx, "${com.example.myapplication.DeepLink.SCHEME}://order/$it") }
        ?: Intent(ctx, com.example.myapplication.MainActivity::class.java)
    val open = PendingIntent.getActivity(
        ctx, (order ?: "push").hashCode() + (link?.hashCode() ?: 0),
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val first = changed.firstOrNull()
    val orderNo = order.orEmpty()
    val title = customTitle ?: when {
        first == null -> AppConfig.text("notification.order_title", "Заказ № {0}", orderNo)
        changed.size == 1 || changed.all { it.status == first.status } ->
            AppConfig.text("notification.order_status", "Заказ № {0}: {1}", orderNo, first.status)
        else -> AppConfig.text("notification.order_changed", "Заказ № {0}: изменились статусы", orderNo)
    }
    val lines = customText ?: changed.joinToString("\n") { "${it.title} — ${it.status}" }

    val n = NotificationCompat.Builder(ctx, OrderStatusWatch.CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(
            customText ?: if (changed.size == 1) first?.title
            else AppConfig.text("notification.positions", "{0} поз.", changed.size)
        )
        .setStyle(NotificationCompat.BigTextStyle().bigText(lines))
        .setContentIntent(open)
        .setAutoCancel(true)
        .apply {
            if (routeAddress != null) {
                val place = com.example.myapplication.routePlace(routeAddress, com.example.myapplication.StoreInfo.city)
                val label = AppConfig.text("notification.route_point", "{0}, {1}", place.city, place.address)
                val route = PendingIntent.getActivity(
                    ctx, ("route" + order).hashCode(),
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(place.geoUri(label)))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                addAction(0, AppConfig.text("store.route", "Маршрут"), route)
            }
        }
        .build()
    runCatching { NotificationManagerCompat.from(ctx).notify((order ?: "push").hashCode(), n) }
}

/** Акции из рассылки — отдельный канал «Акции и новости»: его можно выключить, не теряя статусы заказов. */
fun showPromoNotification(ctx: Context, title: String, text: String, link: String? = null) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val ch = NotificationChannel(
            PROMO_CHANNEL, AppConfig.text("notification.channel.promo", "Акции и новости"), NotificationManager.IMPORTANCE_DEFAULT
        )
        ch.description = AppConfig.text("notification.channel.promo_desc", "Скидки и новости магазина")
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }
    // Своя ссылка у каждой рассылки: requestCode от ссылки, иначе новая рассылка подменит ссылку у прошлой
    val open = PendingIntent.getActivity(
        ctx, 7001 + (link?.hashCode() ?: 0),
        linkIntent(ctx, link) ?: Intent(ctx, com.example.myapplication.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val n = NotificationCompat.Builder(ctx, PROMO_CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()
    runCatching { NotificationManagerCompat.from(ctx).notify(("promo" + text).hashCode(), n) }
}

private const val PROMO_CHANNEL = "promo"

/** Нажатие на уведомление со ссылкой из push; ссылка не наша / битая — null (откроется экран по умолчанию). */
internal fun linkIntent(ctx: Context, link: String?): Intent? =
    link?.takeIf { com.example.myapplication.DeepLink.parse(it) != null }?.let { com.example.myapplication.DeepLink.intent(ctx, it) }

/** Каналы создаём при запуске: готовые уведомления от RuStore (рассылки, чат) приходят сразу в них. */
fun ensureNotificationChannels(ctx: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    OrderStatusWatch.ensureChannel(ctx)
    val nm = ctx.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(
        NotificationChannel(
            PROMO_CHANNEL, AppConfig.text("notification.channel.promo", "Акции и новости"), NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = AppConfig.text("notification.channel.promo_desc", "Скидки и новости магазина") }
    )
    nm.createNotificationChannel(
        NotificationChannel(
            "chat", AppConfig.text("notification.channel.chat", "Чат с магазином"), NotificationManager.IMPORTANCE_HIGH
        ).apply { description = AppConfig.text("notification.channel.chat_desc", "Ответы менеджера") }
    )
    nm.createNotificationChannel(
        NotificationChannel(
            "updates", AppConfig.text("notification.channel.updates", "Обновления"), NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = AppConfig.text("notification.channel.updates_desc", "Новая версия приложения") }
    )
}

/** Ответ менеджера в чате — отдельный канал «Чат с магазином», нажатие открывает чат. */
fun showChatNotification(ctx: Context, title: String, text: String, link: String? = null) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val ch = NotificationChannel(
            "chat", AppConfig.text("notification.channel.chat", "Чат с магазином"), NotificationManager.IMPORTANCE_HIGH
        )
        ch.description = AppConfig.text("notification.channel.chat_desc", "Ответы менеджера")
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }
    val open = PendingIntent.getActivity(
        ctx, 7002 + (link?.hashCode() ?: 0),
        linkIntent(ctx, link) ?: Intent(ctx, com.example.myapplication.ChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val n = NotificationCompat.Builder(ctx, "chat")
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()
    runCatching { NotificationManagerCompat.from(ctx).notify(7002, n) }
}

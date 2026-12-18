package com.example.myapplication.ui.dynamic

import com.example.myapplication.AppConfig
import com.example.myapplication.DeepLink
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Экран, который описывает сервер (server-driven UI): приложение рисует его само, а тексты, кнопки и порядок
 * блоков приходят с сервера. Так акцию, баннер, «О магазине» или подсказку можно поменять без выпуска версии.
 *
 * Формат (схема 1):
 * {
 *   "schema": 1,
 *   "title": "Заголовок",
 *   "blocks": [
 *     {"type":"text","text":"…","style":"h1|h2|body|caption|muted","align":"start|center"},
 *     {"type":"image","url":"https://…","height":180,"fit":"crop|fit"},
 *     {"type":"button","text":"…","style":"primary|secondary|text","action":{…}},
 *     {"type":"notice","text":"…","action":{…}},
 *     {"type":"card","blocks":[…]},
 *     {"type":"row","blocks":[…]},
 *     {"type":"bullets","items":["…"]},
 *     {"type":"divider"},
 *     {"type":"spacer","height":12}
 *   ]
 * }
 * Действие: {"type":"url|deeplink|search|offers|phone|copy|screen","value":"…","extra":"бренд"}.
 *
 * Разбор нарочно терпимый: незнакомый блок или неверная ссылка пропускаются, а не ломают весь экран.
 * Жёсткие границы (сколько блоков, какая длина) — чтобы один плохой ответ сервера не подвесил приложение.
 */
sealed interface UiNode {
    data class Paragraph(
        val text: String,
        val style: UiTextStyle = UiTextStyle.Body,
        val align: UiAlign = UiAlign.Start
    ) : UiNode

    data class Picture(
        val url: String,
        /** Высота в dp; null — по умолчанию. */
        val height: Int? = null,
        val fit: UiImageFit = UiImageFit.Crop
    ) : UiNode

    data class ActionButton(
        val text: String,
        val style: UiButtonStyle = UiButtonStyle.Primary,
        val action: UiAction
    ) : UiNode

    data class Notice(val text: String, val action: UiAction? = null) : UiNode

    /** Раскрывающийся блок: заголовок и текст. Для «Частых вопросов», условий, инструкций. */
    data class Accordion(val title: String, val text: String, val open: Boolean = false) : UiNode

    /** Горизонтальная лента картинок. */
    data class Gallery(val items: List<GalleryItem>) : UiNode

    data class Panel(val blocks: List<UiNode>) : UiNode

    data class Strip(val blocks: List<UiNode>) : UiNode

    data class Bullets(val items: List<String>) : UiNode

    data object Separator : UiNode

    data class Gap(val height: Int) : UiNode
}

enum class UiTextStyle {
    H1, H2, Body, Caption, Muted;

    companion object {
        fun of(raw: String?): UiTextStyle = when (raw?.trim()?.lowercase()) {
            "h1" -> H1
            "h2" -> H2
            "caption" -> Caption
            "muted" -> Muted
            else -> Body
        }
    }
}

enum class UiAlign {
    Start, Center;

    companion object {
        fun of(raw: String?): UiAlign = if (raw?.trim()?.lowercase() == "center") Center else Start
    }
}

enum class UiButtonStyle {
    Primary, Secondary, Text;

    companion object {
        fun of(raw: String?): UiButtonStyle = when (raw?.trim()?.lowercase()) {
            "secondary" -> Secondary
            "text" -> Text
            else -> Primary
        }
    }
}

enum class UiImageFit { Crop, Fit }

/** Что делать по нажатию. Значения проверены при разборе — обработчику остаётся только выполнить. */
data class UiAction(val type: Type, val value: String, val extra: String = "") {
    enum class Type { Url, Deeplink, Search, Offers, Phone, Copy, Screen }
}

data class GalleryItem(val url: String, val height: Int? = null)

data class UiScreen(val title: String, val blocks: List<UiNode>)

object UiScreenParser {
    /** Больше этого ответ сервера не принимаем: экран — не файл с картинками. */
    const val MAX_BYTES = 20_000
    private const val MAX_BLOCKS = 80
    private const val MAX_DEPTH = 4
    private const val MAX_TEXT = 2_000
    private const val MAX_ITEMS = 10
    private const val MAX_TITLE = 120
    private const val MAX_URL = 500

    private val NAME = Regex("^[a-z0-9_-]{1,40}$")
    private val PHONE = Regex("^\\+7\\d{10}$")

    /** Счётчик блоков на весь экран, включая вложенные: защита от «дерева» на сотни элементов. */
    private class Counter { var n = 0 }

    fun validName(name: String): Boolean = NAME.matches(name)

    fun parse(json: String): UiScreen? {
        if (json.length > MAX_BYTES) return null
        val root = runCatching { JsonParser.parseString(json) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        if (root.int("schema") != 1) return null
        val title = root.str("title")?.trim()?.take(MAX_TITLE).orEmpty()
        val blocks = parseBlocks(root.arr("blocks"), depth = 1, counter = Counter())
        if (blocks.isEmpty()) return null
        return UiScreen(title, blocks)
    }

    private fun parseBlocks(arr: JsonArray?, depth: Int, counter: Counter): List<UiNode> {
        if (arr == null || depth > MAX_DEPTH) return emptyList()
        return arr.mapNotNull { element ->
            if (counter.n >= MAX_BLOCKS) return@mapNotNull null
            val o = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            parseNode(o, depth, counter)?.also { counter.n++ }
        }
    }

    private fun parseNode(o: JsonObject, depth: Int, counter: Counter): UiNode? =
        when (o.str("type")?.trim()?.lowercase()) {
            "text" -> o.str("text")?.trim()?.take(MAX_TEXT)?.takeIf { it.isNotEmpty() }?.let {
                UiNode.Paragraph(it, UiTextStyle.of(o.str("style")), UiAlign.of(o.str("align")))
            }
            "image" -> https(o.str("url"))?.let {
                UiNode.Picture(
                    it,
                    o.int("height")?.coerceIn(40, 600),
                    if (o.str("fit")?.trim()?.lowercase() == "fit") UiImageFit.Fit else UiImageFit.Crop
                )
            }
            "button" -> {
                val text = o.str("text")?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
                val action = parseAction(o.obj("action"))
                if (text != null && action != null) UiNode.ActionButton(text, UiButtonStyle.of(o.str("style")), action) else null
            }
            "notice" -> o.str("text")?.trim()?.take(500)?.takeIf { it.isNotEmpty() }?.let {
                UiNode.Notice(it, parseAction(o.obj("action")))
            }
            "accordion" -> {
                val title = o.str("title")?.trim()?.take(120)?.takeIf { it.isNotEmpty() }
                val text = o.str("text")?.trim()?.take(MAX_TEXT)?.takeIf { it.isNotEmpty() }
                if (title != null && text != null) UiNode.Accordion(title, text, o.bool("open") == true) else null
            }
            "gallery" -> o.arr("items")?.mapNotNull { e ->
                val item = e.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                https(item.str("url"))?.let { GalleryItem(it, item.int("height")?.coerceIn(60, 400)) }
            }?.take(MAX_ITEMS)?.takeIf { it.isNotEmpty() }?.let { UiNode.Gallery(it) }
            "card" -> parseBlocks(o.arr("blocks"), depth + 1, counter).takeIf { it.isNotEmpty() }?.let { UiNode.Panel(it) }
            "row" -> parseBlocks(o.arr("blocks"), depth + 1, counter).takeIf { it.isNotEmpty() }?.let { UiNode.Strip(it.take(4)) }
            "bullets" -> o.arr("items")?.mapNotNull { e ->
                e.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim()?.take(300)
                    ?.takeIf { it.isNotEmpty() }
            }?.take(MAX_ITEMS)?.takeIf { it.isNotEmpty() }?.let { UiNode.Bullets(it) }
            "divider" -> UiNode.Separator
            "spacer" -> UiNode.Gap((o.int("height") ?: 12).coerceIn(4, 48))
            else -> null
        }

    private fun parseAction(o: JsonObject?): UiAction? {
        if (o == null) return null
        val type = o.str("type")?.trim()?.lowercase() ?: return null
        val value = o.str("value")?.trim().orEmpty()
        val extra = o.str("extra")?.trim()?.take(40).orEmpty()
        return when (type) {
            "url" -> if (value.startsWith("https://") && value.length <= MAX_URL && !value.contains(' '))
                UiAction(UiAction.Type.Url, value) else null
            "deeplink" -> if (value.startsWith("${DeepLink.SCHEME}://") && value.length <= MAX_URL &&
                DeepLink.parse(value) != null) UiAction(UiAction.Type.Deeplink, value) else null
            "search" -> if (value.isNotEmpty() && value.length <= 50) UiAction(UiAction.Type.Search, value) else null
            "offers" -> if (value.isNotEmpty() && value.length <= 50) UiAction(UiAction.Type.Offers, value, extra) else null
            "phone" -> if (PHONE.matches(value)) UiAction(UiAction.Type.Phone, value) else null
            "copy" -> if (value.isNotEmpty() && value.length <= 300) UiAction(UiAction.Type.Copy, value) else null
            "screen" -> if (NAME.matches(value)) UiAction(UiAction.Type.Screen, value) else null
            else -> null
        }
    }

    private fun https(raw: String?): String? = raw?.trim()?.takeIf {
        it.startsWith("https://") && it.length <= MAX_URL && !it.contains(' ')
    }

    private fun JsonObject.str(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.int(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.let { runCatching { it.asInt }.getOrNull() }

    private fun JsonObject.bool(key: String): Boolean? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun JsonObject.obj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.arr(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray
}

/** Встроенный экран для проверки: откройте avtodrug92://ui/demo — видно, как выглядят блоки без сервера. */
fun demoUiScreen(): UiScreen = UiScreen(
    AppConfig.text("screen.demo.title", "Так работает экран с сервера"),
    listOf(
        UiNode.Paragraph(AppConfig.text("screen.demo.heading", "Этот экран описан JSON-ом и рисуется приложением."), UiTextStyle.H2),
        UiNode.Paragraph(
            AppConfig.text(
                "screen.demo.intro",
                "Текст, кнопки, порядок блоков и ссылки можно менять без выпуска версии — " +
                    "на сервере или страницей avtodrug92.ru/api. Ниже — примеры всех блоков."
            ),
            UiTextStyle.Body
        ),
        UiNode.Notice(
            AppConfig.text("screen.demo.notice", "Объявление: нажмите, чтобы открыть поиск по номеру OC90."),
            UiAction(UiAction.Type.Search, "OC90")
        ),
        UiNode.Accordion(
            AppConfig.text("screen.demo.faq_title", "Частые вопросы"),
            AppConfig.text(
                "screen.demo.faq_text",
                "Раскрывающийся блок: сюда можно положить условия доставки, гарантии или ответы на вопросы. " +
                    "Свёрнут по умолчанию — экран не разрастается."
            ),
            open = false
        ),
        UiNode.Separator,
        UiNode.Bullets(
            listOf(
                AppConfig.text("screen.demo.bullet.text", "заголовок и обычный текст"),
                AppConfig.text("screen.demo.bullet.image", "картинка по ссылке https://…"),
                AppConfig.text("screen.demo.bullet.buttons", "кнопки: основная, вторая, ссылка"),
                AppConfig.text("screen.demo.bullet.blocks", "объявление, карточка, строка, список"),
                AppConfig.text("screen.demo.bullet.actions", "переход: экран, ссылка, поиск, телефон")
            )
        ),
        UiNode.ActionButton(
            AppConfig.text("screen.demo.search_button", "Искать OC90"),
            UiButtonStyle.Primary, UiAction(UiAction.Type.Search, "OC90")
        ),
        UiNode.ActionButton(
            AppConfig.text("screen.demo.chat_button", "Написать менеджеру"),
            UiButtonStyle.Secondary, UiAction(UiAction.Type.Deeplink, "avtodrug92://chat")
        ),
        UiNode.Gap(8)
    )
)

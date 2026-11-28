package com.example.myapplication.ui.dynamic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiScreenParserTest {

    private fun screen(json: String): UiScreen? = UiScreenParser.parse(json.trimIndent())

    @Test
    fun fullScreen() {
        val s = screen(
            """
            {
              "schema": 1,
              "title": "  Новогодняя акция  ",
              "blocks": [
                {"type": "text", "text": "Скидки", "style": "h1", "align": "center"},
                {"type": "text", "text": "Подробности", "style": "muted"},
                {"type": "image", "url": "https://avtodrug92.ru/p.jpg", "height": 240, "fit": "fit"},
                {"type": "button", "text": "Искать OC90", "style": "secondary",
                 "action": {"type": "search", "value": "OC90"}},
                {"type": "card", "blocks": [{"type": "text", "text": "В карточке"}]},
                {"type": "row", "blocks": [{"type": "text", "text": "Слева"}, {"type": "text", "text": "Справа"}]},
                {"type": "bullets", "items": ["раз", "  ", "два"]},
                {"type": "divider"},
                {"type": "spacer", "height": 1000}
              ]
            }
            """
        )!!
        assertEquals("Новогодняя акция", s.title)
        assertEquals(9, s.blocks.size)

        val h1 = s.blocks[0] as UiNode.Paragraph
        assertEquals("Скидки", h1.text)
        assertEquals(UiTextStyle.H1, h1.style)
        assertEquals(UiAlign.Center, h1.align)
        assertEquals(UiTextStyle.Muted, (s.blocks[1] as UiNode.Paragraph).style)

        val img = s.blocks[2] as UiNode.Picture
        assertEquals("https://avtodrug92.ru/p.jpg", img.url)
        assertEquals(240, img.height)
        assertEquals(UiImageFit.Fit, img.fit)

        val button = s.blocks[3] as UiNode.ActionButton
        assertEquals("Искать OC90", button.text)
        assertEquals(UiButtonStyle.Secondary, button.style)
        assertEquals(UiAction(UiAction.Type.Search, "OC90"), button.action)

        assertEquals(1, (s.blocks[4] as UiNode.Panel).blocks.size)
        assertEquals(2, (s.blocks[5] as UiNode.Strip).blocks.size)
        assertEquals(listOf("раз", "два"), (s.blocks[6] as UiNode.Bullets).items)
        assertEquals(UiNode.Separator, s.blocks[7])
        assertEquals(48, (s.blocks[8] as UiNode.Gap).height)   // высота зажата разумными пределами
    }

    @Test
    fun wrongRootIsRejected() {
        assertNull(screen(""))
        assertNull(screen("[]"))
        assertNull(screen("""{"schema": 2, "blocks": [{"type":"text","text":"x"}]}"""))
        assertNull(screen("""{"schema": 1}"""))
        assertNull(screen("""{"schema": 1, "blocks": []}"""))
        assertNull(screen("""{"schema": 1, "blocks": "нет"}"""))
        assertNull(screen("""{"schema": 1, "title": "x"}"""))
    }

    @Test
    fun accordionAndGallery() {
        val s = screen(
            """
            {"schema":1,"blocks":[
              {"type":"accordion","title":"Вопрос","text":"Ответ","open":true},
              {"type":"accordion","title":"","text":"нет"},
              {"type":"gallery","items":[
                {"url":"https://a.example/1.jpg","height":120},
                {"url":"http://bad.example/2.jpg"},
                {"url":"https://a.example/3.jpg","height":9999}
              ]}
            ]}
            """
        )!!
        assertEquals(2, s.blocks.size)
        val a = s.blocks[0] as UiNode.Accordion
        assertEquals("Вопрос", a.title)
        assertEquals("Ответ", a.text)
        assertTrue(a.open)
        val g = s.blocks[1] as UiNode.Gallery
        assertEquals(2, g.items.size)
        assertEquals(120, g.items[0].height)
        assertEquals(400, g.items[1].height)   // высота зажата разумными пределами
    }

    @Test
    fun oneBadBlockDoesNotBreakTheScreen() {
        val s = screen(
            """
            {"schema":1,"blocks":[
              {"type":"image","url":"http://evil.example/x.jpg"},
              {"type":"image","url":"https://ok.example/x.jpg"},
              {"type":"unknown","text":"что это"},
              {"type":"text","text":"   "},
              {"type":"text","text":"живой"},
              42
            ]}
            """
        )!!
        assertEquals(2, s.blocks.size)
        assertEquals("живой", (s.blocks[1] as UiNode.Paragraph).text)
    }

    @Test
    fun actionsAreChecked() {
        fun action(json: String): UiAction? {
            val s = screen("""{"schema":1,"blocks":[{"type":"button","text":"К","action":$json}]}""") ?: return null
            return (s.blocks.single() as UiNode.ActionButton).action
        }
        assertEquals(UiAction(UiAction.Type.Url, "https://avtodrug92.ru/a"), action("""{"type":"url","value":"https://avtodrug92.ru/a"}"""))
        assertEquals(UiAction(UiAction.Type.Deeplink, "avtodrug92://chat"), action("""{"type":"deeplink","value":"avtodrug92://chat"}"""))
        assertEquals(UiAction(UiAction.Type.Phone, "+79782195625"), action("""{"type":"phone","value":"+79782195625"}"""))
        assertEquals(UiAction(UiAction.Type.Copy, "текст"), action("""{"type":"copy","value":"текст"}"""))
        assertEquals(UiAction(UiAction.Type.Screen, "promo_ny"), action("""{"type":"screen","value":"promo_ny"}"""))
        assertEquals(UiAction(UiAction.Type.Offers, "OC90", "MAHLE"), action("""{"type":"offers","value":"OC90","extra":"MAHLE"}"""))

        assertNull(action("""{"type":"url","value":"http://avtodrug92.ru/a"}"""))
        assertNull(action("""{"type":"url","value":"javascript:alert(1)"}"""))
        assertNull(action("""{"type":"deeplink","value":"https://evil.example"}"""))
        assertNull(action("""{"type":"deeplink","value":"avtodrug92://unknown"}"""))
        assertNull(action("""{"type":"phone","value":"+7 978"}"""))
        assertNull(action("""{"type":"screen","value":"Плохое имя"}"""))
        assertNull(action("""{"type":"unknown","value":"x"}"""))
    }

    @Test
    fun tooManyBlocksAreCut() {
        val blocks = (1..100).joinToString(",") { """{"type":"text","text":"$it"}""" }
        val s = screen("""{"schema":1,"blocks":[$blocks]}""")!!
        assertEquals(80, s.blocks.size)
    }

    @Test
    fun tooDeepIsDropped() {
        // 5 уровней вложенности: внутренний текст уже не принимаем
        val json = """{"schema":1,"blocks":[{"type":"card","blocks":[{"type":"card","blocks":[{"type":"card","blocks":[
            {"type":"card","blocks":[{"type":"card","blocks":[{"type":"text","text":"глубоко"}]}]}]}]}]}]}"""
        assertNull(screen(json))
    }

    @Test
    fun tooBigIsRejected() {
        assertNull(UiScreenParser.parse("""{"schema":1,"title":"""" + "я".repeat(UiScreenParser.MAX_BYTES) + """"}"""))
    }

    @Test
    fun nameIsChecked() {
        assertTrue(UiScreenParser.validName("promo_ny"))
        assertTrue(UiScreenParser.validName("demo"))
        assertTrue(UiScreenParser.validName("a-b_1"))
        assertTrue(!UiScreenParser.validName(""))
        assertTrue(!UiScreenParser.validName("Промо"))
        assertTrue(!UiScreenParser.validName("a/b"))
        assertTrue(!UiScreenParser.validName("a".repeat(41)))
    }

    @Test
    fun demoIsValid() {
        val demo = demoUiScreen()
        assertTrue(demo.blocks.size >= 5)
        assertEquals("Так работает экран с сервера", demo.title)
    }
}

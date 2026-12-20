package com.example.myapplication

import com.example.myapplication.abcp.FEED_CHAT
import com.example.myapplication.abcp.FEED_MAX
import com.example.myapplication.abcp.FEED_ORDER
import com.example.myapplication.abcp.FEED_PROMO
import com.example.myapplication.abcp.FeedItem
import com.example.myapplication.abcp.appendFeed
import com.example.myapplication.abcp.countUnread
import com.example.myapplication.abcp.parseFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Лента уведомлений: старый формат читается как статусы заказов, чат/акции сохраняют тип, лимит 100. */
class FeedTest {

    @Test
    fun oldFeedFormatReadsAsOrderStatuses() {
        val json = """
            [
              {"time":2000,"order":"1001","title":"VAG 04E115561H","status":"Готово к выдаче"},
              {"time":1000,"order":"1002","title":"NGK LZKR6B10E","status":"В пути"}
            ]
        """
        val feed = parseFeed(json)
        assertEquals(2, feed.size)
        assertEquals(FEED_ORDER, feed[0].kind)
        assertEquals("1001", feed[0].order)
        assertEquals("Готово к выдаче", feed[0].status)
        assertEquals("", feed[0].body)
        assertEquals("", feed[0].link)
    }

    @Test
    fun feedKeepsStatusColorFromPush() {
        val feed = parseFeed("""[{"time":1,"order":"7","title":"В пути","status":"В пути","statusColor":"#FFFF00"}]""")
        assertEquals("#FFFF00", feed.single().statusColor)
        // Старый вариант поля, который может прислать сервер, тоже читаем
        assertEquals("E0F7AE", parseFeed("""[{"time":2,"title":"x","status":"s","color":"E0F7AE"}]""").single().statusColor)
        assertEquals("", parseFeed("""[{"time":3,"title":"x","status":"s"}]""").single().statusColor)
    }

    @Test
    fun chatAndPromoKeepKindBodyAndLink() {
        val json = """
            [
              {"time":3000,"order":"","title":"Менеджер ответил","status":"","kind":"chat","body":"Да, деталь в наличии","link":""},
              {"time":2500,"order":"","title":"Автодруг92","status":"","kind":"promo","body":"Скидка 15%","link":"avtodrug92://news/2"}
            ]
        """
        val feed = parseFeed(json)
        assertEquals(listOf(FEED_CHAT, FEED_PROMO), feed.map { it.kind })
        assertEquals("Да, деталь в наличии", feed[0].body)
        assertEquals("avtodrug92://news/2", feed[1].link)
    }

    @Test
    fun unknownKindFallsBackToPromoAndBrokenItemsAreSkipped() {
        val json = """
            [
              "not-an-object",
              {"time":1,"kind":"future","title":"Новое","body":"текст"},
              {"time":2,"kind":"order","order":"5","title":"","status":"","body":""},
              {"time":3,"order":"6","title":"Позиция","status":"В пути","kind":"order"}
            ]
        """
        val feed = parseFeed(json)
        assertEquals(3, feed.size)
        assertEquals(FEED_PROMO, feed[0].kind)
        assertEquals("Новое", feed[0].title)
        assertEquals(FEED_ORDER, feed[1].kind)
        assertEquals("5", feed[1].order)
        assertEquals(FEED_ORDER, feed[2].kind)
        assertEquals("6", feed[2].order)
    }

    @Test
    fun blankOrBrokenJsonGivesEmptyFeed() {
        assertTrue(parseFeed(null).isEmpty())
        assertTrue(parseFeed("").isEmpty())
        assertTrue(parseFeed("{not json").isEmpty())
        assertTrue(parseFeed("{}").isEmpty())
    }

    @Test
    fun newEntriesGoFirstAndFeedStopsAtHundred() {
        val old = (1..100).map { FeedItem(time = it.toLong(), order = "1000", title = "Старая $it", status = "В пути") }
        val fresh = FeedItem(time = 5000, title = "Новая", kind = FEED_CHAT, body = "Ответ")
        val merged = appendFeed(old.asReversed(), listOf(fresh))
        assertEquals(FEED_MAX, merged.size)
        assertEquals("Новая", merged.first().title)
        assertEquals(100L, merged[1].time)
        assertEquals("Старая 2", merged.last().title)
    }

    @Test
    fun unreadCountsAllKindsAfterSeenTime() {
        val feed = listOf(
            FeedItem(time = 100, order = "1", title = "Позиция", status = "Готово", kind = FEED_ORDER),
            FeedItem(time = 200, title = "Ответ", kind = FEED_CHAT, body = "Текст"),
            FeedItem(time = 300, title = "Акция", kind = FEED_PROMO, body = "Скидка")
        )
        assertEquals(0, countUnread(feed, seen = 300))
        assertEquals(2, countUnread(feed, seen = 100))
        assertEquals(3, countUnread(feed, seen = 0))
    }
}

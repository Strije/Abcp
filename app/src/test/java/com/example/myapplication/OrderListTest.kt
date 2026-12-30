package com.example.myapplication

import com.example.myapplication.abcp.orderListDisplay
import com.example.myapplication.abcp.parseOrdersWithPositions
import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderListTest {

    private fun parse(json: String) = parseOrdersWithPositions(JsonParser.parseString(json), Gson())

    @Test
    fun parsesPositionsArrayAndObject() {
        val array = parse(
            """{"items":{"1001":{"number":"1001","status":"Готово к выдаче","positions":[
                {"brand":"VAG","number":"04E115561H","status":"Готово к выдаче"},
                {"brand":"NGK","number":"LZKR6B10E","status":"В пути"}]}}}"""
        )
        assertEquals(1, array.size)
        assertEquals("1001", array[0].number)
        assertEquals(2, array[0].positions?.size)

        val obj = parse(
            """{"items":{"1002":{"number":"1002","status":"В пути","positions":{
                "0":{"brand":"KYB","number":"333305","status":"В пути"}}}}}"""
        )
        assertEquals(1, obj.size)
        assertEquals("В пути", obj[0].status)
        assertEquals(1, obj[0].positions?.size)
        assertEquals("В пути", obj[0].positions?.first()?.status)
    }

    @Test
    fun partlyReadyOrderShowsLaggingPositionAndReadyCount() {
        val order = parse(
            """{"items":{"1001":{"number":"1001","status":"Готово к выдаче","statusColor":"#00aa00","positions":[
                {"brand":"VAG","number":"04E115561H","status":"Готово к выдаче","statusColor":"#00ff00"},
                {"brand":"NGK","number":"LZKR6B10E","status":"В пути"}]}}}"""
        ).single()
        val display = orderListDisplay(order)
        assertEquals("В пути", display.status)
        // Цвет берём у «отстающей» позиции, если он есть, иначе у заказа
        assertEquals("#00aa00", display.statusColor)
        assertNotNull(display.partlyReady)
        assertTrue(display.partlyReady!!.contains("1"))
        assertTrue(display.partlyReady!!.contains("2"))
    }

    @Test
    fun orderWithoutPositionsKeepsRawStatus() {
        val order = parse("""{"items":{"1003":{"number":"1003","status":"Отказ поставщика"}}}""").single()
        val display = orderListDisplay(order)
        assertEquals("Отказ поставщика", display.status)
        assertNull(display.partlyReady)
        assertNotNull(display.note)
    }

    @Test
    fun malformedOrEmptyArrayDoesNotCrash() {
        assertTrue(parse("[]").isEmpty())
        assertTrue(parse("""{"items":[]}""").isEmpty())
    }

    @Test
    fun ordersLimitParsedClampedAndHasDefault() {
        assertEquals(200, parseOrdersLimit(null))
        assertEquals(200, parseOrdersLimit(""))
        assertEquals(200, parseOrdersLimit("много"))
        assertEquals(50, parseOrdersLimit("10"))
        assertEquals(500, parseOrdersLimit("1000"))
        assertEquals(120, parseOrdersLimit(" 120 "))
        // Флаг формата с позициями включён по умолчанию и может быть выключен с сервера
        assertTrue(AppConfigData().flags["orders_format_p"] == true)
    }

    @Test
    fun imagesBatchParsedClampedAndHasDefault() {
        assertEquals(10, parseImagesBatch(null))
        assertEquals(10, parseImagesBatch(""))
        assertEquals(10, parseImagesBatch("много"))
        assertEquals(1, parseImagesBatch("0"))
        assertEquals(40, parseImagesBatch("100"))
        assertEquals(20, parseImagesBatch(" 20 "))
    }
}

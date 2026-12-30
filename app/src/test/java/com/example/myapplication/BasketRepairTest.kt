package com.example.myapplication

import com.example.myapplication.abcp.BasketItem
import com.example.myapplication.abcp.Offer
import com.example.myapplication.abcp.RepeatSource
import com.example.myapplication.abcp.QuantityLimitExceeded
import com.example.myapplication.abcp.basketItemQuantity
import com.example.myapplication.abcp.basketQuantity
import com.example.myapplication.abcp.basketQuantityFields
import com.example.myapplication.abcp.basketsToRebuild
import com.example.myapplication.abcp.cleanSupplierCode
import com.example.myapplication.abcp.ensureCanAdd
import com.example.myapplication.abcp.isParseError
import com.example.myapplication.abcp.maxOrderQuantity
import com.example.myapplication.abcp.offerMatchesItem
import com.example.myapplication.abcp.offerVisible
import com.example.myapplication.abcp.parseNoReturn
import com.example.myapplication.abcp.remainingStock
import com.example.myapplication.abcp.repeatLine
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BasketRepairTest {

    private fun item(number: String, basket: String? = null, qty: Int = 1, key: String = "k-$number", brand: String = "MANN") =
        BasketItem(brand, number, "", 100.0, qty, 24, 48, "s-$number", key, "", null, basketId = basket)

    @Test
    fun zeroSupplierCodeIsNeverSentToBasketAdd() {
        assertEquals("", cleanSupplierCode("0"))
        assertEquals("77", cleanSupplierCode(" 77 "))
        val fields = basketQuantityFields(mapOf("userlogin" to "a"), "MANN", "W712", "k", "0", 2, basketId = "9")
        assertFalse(fields.containsKey("positions[0][supplierCode]"))
        assertEquals("2", fields["positions[0][quantity]"])
        assertEquals("9", fields["basketId"])
        val valid = basketQuantityFields(emptyMap(), "MANN", "W712", "k", "77", 1)
        assertEquals("77", valid["positions[0][supplierCode]"])
    }

    @Test
    fun rebuildsOnlyBasketsWithDroppedItems() {
        val a1 = item("A1", "1")
        val a2 = item("A2", "1")
        val b1 = item("B1", "2")
        val plan = basketsToRebuild(listOf(a1, a2, b1), setOf(a2))
        // Вторая корзина не тронута: в ней нет удаляемых позиций
        assertEquals(setOf<String?>("1"), plan.keys)
        assertEquals(listOf(a1, a2), plan["1"])
        assertTrue(basketsToRebuild(listOf(a1, b1), emptySet()).isEmpty())
    }

    @Test
    fun rebuildsMainBasketWithoutId() {
        val a = item("A1")
        val b = item("B1")
        assertEquals(mapOf<String?, List<BasketItem>>(null to listOf(a, b)), basketsToRebuild(listOf(a, b), setOf(b)))
    }

    @Test
    fun countsPositionInBasket() {
        val a = item("OC-90", "1", qty = 2)
        // Тот же товар, записанный иначе (и с другим itemKey из нового поиска), — та же позиция
        val same = item("oc90", "1", qty = 3, key = "other-search-key", brand = "MANN-FILTER").copy(supplierCode = a.supplierCode)
        val otherBasket = a.copy(basketId = "2")
        val otherSupplier = a.copy(supplierCode = "zzz")
        assertEquals(0, basketQuantity(emptyList(), a))
        assertEquals(5, basketQuantity(listOf(a, same, otherBasket, otherSupplier), a))
        assertEquals(0, basketQuantity(listOf(otherBasket, otherSupplier), a))
    }

    @Test
    fun basketItemQuantityDoesNotMergeDifferentSuppliersWithEmptyCode() {
        val a = item("OC-90", "1", qty = 2).copy(supplierCode = "")
        val other = a.copy(itemKey = "different", quantity = 3)
        assertEquals(2, basketItemQuantity(listOf(a, other), a))
        // Та же строка/ключ без кода поставщика — та же позиция (нужно для проверки после удаления-добавления)
        val sameKey = a.copy(quantity = 3)
        assertEquals(5, basketItemQuantity(listOf(a, sameKey, other), a))
    }

    @Test
    fun noReturnParsesStringBooleanAndNumbers() {
        assertTrue(parseNoReturn("1"))
        assertTrue(parseNoReturn("true"))
        assertTrue(parseNoReturn("TRUE"))
        assertFalse(parseNoReturn("0"))
        assertFalse(parseNoReturn("false"))
        assertFalse(parseNoReturn(null))
    }

    @Test
    fun negativeAvailabilityOffersAreHidden() {
        val ok = Offer("MANN", "OC90", "OC90", "", 400.0, 2, 1, 0, 0, "s", "k", "", false)
        assertTrue(offerVisible(ok))
        assertTrue(offerVisible(ok.copy(availability = 0)))    // 0 — остаток неизвестен, показываем
        assertFalse(offerVisible(ok.copy(availability = -3)))   // отрицательный остаток — аномалия ABCP, скрываем
        assertFalse(offerVisible(ok.copy(price = 0.0)))
    }

    private fun offer(brand: String, number: String, price: Double, hours: Int = 48, packing: Int = 1, availability: Int = 0) =
        Offer(brand, number, number, "", price, availability, packing, hours, 0, "s", "k", "", false)

    @Test
    fun repeatComparesBrandsNormalized() {
        val src = RepeatSource("MANN-FILTER", "W 712/95", 1, 500.0)
        val line = repeatLine(src, listOf(offer("Mann", "W71295", 700.0), offer("Redskin", "W71295", 100.0)))
        assertEquals("Mann", line.offer?.brand)
        assertFalse(line.checkFailed)
    }

    @Test
    fun repeatPicksFastestThenCheapestAndRoundsToPacking() {
        val src = RepeatSource("MANN", "OC90", 3, 0.0)
        val line = repeatLine(src, listOf(offer("MANN", "OC90", 300.0, hours = 72), offer("MANN", "OC90", 400.0, hours = 0, packing = 2)))
        assertEquals(400.0, line.offer!!.price, 0.001)
        assertEquals(4, line.qty)
    }

    @Test
    fun repeatTellsNetworkFailureFromNoOffers() {
        val src = RepeatSource("MANN", "OC90", 2, 0.0)
        val empty = repeatLine(src, emptyList())
        assertNull(empty.offer)
        assertFalse(empty.checkFailed)
        val failed = repeatLine(src, null)
        assertNull(failed.offer)
        assertTrue(failed.checkFailed)
        assertEquals(2, failed.qty)
    }

    @Test
    fun orderLimitRespectsStockAndPacking() {
        val o = Offer("MANN", "OC90", "OC90", "", 400.0, 5, 2, 0, 0, "s", "k", "", false)
        assertEquals(4, maxOrderQuantity(o))
        assertEquals(4, remainingStock(o, 0))
        assertEquals(2, remainingStock(o, 2))
        assertEquals(0, remainingStock(o, 4))
        assertNull(maxOrderQuantity(o.copy(availability = 0)))
        assertNull(remainingStock(o.copy(availability = 0), 2))
        // Остаток меньше упаковки — поставщик всё равно продаёт минимум одну упаковку
        assertEquals(2, maxOrderQuantity(o.copy(availability = 1)))
    }

    @Test
    fun addToBasketChecksStockWithExistingQuantity() {
        val o = Offer("MANN", "OC90", "OC90", "", 400.0, 5, 2, 0, 0, "s", "k", "", false) // max 4
        ensureCanAdd(o, alreadyInCart = 2, quantity = 2)   // 2 уже + 2 новых = 4, можно
        val e = runCatching { ensureCanAdd(o, alreadyInCart = 2, quantity = 4) }.exceptionOrNull()
        assertTrue(e is QuantityLimitExceeded)
        assertTrue(e!!.message.orEmpty().contains("4"))
        // Остаток неизвестен (availability <= 0) — лимит не применяем, проверку сделает ABCP
        ensureCanAdd(o.copy(availability = 0), alreadyInCart = 10, quantity = 5)
    }

    @Test
    fun repeatCapsQtyByStock() {
        val src = RepeatSource("MANN", "OC90", 6, 0.0)
        val limited = offer("MANN", "OC90", 400.0, packing = 2, availability = 5)
        val line = repeatLine(src, listOf(limited))
        assertEquals(4, line.qty)
        assertTrue(line.capped)
        val enough = offer("MANN", "OC90", 400.0, packing = 2, availability = 10)
        val line2 = repeatLine(src, listOf(enough))
        assertEquals(6, line2.qty)
        assertFalse(line2.capped)
    }

    @Test
    fun offerMatchesBasketItemBySupplierNotItemKey() {
        val o = Offer("MANN", "OC90", "OC90", "", 400.0, 5, 1, 0, 0, "sup", "key", "", false)
        val b = item("OC90", key = "key").copy(supplierCode = "sup")
        assertTrue(offerMatchesItem(o, b))
        assertFalse(offerMatchesItem(o, b.copy(supplierCode = "other")))
        // Новый поиск даёт новый itemKey того же предложения — это та же позиция корзины
        assertTrue(offerMatchesItem(o.copy(itemKey = "other-search-key"), b))
        assertFalse(offerMatchesItem(o.copy(number = "OC91", numberFix = "OC91"), b))
        assertFalse(offerMatchesItem(o.copy(brand = "BOSCH"), b))
        // Пустой/нулевой supplierCode не склеивает разных поставщиков; без кода верим только точному itemKey
        assertFalse(offerMatchesItem(o.copy(supplierCode = "0"), b.copy(supplierCode = "", itemKey = "other")))
        assertTrue(offerMatchesItem(o.copy(supplierCode = ""), b.copy(supplierCode = "", itemKey = o.itemKey)))
    }

    @Test
    fun parseErrorIsNotNetworkError() {
        // Вместо объекта заказов пришёл массив — Gson падает на разборе
        val e = runCatching { Gson().fromJson("[]", OrdersResponseDto::class.java) }.exceptionOrNull()
        assertTrue(e != null && isParseError(e))
        assertFalse(isParseError(java.io.IOException("timeout")))
        assertFalse(isParseError(java.net.SocketTimeoutException()))
    }
}

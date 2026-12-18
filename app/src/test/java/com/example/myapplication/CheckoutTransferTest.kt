package com.example.myapplication

import com.example.myapplication.abcp.BasketItem
import com.example.myapplication.abcp.isCrossOfficePickup
import com.example.myapplication.abcp.readyDeliveryHours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Самовывоз из другого магазина: узнаём склад по подписи ABCP и добавляем сутки на перевозку. */
class CheckoutTransferTest {

    private fun item(deadline: Int, label: String?) = BasketItem(
        brand = "MANN", number = "OC90", description = "", price = 100.0, quantity = 1,
        deadlineHours = deadline, deadlineHoursMax = deadline, supplierCode = "",
        itemKey = "k", positionId = "p", errorMessage = null, originLabel = label
    )

    @Test
    fun storeRecognizedByAbcpLabel() {
        assertEquals("27993", storeForLabel("Хрусталева 111 (самовывоз)")?.abcpOfficeId)
        assertEquals("60602", storeForLabel("ПОР20 (самовывоз)")?.abcpOfficeId)
        assertEquals("27993", storeForLabel("Хрусталёва, 111")?.abcpOfficeId)
        assertNull(storeForLabel("Армтек"))
        assertNull(storeForLabel(null))
    }

    @Test
    fun crossOfficePickupAddsDay() {
        val khr = item(0, "Хрусталева 111 (самовывоз)")
        // Забрать хотят на ПОР, а деталь лежит на Хрусталёва
        assertTrue(isCrossOfficePickup(khr, "60602"))
        assertFalse(isCrossOfficePickup(khr, "27993"))
        assertEquals(24, readyDeliveryHours(listOf(khr), pickup = true, pickupOfficeId = "60602"))
        assertEquals(0, readyDeliveryHours(listOf(khr), pickup = true, pickupOfficeId = "27993"))
        // Доставка курьером — перевозка между офисами не при чём
        assertEquals(0, readyDeliveryHours(listOf(khr), pickup = false, pickupOfficeId = "60602"))
        // Если другая позиция и так едет 48 часов, лишние сутки не плюсуются к ней
        assertEquals(48, readyDeliveryHours(listOf(khr, item(48, "Армтек")), pickup = true, pickupOfficeId = "60602"))
        // Если деталь уже в выбранном офисе — срок прежний
        assertEquals(0, readyDeliveryHours(listOf(item(0, "ПОР20 (самовывоз)")), pickup = true, pickupOfficeId = "60602"))
    }
}

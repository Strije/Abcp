package com.example.myapplication

import com.example.myapplication.abcp.basketAddAddressAllowed
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** basket/options: «запрещать создание нового адреса доставки» приходит объектом или массивом. */
class BasketOptionsTest {
    private fun allowed(json: String) = basketAddAddressAllowed(JsonParser.parseString(json))

    @Test
    fun parsesDisallowFlag() {
        // Непонятный/пустой ответ — новый адрес разрешён
        assertEquals(true, allowed("{}"))
        assertEquals(true, allowed("""{"options":{"other":"1"}}"""))

        // Объект: значение "1"/true запрещает
        assertEquals(false, allowed("""{"options":{"disallow_new_shipment_address":"1"}}"""))
        assertEquals(false, allowed("""{"options":{"disallow_new_shipment_address":true}}"""))
        assertEquals(true, allowed("""{"options":{"disallow_new_shipment_address":"0"}}"""))

        // Массив объектов: имя + значение
        assertEquals(false, allowed("""{"options":[{"name":"disallow_new_shipment_address","value":"1"}]}"""))
        assertEquals(true, allowed("""{"options":[{"name":"disallow_new_shipment_address","value":"0"}]}"""))
        assertEquals(true, allowed("""{"options":[{"name":"self_shipment","value":"1"}]}"""))
    }
}

package com.example.myapplication

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** ABCP присылает noReturn в позициях заказа строкой «1»/«true» или булевым — оба вида должны читаться. */
class OrderNoReturnTest {
    private val gson = Gson()

    @Test
    fun noReturnIsParsed() {
        val asString = gson.fromJson("""{"brand":"Bosch","number":"123","noReturn":"1"}""", OrderPositionDto::class.java)
        assertEquals("1", asString.noReturn)

        val asBool = gson.fromJson("""{"noReturn":true}""", OrderPositionDto::class.java)
        assertEquals("true", asBool.noReturn)

        val absent = gson.fromJson("""{"brand":"Bosch"}""", OrderPositionDto::class.java)
        assertNull(absent.noReturn)
    }
}

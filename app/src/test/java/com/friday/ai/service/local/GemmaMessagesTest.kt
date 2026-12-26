package com.friday.ai.service.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GemmaMessagesTest {

    /** Like the library's own: a number, but none of Java's. */
    private class TheirNumber(private val written: String) : Number() {
        override fun toByte() = toLong().toByte()
        override fun toShort() = toLong().toShort()
        override fun toInt() = toLong().toInt()
        override fun toLong() = toDouble().toLong()
        override fun toFloat() = toDouble().toFloat()
        override fun toDouble() = written.toDouble()
        override fun toString() = written
    }

    @Test
    fun `numbers of the library's own class survive`() {
        val json = GemmaMessages.json(mapOf("hour" to TheirNumber("7"), "minute" to TheirNumber("30.0"), "x" to 0.5))
        assertEquals(7L, json.getLong("hour"))
        assertEquals("30", json.get("minute").toString())
        assertEquals(0.5, json.getDouble("x"), 0.0)
    }

    @Test
    fun `words, nothing and lists go through as they are`() {
        val json = GemmaMessages.json(mapOf("state" to "on", "from" to null, "days" to listOf(TheirNumber("1"), "два")))
        assertEquals("on", json.getString("state"))
        assertTrue(json.isNull("from"))
        assertEquals("""[1,"два"]""", json.getJSONArray("days").toString())
    }
}

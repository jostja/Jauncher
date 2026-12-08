package app.olauncher.helper

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactNumberMatchTest {
    // Stored as "+49 176 1234567", kept as digits only
    private val contact = Contact(1, "key", "Anna", starred = false, numberDigits = listOf("491761234567"))

    @Test
    fun `digits anywhere in the number match`() {
        assertTrue(contact.matchesNumber("4567"))
        assertTrue(contact.matchesNumber("+49 176"))
    }

    @Test
    fun `national form with a leading 0 finds the international number`() {
        assertTrue(contact.matchesNumber("0176 123"))
    }

    @Test
    fun `without the 0 the rest must follow the country code`() {
        // "0234" -> "234" sits inside the number, not right after the country code
        assertFalse(contact.matchesNumber("0234"))
    }

    @Test
    fun `fewer than three digits or letters are not a number search`() {
        assertFalse(contact.matchesNumber("17"))
        assertFalse(contact.matchesNumber("176a"))
    }
}

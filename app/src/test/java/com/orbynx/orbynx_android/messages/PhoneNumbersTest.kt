package com.orbynx.orbynx_android.messages

import com.orbynx.orbynx_android.communication.Contact
import com.orbynx.orbynx_android.communication.SendTextRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {
    @Test fun theSameNumberHasTheSameKey() {
        for (number in listOf("+91 98765 43210", "098765 43210", "9876543210", "0091-98765-43210")) {
            assertEquals(number, PhoneNumbers.key("+919876543210"), PhoneNumbers.key(number))
        }
        assertNotEquals(PhoneNumbers.key("9876543210"), PhoneNumbers.key("9876543211"))
        assertEquals("a bank", PhoneNumbers.key("AD-MYBANK"), PhoneNumbers.key("ad-mybank "))
        assertNotEquals("the digits of a name are not a number", PhoneNumbers.key("59001"), PhoneNumbers.key("AX-59001"))
    }

    @Test fun onlyNumbersCanBeWrittenTo() {
        for (number in listOf("+1 (555) 010-0100", "59001", "112")) assertTrue(number, PhoneNumbers.canBeSentTo(number))
        for (number in listOf("", "AD-MYBANK", "12", "maya@example.com", "*123#", "Unknown")) assertFalse(number, PhoneNumbers.canBeSentTo(number))
    }

    @Test fun findsNumbersAsPeopleTypeThem() {
        assertTrue(PhoneNumbers.matches("+919876543210", "98765 43"))
        assertTrue(PhoneNumbers.matches("AD-MYBANK", "mybank"))
        assertFalse(PhoneNumbers.matches("+919876543210", "43211"))
        assertFalse("a text with digits is not a number", PhoneNumbers.matches("+919876543210", "gate 432"))
    }

    @Test fun findsTheNameForANumber() {
        val names = ContactNames(listOf(Contact("Maya", "098765 43210"), Contact("Ana", "+44 98765 43210"), Contact("Info", "121")))
        assertEquals("Maya", names.name("098765 43210"))
        assertEquals("the whole number counts more than its end", "Ana", names.name("+449876543210"))
        assertEquals("Info", names.name("121"))
        assertNull(names.name("5550100"))
    }

    @Test fun checksWhatAMacWantsToSend() {
        val request = SendTextRequest(1, "+15550100", "Hi")
        assertTrue(request.isValid)
        assertTrue(request.copy(text = "😀".repeat(1_600)).isValid)
        for (text in listOf("", " \n", "a".repeat(1_601))) assertFalse(request.copy(text = text).isValid)
        for (to in listOf("+", "12", "1+2345", "+1 555 0100", "١٢٣٤")) assertFalse(to, request.copy(to = to).isValid)
    }
}

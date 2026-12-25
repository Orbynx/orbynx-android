package com.orbynx.orbynx_android.messages

import com.orbynx.orbynx_android.communication.Contact

/** Compares phone numbers, which are written in many ways: `+91 98765 43210` and `098765 43210` are the same. */
internal object PhoneNumbers {
    /**
     * The same for the same number, however it is written. A sender with a name
     * instead of a number, such as a bank, is only the same if the name is.
     */
    fun key(number: String): String {
        val digits = digits(number)
        // The end is the same with and without the country. Short numbers have none.
        return if (number.any(Char::isLetter) || digits.isEmpty()) number.trim().uppercase() else digits.takeLast(SIGNIFICANT_DIGITS)
    }

    /** Whether a text can be sent to it. */
    fun canBeSentTo(number: String): Boolean =
        number.all { it in '0'..'9' || it in "+-‑–().,/" || it.isWhitespace() } && digits(number).length in 3..20

    /** Whether a person who types [query] means [number]. */
    fun matches(number: String, query: String): Boolean {
        if (number.contains(query, ignoreCase = true)) return true
        val digits = digits(query)
        return canBeSentTo(query) && digits(number).contains(digits)
    }

    private fun digits(number: String) = number.filter { it in '0'..'9' }

    private const val SIGNIFICANT_DIGITS = 9
}

/** Finds the name for a number. */
internal class ContactNames(contacts: List<Contact>) {
    private val byNumber = contacts.associate { it.number.filterNot(Char::isWhitespace) to it.name }
    private val byKey = contacts.associate { PhoneNumbers.key(it.number) to it.name }

    fun name(number: String): String? = byNumber[number.filterNot(Char::isWhitespace)] ?: byKey[PhoneNumbers.key(number)]
}

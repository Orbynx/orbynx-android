package com.orbynx.orbynx_android.clipboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CopySignsTest {
    private val english = CopySigns("Copy", "Cut", listOf("Text copied"))

    @Test fun buttonsAndMessagesAreRecognized() {
        for (text in listOf("Copy", "COPY", "Copy link", "Cut", " cut ", "Copied to clipboard", "Link copied", "Text copied")) {
            assertTrue(text, english.isCopy(listOf(text)))
        }
        assertTrue("the icon has a description only", english.isCopy(listOf(null, "Copy")))
    }

    @Test fun everythingElseIsNot() {
        assertFalse(english.isCopy(emptyList()))
        assertFalse(english.isCopy(listOf(null, "", "Paste", "Send", "Shortcuts", "Orbynx pasted from your clipboard")))
        assertFalse("a message that was tapped", english.isCopy(listOf("Can you send me a copy of the contract before we meet tomorrow? I need to read it first.")))
    }

    @Test fun itKnowsThePhonesLanguage() {
        val german = CopySigns("Kopieren", "Ausschneiden", listOf("Text kopiert"))
        assertTrue(german.isCopy(listOf("Link kopieren")) && german.isCopy(listOf("Text kopiert")) && german.isCopy(listOf("Ausschneiden")))
        assertTrue(CopySigns("复制", "剪切").isCopy(listOf("复制链接")))
    }

    /** Otherwise every tap would be one. */
    @Test fun aMissingWordMatchesNothing() = assertFalse(CopySigns("", "", listOf("")).isCopy(listOf("Send", "")))
}

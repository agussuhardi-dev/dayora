package dev.agussuhardi.dayora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AndroidSignInCodeTest {
    private val challenge = "example_challenge-0123456789ABCDEFG"

    @Test fun usesTheHttpsOriginFromTheCode() {
        val code = AndroidSignInCode.parse("https://example.org:8443/android-sign-in#$challenge")
        assertEquals("https://example.org:8443", code.origin)
        assertEquals(challenge, code.challenge)
    }

    @Test fun rejectsOtherLinksAndMalformedCodes() {
        listOf(
            null,
            "http://example.org/android-sign-in#$challenge",
            "https://person@example.org/android-sign-in#$challenge",
            "https://example.org/android-sign-in?token=$challenge",
            "https://example.org/other#$challenge",
            "https://example.org/android-sign-in#short",
        ).forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { AndroidSignInCode.parse(value) }
        }
    }
}

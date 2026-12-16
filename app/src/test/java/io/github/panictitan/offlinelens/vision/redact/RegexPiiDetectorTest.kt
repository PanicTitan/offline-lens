package io.github.panictitan.offlinelens.vision.redact

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegexPiiDetectorTest {

    @Test
    fun `detects common structured PII accurately`() {
        assertEquals("EMAIL", RegexPiiDetector.classifyLine("Contact: jane.doe@company.com"))
        assertEquals("PHONE", RegexPiiDetector.classifyLine("WhatsApp: +55 (11) 98765-4321"))
        assertEquals("SSN", RegexPiiDetector.classifyLine("SSN 123-45-6789"))
        assertEquals("IP", RegexPiiDetector.classifyLine("Gateway 192.168.1.42"))
        assertEquals("SECRET", RegexPiiDetector.classifyLine("Authorization: Bearer abcdef1234567890"))
        assertEquals("SECRET", RegexPiiDetector.classifyLine("senha: minhaSenhaSuperSecreta"))
        assertEquals(
            "PRIVATE_URL",
            RegexPiiDetector.classifyLine("https://api.example.com/dl?token=secret12345")
        )
    }

    @Test
    fun `validates Luhn checksum on payment cards and rejects random digits`() {
        // Standard test Visa number passing Luhn check
        assertTrue(RegexPiiDetector.passesLuhnCheck("4532015112830366"))
        assertEquals("CARD", RegexPiiDetector.classifyLine("Card: 4532 0151 1283 0366"))

        // Last digit altered fails Luhn check
        assertFalse(RegexPiiDetector.passesLuhnCheck("4532015112830367"))
        assertNull(RegexPiiDetector.classifyLine("Order Ref: 4532 0151 1283 0367"))
    }

    @Test
    fun `validates Brazilian CPF check digits and rejects invalid numbers`() {
        // Mathematically valid test CPF (52998224725)
        assertTrue(RegexPiiDetector.isValidBrazilianCpf("52998224725"))
        assertEquals("TAX_ID", RegexPiiDetector.classifyLine("CPF: 529.982.247-25"))

        // Invalid check digits and repeated digits must be rejected
        assertFalse(RegexPiiDetector.isValidBrazilianCpf("52998224720"))
        assertFalse(RegexPiiDetector.isValidBrazilianCpf("11111111111"))
        assertNull(RegexPiiDetector.classifyLine("Ref: 111.111.111-11"))
    }

    @Test
    fun `ignores ordinary non-sensitive text and plain dates`() {
        assertNull(RegexPiiDetector.classifyLine("Hello World"))
        assertNull(RegexPiiDetector.classifyLine("Published on 2026-11-28"))
        assertNull(RegexPiiDetector.classifyLine("Menu Item: Espresso Double Shot"))
        assertNull(RegexPiiDetector.classifyLine("https://developer.android.com/jetpack"))
    }
}

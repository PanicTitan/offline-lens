package io.github.panictitan.offlinelens.vision.redact

import io.github.panictitan.offlinelens.domain.model.DetectedTextLine

/**
 * Instant, zero-download offline regex PII detector for Privacy Redact mode.
 * Flags clear structured sensitive data (emails, phone numbers, Luhn-verified payment cards,
 * Brazilian CPF/CNPJ, US SSN, IP addresses, API keys/tokens, credentials, and private auth URLs)
 * in under a few milliseconds on every Android device.
 */
object RegexPiiDetector {

    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,12}""")

    private val PHONE_REGEX = Regex(
        """(?<!\d)(?:\+\d{1,3}[\s.\-]?)?(?:\(?\d{2,4}\)?[\s.\-]?)?\d{3,5}[\s.\-]\d{4}(?!\d)"""
    )

    private val CARD_CANDIDATE_REGEX = Regex("""(?<!\d)(?:\d[\s\-]?){13,19}(?!\d)""")

    private val CPF_FORMATTED_REGEX = Regex("""(?<!\d)\d{3}\.\d{3}\.\d{3}-\d{2}(?!\d)""")
    private val CNPJ_FORMATTED_REGEX = Regex("""(?<!\d)\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2}(?!\d)""")
    private val SSN_REGEX = Regex("""(?<!\d)(?!000|666|9\d\d)\d{3}-(?!00)\d{2}-(?!0000)\d{4}(?!\d)""")

    private val IPV4_REGEX = Regex(
        """(?<!\d)(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)(?!\d)"""
    )

    private val SECRET_KEY_REGEX = Regex(
        """(?i)(?:\b(?:sk|pk|api|tok|ghp|gho|xoxb|xoxp|AIza)[_\-][A-Za-z0-9_\-]{12,}\b|\bBearer\s+[A-Za-z0-9\-._~+/]+=*\b|\beyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{6,}\b|\b(?:password|passwd|pwd|senha|pin|passcode|otp|cvv|cvc|secret|token|chave)\s*[:=#]\s*\S{3,})"""
    )

    private val PRIVATE_AUTH_URL_REGEX = Regex(
        """(?i)https?://\S+[?&](?:token|key|api_key|apikey|auth|session|sid|secret|code|signature)=[^\s&]+"""
    )

    private val DATE_GUARD = Regex("""^\d{2,4}[-./]\d{1,2}[-./]\d{2,4}$""")

    /**
     * Returns a map of `trackingId -> reasonTag` for every OCR line containing structured PII.
     */
    fun detectSensitiveLines(lines: List<DetectedTextLine>): Map<Int, String> {
        val flagged = linkedMapOf<Int, String>()
        for (line in lines) {
            val reason = classifyLine(line.text)
            if (reason != null) {
                flagged[line.trackingId] = reason
            }
        }
        return flagged
    }

    fun classifyLine(rawText: String): String? {
        val text = rawText.trim()
        if (text.length < 4) return null

        if (EMAIL_REGEX.containsMatchIn(text)) return "EMAIL"
        if (PRIVATE_AUTH_URL_REGEX.containsMatchIn(text)) return "PRIVATE_URL"
        if (SECRET_KEY_REGEX.containsMatchIn(text)) return "SECRET"
        if (SSN_REGEX.containsMatchIn(text)) return "SSN"

        // Brazilian CPF (with strict check-digit validation to eliminate false positives)
        CPF_FORMATTED_REGEX.findAll(text).forEach { match ->
            val digits = match.value.filter { it.isDigit() }
            if (isValidBrazilianCpf(digits)) return "TAX_ID"
        }

        if (CNPJ_FORMATTED_REGEX.containsMatchIn(text)) return "TAX_ID"

        // Payment cards (Luhn checksum verified); track non-Luhn long digit runs to avoid phone false positives
        val longNumericRanges = mutableListOf<IntRange>()
        CARD_CANDIDATE_REGEX.findAll(text).forEach { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19) {
                if (passesLuhnCheck(digits)) {
                    return "CARD"
                }
                longNumericRanges.add(match.range)
            }
        }

        if (IPV4_REGEX.containsMatchIn(text)) return "IP"

        // Phone numbers (excluding date strings and long non-Luhn order/reference codes)
        PHONE_REGEX.findAll(text).forEach { match ->
            val candidate = match.value.trim()
            val hasExplicitPhoneFormatting = candidate.startsWith("+") || candidate.contains("(")
            val overlapsLongRef = !hasExplicitPhoneFormatting && longNumericRanges.any { r ->
                match.range.first <= r.last && match.range.last >= r.first
            }
            if (!overlapsLongRef && !DATE_GUARD.matches(candidate)) {
                val digits = candidate.filter { it.isDigit() }
                if (digits.length in 8..15) return "PHONE"
            }
        }

        return null
    }

    fun passesLuhnCheck(digits: String): Boolean {
        if (digits.length < 13 || digits.any { !it.isDigit() }) return false
        if (digits.all { it == digits[0] }) return false
        var sum = 0
        var doubleNext = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i] - '0'
            if (doubleNext) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleNext = !doubleNext
        }
        return sum % 10 == 0
    }

    fun isValidBrazilianCpf(digits: String): Boolean {
        if (digits.length != 11 || digits.any { !it.isDigit() }) return false
        if (digits.all { it == digits[0] }) return false

        var sum1 = 0
        for (i in 0 until 9) {
            sum1 += (digits[i] - '0') * (10 - i)
        }
        val check1 = ((sum1 * 10) % 11).let { if (it == 10) 0 else it }
        if (check1 != (digits[9] - '0')) return false

        var sum2 = 0
        for (i in 0 until 10) {
            sum2 += (digits[i] - '0') * (11 - i)
        }
        val check2 = ((sum2 * 10) % 11).let { if (it == 10) 0 else it }
        return check2 == (digits[10] - '0')
    }
}

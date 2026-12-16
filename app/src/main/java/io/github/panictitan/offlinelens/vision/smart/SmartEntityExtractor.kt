package io.github.panictitan.offlinelens.vision.smart

import android.graphics.RectF
import io.github.panictitan.offlinelens.domain.model.DetectedQrCode
import io.github.panictitan.offlinelens.domain.model.DetectedTextLine
import io.github.panictitan.offlinelens.domain.model.QrContentType
import io.github.panictitan.offlinelens.domain.model.SmartActionCluster
import io.github.panictitan.offlinelens.domain.model.SmartActionItem
import io.github.panictitan.offlinelens.domain.model.SmartActionType
import java.util.Locale

/**
 * Extracts actionable entities (Wi-Fi credentials, URLs, phone numbers, emails, physical addresses,
 * and dates) from OCR lines and QR codes, deduplicating by normalized value and grouping into at
 * most [MAX_CLUSTERS] clean per-type clusters.
 *
 * Includes OCR-resilient URL repair (spacing/slash glitches around schemes and TLDs) and strict
 * phone false-positive guards (rejecting payment cards, SSNs, CPFs/CNPJs, IPv4 addresses, and
 * labeled non-phone identifiers).
 */
object SmartEntityExtractor {

    const val MAX_CLUSTERS = 5

    private val KNOWN_TLDS = setOf(
        "com", "org", "net", "edu", "gov", "mil", "int",
        "io", "app", "dev", "me", "co", "ai", "gg", "tv", "cc", "to", "ly", "sh",
        "xyz", "info", "biz", "tech", "cloud", "site", "online", "store", "shop",
        "blog", "news", "page", "link", "live", "pro", "studio", "design", "digital",
        "us", "uk", "ca", "au", "nz", "de", "fr", "es", "it", "nl", "be", "ch", "at",
        "se", "no", "dk", "fi", "pl", "pt", "br", "mx", "ar", "cl", "pe",
        "jp", "kr", "cn", "tw", "hk", "sg", "in", "id", "za", "ru", "ua", "eu"
    )

    private val KNOWN_TLDS_ALT = KNOWN_TLDS.sortedByDescending { it.length }.joinToString("|")

    private val FILE_EXTENSION_REJECTS = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "ico", "heic",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "md",
        "zip", "rar", "tar", "gz", "7z", "apk", "aab", "exe", "dmg",
        "tflite", "litertlm", "task", "onnx", "bin", "model",
        "json", "xml", "yaml", "yml", "toml", "ini", "env",
        "kt", "kts", "java", "cpp", "hpp", "py", "js", "ts", "tsx", "css", "html",
        "mp3", "wav", "ogg", "mp4", "mkv", "mov", "avi"
    )

    private val EMAIL_REGEX = Regex(
        """[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,12}"""
    )

    // Matches scheme URLs, www. URLs, and bare known-TLD domains without a faulty trailing \b
    // (URLs often end in '/', '?', '=', or clipped characters that fail \b).
    private val URL_REGEX = Regex(
        """(?i)(?:(?<![A-Za-z0-9])https?://[^\s<>()\[\]"'{}|\\^`]+|(?<![A-Za-z0-9@._\-/])www\.[a-z0-9\-]+(?:\.[a-z0-9\-]+)+(?::\d{2,5})?(?:[/\?#][^\s<>()\[\]"'{}|\\^`]*)?|(?<![A-Za-z0-9@._\-/])(?:[a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?\.)+(?:$KNOWN_TLDS_ALT)(?::\d{2,5})?(?=[/\?#\s,;:!)\]"']|$)(?:[/\?#][^\s<>()\[\]"'{}|\\^`]*)?)"""
    )

    // OCR repair regexes for scheme/host spacing splits commonly produced by camera OCR
    private val OCR_BROKEN_SCHEME_REGEX = Regex("""(?i)\b(https?)\s*[:;]\s*/\s*/\s*""")
    private val OCR_SINGLE_SLASH_SCHEME_REGEX = Regex("""(?i)\b(https?):/(?!/)""")
    private val OCR_BROKEN_WWW_REGEX = Regex("""(?i)\b(www)\s*\.\s*(?=[a-z0-9])""")
    private val OCR_SPACE_BEFORE_DOT_IN_URL = Regex(
        """(?i)(https?://[^\s<>()\[\]"']*?[a-z0-9])\s+(\.[a-z0-9\-]{2,24}(?:[/\?#][^\s<>()\[\]"']*)?)"""
    )
    private val OCR_SPACE_AFTER_DOT_BEFORE_TLD = Regex(
        """(?i)(https?://[^\s<>()\[\]"']*?[a-z0-9]\.)\s+((?:$KNOWN_TLDS_ALT)(?=$|[/\?#\s.,;:!)\]]))"""
    )
    private val OCR_COMMA_BEFORE_TLD_IN_URL = Regex(
        """(?i)(https?://[^\s<>()\[\]"']*?[a-z0-9]),((?:$KNOWN_TLDS_ALT)(?=$|[/\?#\s.,;:!)\]]))"""
    )
    private val OCR_MISSING_DOT_BEFORE_TLD = Regex(
        """(?i)(https?://[a-z0-9\-]+(?:\.[a-z0-9\-]+)*)\s+((?:$KNOWN_TLDS_ALT)(?=$|[/\?#\s.,;:!)\]])(?:[/\?#][^\s<>()\[\]"']*)?)"""
    )
    private val OCR_SPACE_BEFORE_URL_PATH = Regex(
        """(?i)(https?://[a-z0-9\-]+(?:\.[a-z0-9\-]+)+\.(?:$KNOWN_TLDS_ALT))\s+([/\?][^\s<>()\[\]"']*)"""
    )
    private val OCR_BROKEN_EMAIL_AT = Regex("""([A-Za-z0-9._%+\-]+)\s*@\s*([A-Za-z0-9.\-]+\.[A-Za-z]{2,12})""")
    private val OCR_BROKEN_EMAIL_TLD_SPACE = Regex("""([A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+)\s+(\.[A-Za-z]{2,12})""")

    private val PHONE_REGEX = Regex(
        """(?<!\d)(?:\+\d{1,3}[\s.\-]?)?(?:\(?\d{2,4}\)?[\s.\-]?)?\d{3,5}[\s.\-]\d{4}(?!\d)"""
    )

    private val ISO_DATE_REGEX = Regex(
        """\b(?:19|20)\d{2}[-/](?:0?[1-9]|1[0-2])[-/](?:0?[1-9]|[12]\d|3[01])\b"""
    )

    private val SLASH_DATE_REGEX = Regex(
        """\b(?:0?[1-9]|[12]\d|3[01])[/.\-](?:0?[1-9]|1[0-2])[/.\-](?:19|20)\d{2}\b"""
    )

    private val NAMED_DATE_EN_REGEX = Regex(
        """(?i)\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\.?\s+\d{1,2}(?:st|nd|rd|th)?(?:,?\s+(?:19|20)\d{2})?\b"""
    )

    private val NAMED_DATE_PT_REGEX = Regex(
        """(?i)\b\d{1,2}\s+de\s+(?:janeiro|fevereiro|março|marco|abril|maio|junho|julho|agosto|setembro|outubro|novembro|dezembro)(?:\s+de\s+(?:19|20)\d{2})?\b"""
    )

    private val ADDRESS_REGEX = Regex(
        """(?i)(?:\b\d{1,5}\s+[A-Za-zÀ-ÿ0-9.\-'\s]{2,36}\s(?:st|street|ave|avenue|rd|road|blvd|boulevard|dr|drive|ln|lane|way|ct|court|pl|place|pkwy|parkway|terrace|ter|circle|cir|trail|trl|square|sq|highway|hwy|loop|crescent|cres)\b\.?|\b(?:rua|r\.|av\.|avenida|alameda|al\.|travessa|praça|praca|estrada|rodovia)\s+[A-Za-zÀ-ÿ0-9.\-'\s]{2,40}(?:,?\s*(?:n[º°]?\.?\s*)?\d{1,5})?)"""
    )

    private val DATE_LIKE_PHONE_GUARD = Regex("""^\d{2,4}[-./]\d{1,2}[-./]\d{2,4}$""")
    private val IPV4_GUARD = Regex("""^(?:\d{1,3}\.){3}\d{1,3}$""")
    private val SSN_GUARD = Regex("""^\d{3}-\d{2}-\d{4}$""")
    private val CPF_GUARD = Regex("""^\d{3}\.\d{3}\.\d{3}[-\s.]?\d{1,2}$""")
    private val CNPJ_GUARD = Regex("""^\d{2}\.\d{3}\.\d{3}/\d{4}-\d{2}$""")
    private val CARD_GROUPED_GUARD = Regex("""^(?:\d{4}[\s\-]){2,4}\d{3,4}$|^\d{4}[\s\-]\d{6}[\s\-]\d{5}$""")
    private val HOST_LABEL_REGEX = Regex("""^[a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?$""")

    private val NON_PHONE_LABEL_REGEX = Regex(
        """(?i)\b(?:card|cart[aã]o|credit|cr[eé]dito|debit|d[eé]bito|visa|mastercard|amex|cpf|cnpj|ssn|social\s*security|tax|rg|passport|passaporte|iban|swift|bic|routing|ag[eê]ncia|account|conta|ip|ipv4|gateway|subnet|mask|dns|token|bearer|secret|key|order|pedido|invoice|fatura|tracking|rastreio|serial|imei|mac|cvv|cvc|pin|reference|ref)\b"""
    )
    private val EXPLICIT_PHONE_LABEL_REGEX = Regex(
        """(?i)\b(?:phone|telefone|tel|fone|cel|celular|mobile|mob|call|ligue|whatsapp|zap|fax|contato|contact)\b"""
    )

    private val TYPE_PRIORITY = listOf(
        SmartActionType.WIFI,
        SmartActionType.URL,
        SmartActionType.PHONE,
        SmartActionType.EMAIL,
        SmartActionType.ADDRESS,
        SmartActionType.DATE
    )

    fun extractClusters(
        lines: List<DetectedTextLine>,
        qrCodes: List<DetectedQrCode>
    ): List<SmartActionCluster> {
        val grouped = linkedMapOf<SmartActionType, MutableList<SmartActionItem>>()
        val seenKeys = hashSetOf<String>()

        fun addItem(
            type: SmartActionType,
            displayValue: String,
            actionValue: String,
            sourceRect: RectF,
            secondaryLabel: String? = null
        ) {
            val cleanDisplay = displayValue.trim()
            val cleanAction = actionValue.trim()
            if (cleanDisplay.isBlank() || cleanAction.isBlank()) return
            val normKey = "${type.name}:${normalizeKey(type, cleanAction)}"
            if (!seenKeys.add(normKey)) return
            val bucket = grouped.getOrPut(type) { mutableListOf() }
            bucket.add(
                SmartActionItem(
                    id = normKey,
                    type = type,
                    displayValue = cleanDisplay,
                    actionValue = cleanAction,
                    secondaryLabel = secondaryLabel,
                    sourceRect = RectF(sourceRect)
                )
            )
        }

        // 1. Extract structured entities from detected QR codes first (highest confidence)
        for (qr in qrCodes) {
            val raw = qr.rawValue.trim()
            when (qr.contentType) {
                QrContentType.WIFI -> {
                    val parsed = parseWifiPayload(raw)
                    if (parsed != null) {
                        val subtitle = buildString {
                            if (parsed.security.isNotBlank()) append(parsed.security)
                            if (parsed.password.isNotBlank()) {
                                if (isNotEmpty()) append(" • ")
                                append(parsed.password)
                            }
                        }.ifBlank { null }
                        addItem(
                            type = SmartActionType.WIFI,
                            displayValue = parsed.ssid,
                            actionValue = parsed.password.ifBlank { parsed.ssid },
                            sourceRect = qr.boundingBox,
                            secondaryLabel = subtitle
                        )
                    } else {
                        addItem(
                            type = SmartActionType.WIFI,
                            displayValue = qr.displayValue,
                            actionValue = raw,
                            sourceRect = qr.boundingBox
                        )
                    }
                }
                QrContentType.URL -> {
                    val url = normalizeUrl(raw)
                    addItem(
                        type = SmartActionType.URL,
                        displayValue = stripUrlScheme(url),
                        actionValue = url,
                        sourceRect = qr.boundingBox
                    )
                }
                QrContentType.EMAIL -> {
                    val email = raw.removePrefix("mailto:").removePrefix("MAILTO:").substringBefore("?").trim()
                    addItem(
                        type = SmartActionType.EMAIL,
                        displayValue = email,
                        actionValue = email,
                        sourceRect = qr.boundingBox
                    )
                }
                QrContentType.PHONE -> {
                    val phone = raw.removePrefix("tel:").removePrefix("TEL:").trim()
                    addItem(
                        type = SmartActionType.PHONE,
                        displayValue = phone,
                        actionValue = sanitizeDialNumber(phone),
                        sourceRect = qr.boundingBox
                    )
                }
                QrContentType.TEXT -> {
                    if (raw.startsWith("WIFI:", ignoreCase = true)) {
                        parseWifiPayload(raw)?.let { parsed ->
                            addItem(
                                type = SmartActionType.WIFI,
                                displayValue = parsed.ssid,
                                actionValue = parsed.password.ifBlank { parsed.ssid },
                                sourceRect = qr.boundingBox,
                                secondaryLabel = parsed.security.ifBlank { null }
                            )
                        }
                    }
                }
            }
        }

        // 2. Extract entities from OCR text lines
        for (line in lines) {
            val text = line.text.trim()
            if (text.length < 4) continue

            val repairedText = repairOcrWebTokens(text)

            // Emails first so email domains are not also captured as URLs
            val emailRanges = mutableListOf<IntRange>()
            EMAIL_REGEX.findAll(repairedText).forEach { match ->
                val email = match.value.trimEnd('.', ',', ';', ')', ']', '}')
                if (email.contains('@')) {
                    emailRanges.add(match.range)
                    addItem(
                        type = SmartActionType.EMAIL,
                        displayValue = email,
                        actionValue = email,
                        sourceRect = line.boundingBox
                    )
                }
            }

            // URLs (excluding substrings that overlap an extracted email, with host validation)
            val urlRanges = mutableListOf<IntRange>()
            URL_REGEX.findAll(repairedText).forEach { match ->
                val overlapsEmail = emailRanges.any { er ->
                    match.range.first <= er.last && match.range.last >= er.first
                }
                if (!overlapsEmail) {
                    val rawUrl = trimTrailingUrlPunctuation(match.value)
                    if (rawUrl.length >= 4 && !rawUrl.contains('@')) {
                        val hasExplicitScheme = rawUrl.startsWith("http://", ignoreCase = true) ||
                            rawUrl.startsWith("https://", ignoreCase = true)
                        val normalized = normalizeUrl(rawUrl)
                        if (isValidWebUrl(normalized, hasExplicitScheme)) {
                            urlRanges.add(match.range)
                            addItem(
                                type = SmartActionType.URL,
                                displayValue = stripUrlScheme(normalized),
                                actionValue = normalized,
                                sourceRect = line.boundingBox
                            )
                        }
                    }
                }
            }

            // Phone numbers (8 to 15 digits, excluding cards, SSNs, CPFs/CNPJs, IPv4, dates, and URLs)
            PHONE_REGEX.findAll(text).forEach { match ->
                val overlapsWebEntity = emailRanges.any { r ->
                    match.range.first <= r.last && match.range.last >= r.first
                } || urlRanges.any { r ->
                    match.range.first <= r.last && match.range.last >= r.first
                }
                if (overlapsWebEntity) return@forEach

                val rawPhone = match.value.trim()
                val fullNumericSpan = extractSurroundingNumericSpan(text, match.range)
                if (isDisqualifiedPhoneCandidate(text, match.range, rawPhone, fullNumericSpan)) {
                    return@forEach
                }

                val digits = rawPhone.filter { it.isDigit() }
                if (digits.length in 8..15) {
                    addItem(
                        type = SmartActionType.PHONE,
                        displayValue = rawPhone,
                        actionValue = sanitizeDialNumber(rawPhone),
                        sourceRect = line.boundingBox
                    )
                }
            }

            // Physical street addresses
            ADDRESS_REGEX.find(text)?.let { match ->
                val addr = match.value.trim().trimEnd(',', ';')
                if (addr.length >= 8) {
                    addItem(
                        type = SmartActionType.ADDRESS,
                        displayValue = addr,
                        actionValue = addr,
                        sourceRect = line.boundingBox
                    )
                }
            }

            // Calendar dates
            val dateMatch = ISO_DATE_REGEX.find(text)
                ?: SLASH_DATE_REGEX.find(text)
                ?: NAMED_DATE_EN_REGEX.find(text)
                ?: NAMED_DATE_PT_REGEX.find(text)
            if (dateMatch != null) {
                val dateText = dateMatch.value.trim()
                addItem(
                    type = SmartActionType.DATE,
                    displayValue = dateText,
                    actionValue = dateText,
                    sourceRect = line.boundingBox
                )
            }
        }

        // Assemble priority-ordered clusters capped at MAX_CLUSTERS
        val clusters = mutableListOf<SmartActionCluster>()
        for (type in TYPE_PRIORITY) {
            val items = grouped[type] ?: continue
            if (items.isEmpty()) continue
            val anchor = RectF(items.first().sourceRect)
            clusters.add(
                SmartActionCluster(
                    type = type,
                    items = items.toList(),
                    anchorRect = anchor
                )
            )
            if (clusters.size >= MAX_CLUSTERS) break
        }
        return clusters
    }

    data class ParsedWifi(
        val ssid: String,
        val password: String,
        val security: String
    )

    fun parseWifiPayload(raw: String): ParsedWifi? {
        if (!raw.startsWith("WIFI:", ignoreCase = true)) return null
        val body = raw.substring(5)
        var ssid = ""
        var password = ""
        var security = ""
        val tokens = body.split(';')
        for (token in tokens) {
            when {
                token.startsWith("S:", ignoreCase = true) -> ssid = token.substring(2)
                token.startsWith("P:", ignoreCase = true) -> password = token.substring(2)
                token.startsWith("T:", ignoreCase = true) -> security = token.substring(2)
            }
        }
        if (ssid.isBlank()) return null
        return ParsedWifi(ssid = ssid, password = password, security = security)
    }

    /**
     * Repairs common camera-OCR spacing glitches inside URLs and email addresses without altering
     * unrelated words in the line.
     */
    internal fun repairOcrWebTokens(text: String): String {
        var repaired = OCR_BROKEN_SCHEME_REGEX.replace(text, "$1://")
        repaired = OCR_SINGLE_SLASH_SCHEME_REGEX.replace(repaired, "$1://")
        repaired = OCR_BROKEN_WWW_REGEX.replace(repaired, "$1.")
        repeat(3) {
            val next = OCR_SPACE_BEFORE_DOT_IN_URL.replace(repaired, "$1$2")
            if (next == repaired) return@repeat
            repaired = next
        }
        repaired = OCR_SPACE_AFTER_DOT_BEFORE_TLD.replace(repaired, "$1$2")
        repaired = OCR_COMMA_BEFORE_TLD_IN_URL.replace(repaired, "$1.$2")
        repaired = OCR_MISSING_DOT_BEFORE_TLD.replace(repaired, "$1.$2")
        repaired = OCR_SPACE_BEFORE_URL_PATH.replace(repaired, "$1$2")
        repaired = OCR_BROKEN_EMAIL_AT.replace(repaired, "$1@$2")
        repaired = OCR_BROKEN_EMAIL_TLD_SPACE.replace(repaired, "$1$2")
        return repaired
    }

    private fun trimTrailingUrlPunctuation(raw: String): String {
        var result = raw.trim()
        while (result.isNotEmpty()) {
            val last = result.last()
            val shouldTrim = when (last) {
                '.', ',', ';', ':', '!', '?', '"', '\'', '|', '>', '<' -> true
                ')' -> result.count { it == ')' } > result.count { it == '(' }
                ']' -> result.count { it == ']' } > result.count { it == '[' }
                '}' -> result.count { it == '}' } > result.count { it == '{' }
                else -> false
            }
            if (shouldTrim) {
                result = result.dropLast(1)
            } else {
                break
            }
        }
        return result
    }

    private fun isValidWebUrl(normalizedUrl: String, hasExplicitScheme: Boolean): Boolean {
        val afterScheme = normalizedUrl
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("HTTPS://")
            .removePrefix("HTTP://")
        if (afterScheme.isBlank()) return false

        val authority = afterScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        val host = authority.substringBefore(':').lowercase(Locale.ROOT)
        if (host.isBlank() || host.length > 253) return false

        if (host == "localhost") return hasExplicitScheme

        val labels = host.split('.')
        if (labels.size < 2) return false
        if (labels.any { it.isEmpty() || !HOST_LABEL_REGEX.matches(it) }) return false

        val tld = labels.last()
        if (tld.length !in 2..24 || !tld.all { it in 'a'..'z' }) return false
        if (!hasExplicitScheme && tld in FILE_EXTENSION_REJECTS) return false
        if (!hasExplicitScheme && tld !in KNOWN_TLDS) return false

        // Reject JWT-like or base64 blobs mistaken for domains
        if (labels.any { it.startsWith("eyj") && it.length > 16 }) return false

        // For scheme URLs without a path, reject truncated pseudo-hosts whose TLD is an obvious
        // non-TLD word unless it's in KNOWN_TLDS or has an explicit path/query.
        val hasPathOrQuery = afterScheme.contains('/') || afterScheme.contains('?')
        if (hasExplicitScheme && !hasPathOrQuery && tld in FILE_EXTENSION_REJECTS) return false

        return true
    }

    private fun extractSurroundingNumericSpan(text: String, range: IntRange): String {
        var start = range.first
        var end = range.last

        fun isSpanChar(c: Char): Boolean =
            c.isDigit() || c == ' ' || c == '-' || c == '.' || c == '/' || c == '(' || c == ')' || c == '+'

        while (start > 0 && isSpanChar(text[start - 1])) {
            // Stop extending left across a space if what's further left is not a digit/plus/paren
            if (text[start - 1] == ' ' && (start < 2 || (!text[start - 2].isDigit() && text[start - 2] != ')' && text[start - 2] != '+'))) {
                break
            }
            start--
        }
        while (end < text.lastIndex && isSpanChar(text[end + 1])) {
            if (text[end + 1] == ' ' && (end + 2 > text.lastIndex || !text[end + 2].isDigit())) {
                break
            }
            end++
        }
        return text.substring(start, end + 1).trim()
    }

    private fun isDisqualifiedPhoneCandidate(
        fullLine: String,
        matchRange: IntRange,
        rawPhone: String,
        fullNumericSpan: String
    ): Boolean {
        // 1. Check direct structural guards on both the matched slice and its full surrounding span
        if (DATE_LIKE_PHONE_GUARD.matches(rawPhone) || DATE_LIKE_PHONE_GUARD.matches(fullNumericSpan)) return true
        if (IPV4_GUARD.matches(rawPhone) || IPV4_GUARD.matches(fullNumericSpan)) return true
        if (SSN_GUARD.matches(rawPhone) || SSN_GUARD.matches(fullNumericSpan)) return true
        if (CPF_GUARD.matches(rawPhone) || CPF_GUARD.matches(fullNumericSpan)) return true
        if (CNPJ_GUARD.matches(rawPhone) || CNPJ_GUARD.matches(fullNumericSpan)) return true

        // 2. Reject credit/debit cards (e.g. "4532 0151 1283 0366") and numbers embedded inside longer numeric IDs
        val spanDigits = fullNumericSpan.filter { it.isDigit() }
        val matchDigits = rawPhone.filter { it.isDigit() }
        if (spanDigits.length > 15) return true
        if (spanDigits.length > matchDigits.length && !rawPhone.startsWith("+") && !rawPhone.contains('(')) {
            return true
        }
        if (CARD_GROUPED_GUARD.matches(fullNumericSpan) && !fullNumericSpan.startsWith("+") && !fullNumericSpan.contains('(')) {
            return true
        }

        // 3. Reject when preceded by a non-phone field label on the same line (e.g. "Payment Card:", "CPF:", "SSN:")
        val prefixStart = (matchRange.first - 32).coerceAtLeast(0)
        val prefix = fullLine.substring(prefixStart, matchRange.first)
        if (NON_PHONE_LABEL_REGEX.containsMatchIn(prefix) && !EXPLICIT_PHONE_LABEL_REGEX.containsMatchIn(prefix)) {
            return true
        }

        return false
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    private fun stripUrlScheme(url: String): String {
        return url
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("HTTPS://")
            .removePrefix("HTTP://")
            .trimEnd('/')
    }

    private fun sanitizeDialNumber(raw: String): String {
        val cleaned = buildString {
            raw.forEachIndexed { index, c ->
                if (c.isDigit() || (c == '+' && index == 0)) append(c)
            }
        }
        return cleaned.ifBlank { raw }
    }

    private fun normalizeKey(type: SmartActionType, value: String): String {
        return when (type) {
            SmartActionType.PHONE -> value.filter { it.isDigit() || it == '+' }
            SmartActionType.URL -> stripUrlScheme(value).lowercase(Locale.ROOT)
            else -> value.trim().lowercase(Locale.ROOT)
        }
    }
}

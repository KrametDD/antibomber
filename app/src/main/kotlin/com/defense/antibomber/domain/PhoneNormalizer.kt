package com.defense.antibomber.domain

import android.content.Context
import android.telephony.TelephonyManager
import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.util.Locale

enum class SenderKind {
    PHONE,
    ALPHANUMERIC,
}

data class NormalizedSender(
    val key: String,
    val displayLabel: String,
    val kind: SenderKind,
)

object PhoneNormalizer {
    const val DEFAULT_REGION: String = "RU"

    private const val RU_PHONE_LENGTH = 11
    private const val SHORT_CODE_MAX_LENGTH = 4
    private const val MIN_MASKED_DIGITS = 5
    private const val VISIBLE_TAIL_DIGITS = 2
    private const val E164_RU_PREFIX_LENGTH = 2
    private const val MASK_PLACEHOLDER = "•••"
    private const val PHONE_MASK_BODY = "••• ••"

    private val WHITESPACE_REGEX = Regex("[\\p{Zs}\\s]+")
    private val PHONE_SEPARATORS_REGEX = Regex("[\\p{Zs}\\s().\\p{Pd}\\u2212]+")
    private val PHONE_CANDIDATE_REGEX = Regex("^\\+?[0-9]+$")

    private val EMPTY_SENDER = NormalizedSender(
        key = "",
        displayLabel = "",
        kind = SenderKind.ALPHANUMERIC,
    )

    private val phoneUtil: PhoneNumberUtil
        get() = PhoneNumberUtil.getInstance()

    @JvmStatic
    @JvmOverloads
    fun normalize(raw: String?, defaultRegion: String = DEFAULT_REGION): NormalizedSender {
        val collapsed = if (raw.isNullOrEmpty()) "" else WHITESPACE_REGEX.replace(raw, " ").trim()
        if (collapsed.isEmpty()) return EMPTY_SENDER

        val stripped = PHONE_SEPARATORS_REGEX.replace(collapsed, "")
        if (stripped.isEmpty() || stripped == "+") return EMPTY_SENDER

        if (!PHONE_CANDIDATE_REGEX.matches(stripped)) {
            return NormalizedSender(
                key = collapsed.lowercase(Locale.ROOT),
                displayLabel = collapsed,
                kind = SenderKind.ALPHANUMERIC,
            )
        }

        val normalizedRegion = defaultRegion.trim().uppercase(Locale.ROOT)
        val region = normalizedRegion.takeIf { phoneUtil.supportedRegions.contains(it) } ?: DEFAULT_REGION
        val e164 = resolveE164(stripped, region)
        return if (e164 != null) {
            NormalizedSender(key = e164, displayLabel = collapsed, kind = SenderKind.PHONE)
        } else {
            NormalizedSender(key = stripped, displayLabel = collapsed, kind = SenderKind.ALPHANUMERIC)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun normalizeKey(raw: String?, defaultRegion: String = DEFAULT_REGION): String {
        return normalize(raw, defaultRegion).key
    }

    @JvmStatic
    fun resolveRegion(context: Context?): String {
        val telephony = if (context != null) {
            runCatching { context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager }.getOrNull()
        } else {
            null
        }
        val candidates = listOf(
            runCatching { telephony?.simCountryIso }.getOrNull(),
            runCatching { telephony?.networkCountryIso }.getOrNull(),
            Locale.getDefault().country,
        )
        val supported = phoneUtil.supportedRegions
        return candidates.firstNotNullOfOrNull { raw ->
            val code = raw?.trim()?.uppercase(Locale.ROOT)
            code?.takeIf { it.isNotEmpty() && supported.contains(it) }
        } ?: DEFAULT_REGION
    }

    @JvmStatic
    @JvmOverloads
    fun maskSender(raw: String?, defaultRegion: String = DEFAULT_REGION): String {
        val normalized = normalize(raw, defaultRegion)
        if (normalized.key.isEmpty()) return ""

        val key = normalized.key
        val digits = key.removePrefix("+")
        val isLongNumeric = PHONE_CANDIDATE_REGEX.matches(key) && digits.length >= MIN_MASKED_DIGITS
        return when {
            normalized.kind == SenderKind.PHONE -> formatMaskedPhone(key, isE164 = true)
            isLongNumeric -> formatMaskedPhone(key, isE164 = false)
            else -> normalized.displayLabel
        }
    }

    @JvmStatic
    fun searchVariants(query: String?): List<String> {
        val collapsed = if (query.isNullOrEmpty()) "" else WHITESPACE_REGEX.replace(query, " ").trim()
        if (collapsed.isEmpty()) return emptyList()

        val variants = LinkedHashSet<String>()
        variants.add(collapsed.lowercase(Locale.ROOT))

        val normalizedKey = normalizeKey(collapsed)
        if (normalizedKey.isNotEmpty()) {
            variants.add(normalizedKey)
        }

        val stripped = PHONE_SEPARATORS_REGEX.replace(collapsed, "")
        if (PHONE_CANDIDATE_REGEX.matches(stripped)) {
            variants.add(stripped)
            when {
                stripped.startsWith("8") -> variants.add("+7${stripped.substring(1)}")
                stripped.startsWith("7") -> variants.add("+$stripped")
                stripped.startsWith("+7") && stripped.length > E164_RU_PREFIX_LENGTH -> {
                    variants.add("8${stripped.substring(E164_RU_PREFIX_LENGTH)}")
                }
            }
        }
        return variants.toList()
    }

    @JvmStatic
    fun matchesSearch(query: String?, vararg candidates: String?): Boolean {
        val variants = searchVariants(query)
        if (variants.isEmpty()) return true
        return candidates.any { candidate -> matchesCandidate(candidate, variants) }
    }

    private fun matchesCandidate(candidate: String?, variants: List<String>): Boolean {
        val collapsed = if (candidate.isNullOrEmpty()) "" else WHITESPACE_REGEX.replace(candidate, " ").trim()
        if (collapsed.isEmpty()) return false

        val lower = collapsed.lowercase(Locale.ROOT)
        if (variants.any { lower.contains(it) }) return true

        val normalizedKey = normalizeKey(collapsed)
        if (normalizedKey.isNotEmpty() && variants.any { normalizedKey.contains(it) }) return true

        val stripped = PHONE_SEPARATORS_REGEX.replace(collapsed, "")
        return PHONE_CANDIDATE_REGEX.matches(stripped) && variants.any { stripped.contains(it) }
    }

    private fun resolveE164(stripped: String, region: String): String? {
        if (stripped.startsWith("+")) return parseToE164(stripped, null)
        if (stripped.length <= SHORT_CODE_MAX_LENGTH) return null

        val isRuElevenDigit = stripped.length == RU_PHONE_LENGTH &&
            (stripped.startsWith("8") || stripped.startsWith("7"))
        if (!isRuElevenDigit) return parseToE164(stripped, region)

        val withPlusSeven = "+7${stripped.substring(1)}"
        return parseToE164(stripped, region)
            ?: parseToE164(stripped, DEFAULT_REGION)
            ?: parseToE164(withPlusSeven, null)
            ?: withPlusSeven
    }

    private fun parseToE164(candidate: String, region: String?): String? {
        val util = phoneUtil
        val parsed = try {
            util.parse(candidate, region)
        } catch (_: NumberParseException) {
            return null
        }
        val accepted = util.isValidNumber(parsed) || util.isPossibleNumber(parsed)
        return if (accepted) util.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164) else null
    }

    private fun formatMaskedPhone(key: String, isE164: Boolean): String {
        if (isE164) {
            val parsed = try {
                phoneUtil.parse(key, null)
            } catch (_: NumberParseException) {
                null
            }
            if (parsed != null) {
                val national = phoneUtil.getNationalSignificantNumber(parsed)
                return "+${parsed.countryCode} $PHONE_MASK_BODY ${national.takeLast(VISIBLE_TAIL_DIGITS)}"
            }
        }
        val prefix = if (key.startsWith("+")) "+" else ""
        val digits = key.removePrefix("+")
        return "$prefix${digits.first()} $MASK_PLACEHOLDER ${digits.takeLast(VISIBLE_TAIL_DIGITS)}"
    }
}

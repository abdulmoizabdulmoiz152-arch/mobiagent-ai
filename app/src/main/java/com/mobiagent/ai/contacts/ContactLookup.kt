package com.mobiagent.ai.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

data class ContactEntry(
    val displayName: String,
    val phoneNumber: String,
    val normalizedPhone: String
)

sealed class ContactLookupResult {
    data object PermissionRequired : ContactLookupResult()
    data class NotFound(val query: String) : ContactLookupResult()
    data class SingleMatch(val contact: ContactEntry) : ContactLookupResult()
    data class MultipleMatches(val candidates: List<ContactEntry>) : ContactLookupResult()
}

/**
 * Pure, unit-testable contact name matching supporting English, Roman Urdu, and Urdu scripts.
 * Handles honorifics, spacing, punctuation, and partial matches without inventing numbers.
 */
object ContactMatcher {
    private val HONORIFICS = setOf("mr", "mrs", "ms", "dr", "engr", "bhai", "jan", "ji", "sir", "madam", "hafiz", "mufti", "qari")

    fun normalizeName(raw: String): String = raw
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun normalizePhone(raw: String): String {
        val trimmed = raw.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < 5) return ""
        return if (trimmed.startsWith("+")) "+$digits" else digits
    }

    private fun significantTokens(normalized: String): List<String> =
        normalized.split(' ').filter { it.isNotBlank() && it !in HONORIFICS }

    fun match(query: String, contacts: List<ContactEntry>, maxCandidates: Int = 5): ContactLookupResult {
        val qNorm = normalizeName(query)
        if (qNorm.isEmpty()) return ContactLookupResult.NotFound(query)
        val qTokens = significantTokens(qNorm).ifEmpty { qNorm.split(' ') }

        // Deduplicate by normalized phone digits (keep the richest display name).
        val deduped = LinkedHashMap<String, ContactEntry>()
        for (entry in contacts) {
            val phoneKey = entry.normalizedPhone.filter { it.isDigit() }.takeLast(10)
            if (phoneKey.length < 5) continue
            val existing = deduped[phoneKey]
            if (existing == null || entry.displayName.length > existing.displayName.length) {
                deduped[phoneKey] = entry
            }
        }

        val scored = deduped.values.mapNotNull { entry ->
            val nameNorm = normalizeName(entry.displayName)
            if (nameNorm.isEmpty()) return@mapNotNull null
            val nameTokens = significantTokens(nameNorm).ifEmpty { nameNorm.split(' ') }
            val score = when {
                nameNorm == qNorm -> 100
                nameTokens.joinToString(" ") == qTokens.joinToString(" ") -> 95
                nameNorm.startsWith("$qNorm ") || nameNorm.startsWith(qNorm) -> 80
                qTokens.all { qt -> nameTokens.any { it == qt } } -> 75
                qTokens.all { qt -> nameTokens.any { it.startsWith(qt) } } -> 65
                nameNorm.contains(qNorm) -> 55
                qTokens.size == 1 && qTokens[0].length >= 4 &&
                    nameTokens.any { it.length >= 4 && editDistance(it, qTokens[0]) == 1 } -> 50
                else -> 0
            }
            if (score > 0) entry to score else null
        }.sortedWith(compareByDescending<Pair<ContactEntry, Int>> { it.second }.thenBy { it.first.displayName.lowercase() })

        if (scored.isEmpty()) return ContactLookupResult.NotFound(query)
        // If there is a unique exact match, prefer it cleanly.
        val topScore = scored.first().second
        val topGroup = scored.filter { it.second == topScore }.map { it.first }
        return when {
            topGroup.size == 1 && (topScore >= 75 || scored.size == 1) ->
                ContactLookupResult.SingleMatch(topGroup.first())
            else -> ContactLookupResult.MultipleMatches(scored.map { it.first }.take(maxCandidates))
        }
    }

    /** Bounded Levenshtein distance for single-character spelling variations (e.g., Mukarram/Mukaram). */
    internal fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (absDiff(a.length, b.length) > 2) return 3
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            curr.copyInto(prev)
        }
        return prev[b.length]
    }

    private fun absDiff(x: Int, y: Int): Int = if (x >= y) x - y else y - x
}

/**
 * Authorized Android Contacts lookup.
 * Reads phone contacts strictly when the optional READ_CONTACTS runtime permission is granted.
 */
class ContactLookup(private val context: Context) {
    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    fun searchByName(query: String): ContactLookupResult {
        if (!hasPermission()) return ContactLookupResult.PermissionRequired
        val clean = query.trim()
        if (clean.isEmpty()) return ContactLookupResult.NotFound(query)
        val entries = mutableListOf<ContactEntry>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                var count = 0
                while (cursor.moveToNext() && count < MAX_SCANNED_CONTACTS) {
                    count++
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim().orEmpty() else ""
                    val rawPhone = if (numIdx >= 0) cursor.getString(numIdx)?.trim().orEmpty() else ""
                    val normPhone = ContactMatcher.normalizePhone(rawPhone)
                    if (name.isNotEmpty() && normPhone.isNotEmpty()) {
                        entries += ContactEntry(displayName = name, phoneNumber = rawPhone, normalizedPhone = normPhone)
                    }
                }
            }
        }
        return ContactMatcher.match(clean, entries)
    }

    companion object {
        private const val MAX_SCANNED_CONTACTS = 2_000
    }
}

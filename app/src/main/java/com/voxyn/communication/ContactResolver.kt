package com.voxyn.communication

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import com.voxyn.utils.VoxynLogger

/**
 * ContactStore abstraction — allows JVM tests to fake contact data.
 */
interface ContactStore {
    /** Returns list of (displayName, phoneNumber) for all contacts with a phone. */
    fun getAllContactsWithPhone(): List<Pair<String, String>>
}

/**
 * Production implementation using Android ContactsContract.
 */
class AndroidContactStore(private val contentResolver: ContentResolver) : ContactStore {

    override fun getAllContactsWithPhone(): List<Pair<String, String>> {
        val contacts = mutableListOf<Pair<String, String>>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val cursor = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        ) ?: return contacts

        cursor.use {
            val nameIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val seen = HashSet<Pair<String, String>>()
            while (it.moveToNext()) {
                val name = it.getString(nameIdx) ?: ""
                val number = it.getString(numberIdx) ?: ""
                if (name.isNotBlank() && number.isNotBlank()) {
                    val normName = normalizeName(name)
                    val normNum = normalizeNumber(number)
                    val key = normName to normNum.takeLast(10).ifEmpty { normNum }
                    if (seen.add(key)) {
                        contacts.add(normName to normNum)
                    }
                }
            }
        }
        return contacts
    }

    private fun normalizeName(name: String): String =
        name.trim().lowercase()

    private fun normalizeNumber(number: String): String =
        number.replace(Regex("[^0-9+]"), "")
}

/**
 * Resolution outcome sealed hierarchy.
 */
sealed class ContactResolution {
    data class Unique(val displayName: String, val phoneNumber: String) : ContactResolution()
    data class Ambiguous(val candidates: List<Pair<String, String>>) : ContactResolution()
    object NotFound : ContactResolution()
}

/**
 * Resolves natural-language contact names to phone numbers.
 * - Direct phone digits pass through
 * - Deduplicates repeated synced rows for the same contact/number
 * - Exact match on spoken name FIRST, then multi-candidate family aliases (amma/mom, appa/dad, etc.)
 * - Word-prefix / substring contains matching (handles half names)
 * - Edit-distance fallback for slight STT spelling variations (e.g. "ama" -> "amma")
 */
class ContactResolver(
    private val store: ContactStore,
    private val aliases: Map<String, String> = emptyMap(),
    private val aliasProvider: (() -> Map<String, String>)? = null
) {

    companion object {
        private const val TAG = "CONTACT"
        private val FAMILY_SYNONYM_GROUPS = listOf(
            listOf("amma", "mom", "mum", "mommy", "mummy", "mother", "ma"),
            listOf("appa", "dad", "daddy", "papa", "father", "nanna", "baba"),
            listOf("brother", "bro", "anna", "annaya", "thambi"),
            listOf("sister", "sis", "akka", "didi", "thangai"),
            listOf("wife", "spouse"),
            listOf("husband"),
            listOf("son"),
            listOf("daughter"),
            listOf("grandma", "grandmother", "patti", "nani", "dadi"),
            listOf("grandpa", "grandfather", "thatha", "nana", "dada")
        )
    }

    fun resolve(rawQuery: String): ContactResolution {
        val q = rawQuery.trim()
        if (q.isEmpty()) return ContactResolution.NotFound
        VoxynLogger.d("Resolving contact: '$q'", TAG)

        // 1) Raw digit string → treat as phone number directly
        val digitsOnly = q.replace(Regex("[^0-9+]"), "")
        if (digitsOnly.length >= 7 && digitsOnly.all { it.isDigit() || it == '+' }) {
            VoxynLogger.d("Direct number: $digitsOnly", TAG)
            return ContactResolution.Unique(q, digitsOnly)
        }

        val contacts = deduplicate(store.getAllContactsWithPhone())
        if (contacts.isEmpty()) return ContactResolution.NotFound

        val candidateTerms = buildCandidateTerms(q)

        // 2) Exact match on raw query first, then aliases
        for (term in candidateTerms) {
            val exact = matchResult(contacts.filter { it.first.lowercase() == term })
            if (exact !is ContactResolution.NotFound) return exact
        }

        // 3) Word-prefix match (handles half names like "sura" -> "surajith" or "amma" -> "amma jio")
        for (term in candidateTerms) {
            if (term.length < 2) continue
            val prefixMatches = contacts.filter { (name, _) ->
                val lower = name.lowercase()
                lower.startsWith(term) || lower.split(Regex("[\\s._-]+")).any { it.startsWith(term) }
            }
            val res = matchResult(prefixMatches)
            if (res !is ContactResolution.NotFound) return res
        }

        // 4) Substring contains match across raw query + aliases
        for (term in candidateTerms) {
            if (term.length < 2) continue
            val containsMatches = contacts.filter { it.first.lowercase().contains(term) }
            val res = matchResult(containsMatches)
            if (res !is ContactResolution.NotFound) return res
        }

        // 5) Phonetic / Levenshtein near match for slight STT misspellings (e.g., "ama" -> "amma")
        val normalizedQ = cleanAlpha(q)
        if (normalizedQ.length >= 3) {
            val maxDist = if (normalizedQ.length <= 5) 1 else 2
            val scored = contacts.mapNotNull { contact ->
                val nameWords = contact.first.lowercase().split(Regex("[\\s._-]+"))
                    .map(::cleanAlpha).filter { it.isNotEmpty() } + cleanAlpha(contact.first)
                val bestDist = nameWords.minOfOrNull { levenshtein(normalizedQ, it) } ?: Int.MAX_VALUE
                if (bestDist <= maxDist) contact to bestDist else null
            }.sortedBy { it.second }
            if (scored.isNotEmpty()) {
                val minDist = scored.first().second
                val topMatches = scored.filter { it.second == minDist }.map { it.first }
                return matchResult(topMatches)
            }
        }

        return ContactResolution.NotFound
    }

    private fun buildCandidateTerms(rawQuery: String): List<String> {
        val norm = rawQuery.trim().lowercase()
        val ordered = linkedSetOf(norm)
        aliasProvider?.invoke()?.get(norm)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { ordered.add(it) }
        aliases[norm]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { ordered.add(it) }
        for (group in FAMILY_SYNONYM_GROUPS) {
            if (norm in group) {
                ordered.addAll(group)
            }
        }
        return ordered.toList()
    }

    private fun deduplicate(contacts: List<Pair<String, String>>): List<Pair<String, String>> {
        val seen = HashSet<Pair<String, String>>()
        val out = ArrayList<Pair<String, String>>(contacts.size)
        for ((name, num) in contacts) {
            val key = name.trim().lowercase() to num.replace(Regex("[^0-9+]"), "").takeLast(10).ifEmpty { num }
            if (seen.add(key)) {
                out.add(name to num)
            }
        }
        return out
    }

    private fun matchResult(matches: List<Pair<String, String>>): ContactResolution = when (matches.size) {
        0 -> ContactResolution.NotFound
        1 -> ContactResolution.Unique(matches[0].first, matches[0].second)
        else -> {
            // If all matched rows belong to the same display name & same last-10-digits number, treat as unique
            val distinctNumbers = matches.map { it.second.takeLast(10).ifEmpty { it.second } }.distinct()
            if (distinctNumbers.size == 1) {
                ContactResolution.Unique(matches[0].first, matches[0].second)
            } else {
                ContactResolution.Ambiguous(matches)
            }
        }
    }

    private fun cleanAlpha(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = minOf(curr[j] + 1, prev[j + 1] + 1, prev[j] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}

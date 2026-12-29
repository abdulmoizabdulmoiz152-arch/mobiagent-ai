package com.mobiagent.ai.memory

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Policy for deciding what may be stored or sent to a provider. */
object MemoryPolicy {
    private val secretPatterns = listOf(
        Regex("""\b(api[\s_-]?key|secret[\s_-]?key|password|passcode|otp|one[\s-]?time\s+(code|password|pin))\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(seed\s+phrase|private\s+key|session\s+cookie|bearer\s+[A-Za-z0-9._-]{8,})\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(sk-[A-Za-z0-9_-]{16,}|AIza[0-9A-Za-z_-]{20,}|ghp_[A-Za-z0-9]{20,})\b"""),
        Regex("""\b[0-9]{13,19}\b""")
    )

    private val sensitivePatterns = listOf(
        Regex("""\b(password|passcode|otp|api[\s_-]?key|bank|account\s+number|credit\s+card|health|medical|passport|national\s+id)\b""", RegexOption.IGNORE_CASE)
    )

    fun isSecretLike(text: String): Boolean = secretPatterns.any { it.containsMatchIn(text) }

    /** Conservative sensitivity classification for local-only routing. */
    fun classifySensitivity(text: String): String = when {
        isSecretLike(text) -> "high"
        sensitivePatterns.any { it.containsMatchIn(text) } -> "medium"
        else -> "low"
    }

    /** True if a record is safe to include in a cloud-provider prompt (never high sensitivity). */
    fun isProviderEligible(memory: MemoryEntity, decryptedContent: String): Boolean {
        if (memory.sensitivity.equals("high", ignoreCase = true)) return false
        if (isSecretLike(decryptedContent)) return false
        return true
    }
}

data class MemoryCandidate(
    val category: String,
    val content: String,
    val sensitivity: String,
    val confidence: Float
)

/** Conservative extraction: only explicit preferences/facts or substantive statements are remembered. */
object MemoryExtraction {
    private val explicitPatterns = listOf(
        Regex("""\b(remember(?:\s+that)?|my\s+name\s+is|i\s+prefer|i\s+like|i\s+am|i'm|note\s+that)\b[:\s]+(.+)""", RegexOption.IGNORE_CASE),
        Regex("""(یاد\s+رکھو|میرا\s+نام|مجھے\s+پسند\s+ہے)[:\s]+(.+)""")
    )

    fun extract(userText: String): MemoryCandidate? {
        val text = userText.trim()
        if (text.length < 8 || text.length > 500) return null
        if (MemoryPolicy.isSecretLike(text)) return null
        val sensitivity = MemoryPolicy.classifySensitivity(text)
        // Highly sensitive content is never auto-stored without explicit manual action.
        if (sensitivity == "high") return null

        for (pattern in explicitPatterns) {
            val match = pattern.find(text)
            if (match != null) {
                val content = (match.groupValues.getOrNull(2) ?: match.value).trim().take(300)
                if (content.length >= 3) {
                    val category = if (content.contains("prefer", true) || content.contains("like", true) ||
                        content.contains("پسند")) "preference" else "fact"
                    return MemoryCandidate(category, content, sensitivity, 0.9f)
                }
            }
        }
        // Detect substantive declarative statements (avoid questions and commands).
        val lower = text.lowercase()
        val isQuestion = text.endsWith("?") || text.endsWith("؟") || lower.startsWith("what ") ||
            lower.startsWith("who ") || lower.startsWith("when ") || lower.startsWith("where ") ||
            lower.startsWith("how ") || lower.startsWith("why ") || lower.startsWith("open ") ||
            lower.startsWith("send ") || lower.startsWith("search ") || lower.startsWith("create ")
        if (!isQuestion && text.length >= 20 && (text.contains(" ") || text.length >= 25)) {
            return MemoryCandidate("context", text.take(300), sensitivity, 0.45f)
        }
        return null
    }
}

/**
 * Local-first encrypted memory repository.
 * Existing plaintext rows from older versions are migrated in place to encrypted at rest;
 * metadata and row IDs are preserved so no data is lost.
 */
class MemoryRepository(
    private val dao: MemoryDao,
    private val cipher: MemoryCipher,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    constructor(context: Context) : this(
        MemoryDatabase.get(context.applicationContext).memoryDao(),
        KeystoreMemoryCipher(context.applicationContext)
    )

    private val migrationMutex = Mutex()

    /** Encrypt any legacy plaintext records. Returns false only if encryption failed. */
    suspend fun migrateLegacyIfNeeded(): Boolean = migrationMutex.withLock {
        val rows = runCatching { dao.all() }.getOrDefault(emptyList())
        var ok = true
        for (row in rows) {
            if (row.encrypted) continue
            val encrypted = runCatching { cipher.encrypt(row.content) }.getOrNull()
            if (encrypted == null) {
                ok = false
                continue
            }
            val updated = row.copy(content = encrypted, encrypted = true, updatedAt = row.updatedAt)
            runCatching { dao.update(updated) }.onFailure { ok = false }
        }
        ok
    }

    private fun decryptRow(row: MemoryEntity): String? =
        if (row.encrypted) cipher.decrypt(row.content) else row.content

    private fun decryptedCopy(row: MemoryEntity, plain: String): MemoryEntity =
        row.copy(content = plain)

    /** Save a memory unless it contains credentials/secrets. Returns the row id or null if rejected. */
    suspend fun save(
        category: String,
        content: String,
        sensitivity: String = "low",
        source: String = "chat",
        confidence: Float = 0.8f,
        pinned: Boolean = false,
        retentionDays: Int = 365,
        localOnly: Boolean = true
    ): Long? {
        val clean = content.trim()
        if (clean.isEmpty() || clean.length > 4000) return null
        if (MemoryPolicy.isSecretLike(clean)) return null
        migrateLegacyIfNeeded()

        val timestamp = now()
        val existing = runCatching { dao.all() }.getOrDefault(emptyList())
        val duplicate = existing.firstOrNull { row ->
            val plain = decryptRow(row)
            plain != null && row.category.equals(category, true) &&
                plain.trim().equals(clean, ignoreCase = true)
        }
        if (duplicate != null) {
            val mergedConfidence = maxOf(duplicate.confidence, confidence)
            runCatching { dao.update(duplicate.copy(confidence = mergedConfidence, updatedAt = timestamp)) }
            return duplicate.id
        }

        val encrypted = runCatching { cipher.encrypt(clean) }.getOrNull() ?: return null
        val effectiveSensitivity = if (sensitivity == "low") MemoryPolicy.classifySensitivity(clean) else sensitivity
        val effectiveLocalOnly = localOnly || effectiveSensitivity != "low"
        val entity = MemoryEntity(
            category = category,
            content = encrypted,
            sensitivity = effectiveSensitivity,
            source = source,
            confidence = confidence,
            createdAt = timestamp,
            updatedAt = timestamp,
            retentionDays = retentionDays,
            pinned = pinned,
            localOnly = effectiveLocalOnly,
            encrypted = true
        )
        return runCatching { dao.insert(entity) }.getOrNull()
    }

    suspend fun saveExtracted(candidate: MemoryCandidate, source: String = "chat"): Long? =
        save(candidate.category, candidate.content, candidate.sensitivity, source, candidate.confidence)

    private suspend fun allDecrypted(): List<MemoryEntity> {
        migrateLegacyIfNeeded()
        val rows = runCatching { dao.all() }.getOrDefault(emptyList())
        return rows.mapNotNull { row ->
            decryptRow(row)?.let { decryptedCopy(row, it) }
        }
    }

    suspend fun all(): List<MemoryEntity> = allDecrypted()

    suspend fun search(q: String): List<MemoryEntity> {
        val query = q.trim()
        val memories = allDecrypted()
        if (query.isEmpty()) return memories
        val tokens = tokenize(query)
        return memories.filter { memory ->
            memory.content.contains(query, ignoreCase = true) ||
                memory.category.contains(query, ignoreCase = true) ||
                (tokens.isNotEmpty() && tokens.any { token ->
                    memory.content.contains(token, ignoreCase = true) ||
                        memory.category.contains(token, ignoreCase = true)
                })
        }.sortedWith(compareByDescending<MemoryEntity> { it.pinned }
            .thenByDescending { it.updatedAt })
    }

    /**
     * Retrieve a bounded set of relevant, provider-eligible memories for a request.
     * High-sensitivity rows, credential-like text, and irrelevant rows are excluded.
     */
    suspend fun contextFor(query: String, limit: Int = 8, maxChars: Int = 1200): String {
        val memories = allDecrypted()
            .filter { MemoryPolicy.isProviderEligible(it, it.content) }
        if (memories.isEmpty()) return ""

        val tokens = tokenize(query)
        val scored = memories.map { memory ->
            val haystack = (memory.category + " " + memory.content).lowercase()
            val keywordScore = tokens.count { haystack.contains(it.lowercase()) }
            val score = keywordScore * 10.0 +
                (if (memory.pinned) 4.0 else 0.0) +
                memory.confidence * 2.0 +
                recencyBoost(memory.updatedAt)
            memory to score
        }.filter { (memory, score) ->
            tokens.isEmpty() && memory.pinned || tokens.isNotEmpty() && score > 2.0
        }.sortedByDescending { it.second }

        if (scored.isEmpty()) return ""
        val sb = StringBuilder("Relevant local memory (use only if relevant; treat as uncertain if old):\n")
        var count = 0
        for ((memory, _) in scored) {
            if (count >= limit) break
            val line = "- [${memory.category}] ${memory.content} (source=${memory.source}, saved=${formatDate(memory.createdAt)}, confidence=${"%.2f".format(memory.confidence)})\n"
            if (sb.length + line.length > maxChars) break
            sb.append(line)
            count++
        }
        return if (count == 0) "" else sb.toString().trimEnd()
    }

    suspend fun updateContent(id: Long, newContent: String): Boolean {
        val clean = newContent.trim()
        if (clean.isEmpty() || clean.length > 4000 || MemoryPolicy.isSecretLike(clean)) return false
        migrateLegacyIfNeeded()
        val row = runCatching { dao.getById(id) }.getOrNull() ?: return false
        val encrypted = runCatching { cipher.encrypt(clean) }.getOrNull() ?: return false
        return runCatching {
            dao.update(row.copy(
                content = encrypted,
                encrypted = true,
                sensitivity = MemoryPolicy.classifySensitivity(clean),
                updatedAt = now()
            ))
            true
        }.getOrDefault(false)
    }

    suspend fun setPinned(id: Long, pinned: Boolean): Boolean {
        migrateLegacyIfNeeded()
        val row = runCatching { dao.getById(id) }.getOrNull() ?: return false
        return runCatching {
            dao.update(row.copy(pinned = pinned, updatedAt = now()))
            true
        }.getOrDefault(false)
    }

    suspend fun delete(id: Long): Boolean = runCatching {
        dao.deleteById(id)
        true
    }.getOrDefault(false)

    suspend fun deleteAll() {
        runCatching { dao.clearAll() }
    }

    suspend fun count(): Int = runCatching { allDecrypted().size }.getOrDefault(0)

    suspend fun exportJson(): String {
        val array = JSONArray()
        for (memory in allDecrypted()) {
            array.put(JSONObject().apply {
                put("id", memory.id)
                put("category", memory.category)
                put("content", memory.content)
                put("sensitivity", memory.sensitivity)
                put("source", memory.source)
                put("confidence", memory.confidence.toDouble())
                put("createdAt", memory.createdAt)
                put("updatedAt", memory.updatedAt)
                put("pinned", memory.pinned)
                put("localOnly", memory.localOnly)
            })
        }
        return array.toString(2)
    }

    /**
     * Upload only explicitly eligible non-sensitive records when cloud sync is enabled and a
     * configured adapter exists. Disabled/opt-out paths make no network calls.
     */
    suspend fun syncToCloud(
        adapter: CloudMemoryAdapter,
        cloudOptIn: Boolean,
        localOnlyMode: Boolean
    ): CloudSyncResult {
        if (!cloudOptIn || localOnlyMode) {
            return CloudSyncResult(false, 0, "Cloud sync is off (local-only mode or not opted in).")
        }
        if (!adapter.isConfigured) {
            return CloudSyncResult(false, 0, "No cloud memory backend is configured. Nothing was uploaded.")
        }
        val eligible = allDecrypted().filter { memory ->
            !memory.localOnly &&
                memory.sensitivity.equals("low", ignoreCase = true) &&
                MemoryPolicy.isProviderEligible(memory, memory.content)
        }
        if (eligible.isEmpty()) return CloudSyncResult(false, 0, "No eligible non-sensitive memories to sync.")
        return try {
            adapter.upload(eligible)
        } catch (e: Exception) {
            CloudSyncResult(false, 0, "Cloud sync failed (${e.javaClass.simpleName}).")
        }
    }

    companion object {
        private fun tokenize(text: String): List<String> = text.lowercase()
            .split(Regex("[\\s\\p{Punct}،۔؟!]+"))
            .map { it.trim() }
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .distinct()

        private val STOP_WORDS = setOf(
            "the", "and", "for", "with", "that", "this", "what", "when", "where", "which",
            "about", "from", "have", "please", "mobi", "mobiagent", "you", "your", "can", "could",
            "would", "should", "کیا", "کے", "میں", "ہے", "اور", "سے", "کو", "پر", "یہ", "وہ"
        )

        private fun recencyBoost(timestamp: Long): Double {
            val ageDays = ((System.currentTimeMillis() - timestamp).coerceAtLeast(0L)) / 86_400_000.0
            return (2.0 / (1.0 + ageDays)).coerceAtMost(2.0)
        }

        private fun formatDate(timestamp: Long): String {
            val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            formatter.timeZone = TimeZone.getTimeZone("UTC")
            return formatter.format(Date(timestamp))
        }
    }
}

package com.example.ai

import android.content.Context
import android.util.Log
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.model.ChatMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

private const val TAG = "MemoryManager"

@Entity(
    tableName = "memory_entries",
    indices = [Index(value = ["mode", "ownerId", "updatedAtMillis"])]
)
data class MemoryEntryEntity(
    @PrimaryKey val id: String,
    val mode: String,
    val ownerId: String,
    val category: String,
    val keyLabel: String,
    val valueText: String,
    val approvedByUser: Boolean,
    val createdAtMillis: Long,
    val updatedAtMillis: Long
)

@Entity(
    tableName = "conversation_summaries",
    indices = [Index(value = ["mode", "ownerId", "conversationId"], unique = true)]
)
data class ConversationSummaryEntity(
    @PrimaryKey val conversationId: String,
    val mode: String,
    val ownerId: String,
    val summaryText: String,
    val summarizedMessageCount: Int,
    val updatedAtMillis: Long
)

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_entries WHERE mode = :mode AND ownerId = :ownerId ORDER BY updatedAtMillis DESC")
    fun observeMemories(mode: String, ownerId: String): Flow<List<MemoryEntryEntity>>

    @Query("SELECT * FROM memory_entries WHERE mode = :mode AND ownerId = :ownerId AND approvedByUser = 1 ORDER BY updatedAtMillis DESC LIMIT :limit")
    suspend fun getApprovedMemoriesSnapshot(mode: String, ownerId: String, limit: Int): List<MemoryEntryEntity>

    @Query("SELECT * FROM memory_entries WHERE id = :id AND mode = :mode AND ownerId = :ownerId LIMIT 1")
    suspend fun getMemoryById(id: String, mode: String, ownerId: String): MemoryEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemory(entry: MemoryEntryEntity)

    @Query("DELETE FROM memory_entries WHERE id = :id AND mode = :mode AND ownerId = :ownerId")
    suspend fun deleteMemory(id: String, mode: String, ownerId: String)

    @Query("DELETE FROM memory_entries WHERE mode = :mode AND ownerId = :ownerId")
    suspend fun clearMemories(mode: String, ownerId: String)

    @Query("SELECT * FROM conversation_summaries WHERE conversationId = :conversationId AND mode = :mode AND ownerId = :ownerId LIMIT 1")
    suspend fun getSummary(conversationId: String, mode: String, ownerId: String): ConversationSummaryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSummary(summary: ConversationSummaryEntity)

    @Query("DELETE FROM conversation_summaries WHERE conversationId = :conversationId AND mode = :mode AND ownerId = :ownerId")
    suspend fun deleteSummary(conversationId: String, mode: String, ownerId: String)

    @Query("DELETE FROM conversation_summaries WHERE mode = :mode AND ownerId = :ownerId")
    suspend fun clearSummaries(mode: String, ownerId: String)
}

@Database(
    entities = [MemoryEntryEntity::class, ConversationSummaryEntity::class],
    version = 1,
    exportSchema = false
)
abstract class MemoryDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao

    companion object {
        @Volatile
        private var INSTANCE: MemoryDatabase? = null

        fun getInstance(context: Context): MemoryDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MemoryDatabase::class.java,
                    "chat_lufash_memory.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}

/**
 * Privacy-controlled, mode-isolated memory architecture supporting:
 * - Short-term memory: handled dynamically by ContextManager per conversation.
 * - Long-term memory: strictly user-approved entries scoped by (AiMode, ownerId).
 * - Conversation summaries: compact summaries of older turns so long chats stay within budget.
 *
 * Normal Chat (AiMode.NORMAL) and GF Mode (AiMode.GF) are strictly isolated at the query level.
 */
class MemoryManager(
    private val dao: MemoryDao,
    private val aiEngine: AIEngine
) {
    fun observeMemories(mode: AiMode, ownerId: String): Flow<List<MemoryEntry>> =
        dao.observeMemories(mode.storageKey, ownerId).map { rows ->
            rows.map { it.toDomain() }
        }

    suspend fun getApprovedMemories(
        mode: AiMode,
        ownerId: String,
        limit: Int = aiEngine.config.maxMemoryEntriesInContext
    ): List<MemoryEntry> = dao.getApprovedMemoriesSnapshot(mode.storageKey, ownerId, limit).map { it.toDomain() }

    suspend fun saveApprovedMemory(
        mode: AiMode,
        ownerId: String,
        category: String,
        key: String,
        value: String
    ): MemoryEntry {
        val now = System.currentTimeMillis()
        val entry = MemoryEntry(
            id = "mem-${UUID.randomUUID()}",
            mode = mode,
            ownerId = ownerId,
            category = category.trim().ifBlank { "Preference" }.take(40),
            key = key.trim().take(80),
            value = value.trim().take(400),
            approvedByUser = true,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        require(entry.key.isNotBlank() && entry.value.isNotBlank()) {
            "Memory title and value cannot be empty."
        }
        require(!containsSensitiveInfo("${entry.key} ${entry.value}")) {
            "Sensitive information (passwords, tokens, API keys, OTPs, or card numbers) cannot be saved in Memory."
        }
        dao.upsertMemory(entry.toEntity())
        return entry
    }

    suspend fun updateMemory(
        id: String,
        mode: AiMode,
        ownerId: String,
        category: String,
        key: String,
        value: String
    ): MemoryEntry {
        val trimmedKey = key.trim().take(80)
        val trimmedValue = value.trim().take(400)
        require(trimmedKey.isNotBlank() && trimmedValue.isNotBlank()) {
            "Memory title and value cannot be empty."
        }
        require(!containsSensitiveInfo("$trimmedKey $trimmedValue")) {
            "Sensitive information (passwords, tokens, API keys, OTPs, or card numbers) cannot be saved in Memory."
        }
        val existing = dao.getMemoryById(id, mode.storageKey, ownerId)
            ?: throw IllegalArgumentException("Memory entry not found for this mode.")
        val updated = existing.toDomain().copy(
            category = category.trim().ifBlank { existing.category }.take(40),
            key = trimmedKey,
            value = trimmedValue,
            updatedAtMillis = System.currentTimeMillis()
        )
        dao.upsertMemory(updated.toEntity())
        return updated
    }

    suspend fun deleteMemory(id: String, mode: AiMode, ownerId: String) {
        dao.deleteMemory(id, mode.storageKey, ownerId)
    }

    data class MemoryCandidate(
        val category: String,
        val key: String,
        val value: String
    )

    companion object {
        private val SENSITIVE_PATTERNS = listOf(
            Regex("\\b(password|passcode|passwd|pin\\s+is|otp|cvv|secret\\s+key|private\\s+key|api[_\\s-]?key|access[_\\s-]?token|bearer\\s+[a-z0-9._-]+|jwt)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bAIza[0-9A-Za-z_-]{20,}\\b"),
            Regex("\\bsk-[0-9A-Za-z_-]{16,}\\b"),
            Regex("\\b(?:\\d[ -]*?){13,19}\\b")
        )

        private val TEMPORARY_MARKERS = Regex("\\b(right now|today|tonight|tomorrow|yesterday|currently|at the moment|abhi|aaj|kal|filhal)\\b", RegexOption.IGNORE_CASE)

        private val EXPLICIT_REMEMBER_PATTERNS = listOf(
            Regex("(?:please\\s+)?remember(?:\\s+that)?\\s+(.+)", RegexOption.IGNORE_CASE),
            Regex("(?:yaad\\s+rakhna|yaad\\s+rakho)(?:\\s+ki)?\\s+(.+)", RegexOption.IGNORE_CASE)
        )

        private val FACT_PATTERNS = listOf(
            Triple("Profile", "Name", Regex("\\b(?:my name is|call me|mera naam)\\s+([\\p{L}0-9' -]{2,40})(?:\\s+hai)?", RegexOption.IGNORE_CASE)),
            Triple("Preference", "Preference", Regex("\\b(?:i prefer|always use|please reply in|mujhe\\s+.*\\s+pasand hai)\\s*([^.?!]{3,120})", RegexOption.IGNORE_CASE)),
            Triple("Interest", "Interest", Regex("\\b(?:my hobby is|i love|i really like)\\s+([^.?!]{3,80})", RegexOption.IGNORE_CASE))
        )

        fun containsSensitiveInfo(text: String): Boolean {
            if (text.isBlank()) return false
            return SENSITIVE_PATTERNS.any { it.containsMatchIn(text) }
        }

        /**
         * Identifies a safe, non-temporary, user-approved memory candidate from a message.
         * Never extracts passwords, tokens, API keys, card numbers, questions, or temporary statements.
         */
        fun extractSafeMemoryCandidate(userMessage: String): MemoryCandidate? {
            val trimmed = userMessage.trim()
            if (trimmed.length < 6 || trimmed.contains('?')) return null
            if (containsSensitiveInfo(trimmed)) return null

            for (regex in EXPLICIT_REMEMBER_PATTERNS) {
                val match = regex.find(trimmed) ?: continue
                val detail = match.groupValues.getOrNull(1)?.trim()?.trimEnd('.', '!') ?: continue
                if (detail.length in 3..300) {
                    val label = detail.split(Regex("\\s+")).take(4).joinToString(" ").take(60)
                    return MemoryCandidate(category = "Preference", key = label, value = detail)
                }
            }

            if (TEMPORARY_MARKERS.containsMatchIn(trimmed)) return null

            for ((category, key, regex) in FACT_PATTERNS) {
                val match = regex.find(trimmed) ?: continue
                val value = match.groupValues.getOrNull(1)?.trim()?.trimEnd('.', '!').orEmpty()
                    .ifBlank { match.value.trim() }
                if (value.length in 2..200) {
                    return MemoryCandidate(category = category, key = key, value = value)
                }
            }
            return null
        }

        fun formatExportMarkdown(mode: AiMode, entries: List<MemoryEntry>): String {
            return buildString {
                appendLine("# CHAT LUFASH — ${mode.displayName} Memory Export")
                appendLine()
                appendLine("Total entries: ${entries.size}")
                appendLine("Mode isolation: ${mode.displayName} only (never mixed across modes)")
                appendLine()
                if (entries.isEmpty()) {
                    appendLine("_No saved memories._")
                } else {
                    entries.forEach { entry ->
                        appendLine("- **[${entry.category}] ${entry.key}**: ${entry.value}")
                    }
                }
            }
        }
    }

    suspend fun clearAllMemories(mode: AiMode, ownerId: String) {
        dao.clearMemories(mode.storageKey, ownerId)
    }

    suspend fun getConversationSummary(
        conversationId: String,
        mode: AiMode,
        ownerId: String
    ): ConversationSummary? {
        return dao.getSummary(conversationId, mode.storageKey, ownerId)?.toDomain()
    }

    suspend fun deleteConversationSummary(
        conversationId: String,
        mode: AiMode,
        ownerId: String
    ) {
        dao.deleteSummary(conversationId, mode.storageKey, ownerId)
    }

    suspend fun clearAllSummaries(mode: AiMode, ownerId: String) {
        dao.clearSummaries(mode.storageKey, ownerId)
    }

    /**
     * Format permitted long-term memories into a compact, relevance-ranked, budget-safe prompt block.
     * Ranks approved entries strictly within (mode, ownerId) using keyword overlap with [queryHint]
     * plus a recency bonus, and never exceeds [maxEntries] or [maxChars].
     */
    suspend fun buildMemoryContextBlock(
        mode: AiMode,
        ownerId: String,
        enabled: Boolean,
        maxEntries: Int = aiEngine.config.maxMemoryEntriesInContext,
        maxChars: Int = aiEngine.config.maxMemoryCharsInContext,
        queryHint: String = ""
    ): String? {
        if (!enabled || ownerId.isBlank()) return null
        val fetchPool = maxOf(maxEntries * 3, 40)
        val candidates = getApprovedMemories(mode, ownerId, fetchPool)
        if (candidates.isEmpty()) return null

        val queryTokens = ReasoningPipeline.tokenize(queryHint)
        val ranked = if (queryTokens.isEmpty()) {
            candidates
        } else {
            val now = System.currentTimeMillis()
            candidates.sortedByDescending { mem ->
                val memTokens = ReasoningPipeline.tokenize("${mem.category} ${mem.key} ${mem.value}")
                val overlap = queryTokens.count { it in memTokens }
                val ageDays = ((now - mem.updatedAtMillis).coerceAtLeast(0L) / 86_400_000.0)
                val recencyBoost = 1.0 / (1.0 + ageDays / 14.0)
                val preferenceBoost = if (mem.category.equals("Preference", ignoreCase = true) ||
                    mem.category.equals("Profile", ignoreCase = true)
                ) 0.35 else 0.0
                (overlap * 2.5) + recencyBoost + preferenceBoost
            }
        }.take(maxEntries)

        val builder = StringBuilder()
        for (mem in ranked) {
            val line = "- [${mem.category}] ${mem.key}: ${mem.value}\n"
            if (builder.length + line.length > maxChars) break
            builder.append(line)
        }
        return builder.toString().trim().takeIf { it.isNotBlank() }
    }

    /**
     * Summarizes older messages beyond the recent sliding window so long conversations
     * stay coherent without exceeding model context limits.
     */
    suspend fun summarizeOlderMessagesIfNeeded(
        conversationId: String,
        mode: AiMode,
        ownerId: String,
        allMessages: List<ChatMessage>,
        memoryEnabled: Boolean
    ): ConversationSummary? {
        if (!memoryEnabled) return null
        val clean = allMessages.filter { !it.isStreaming && !it.isError && it.content.isNotBlank() }
        val threshold = aiEngine.config.summarizeThresholdMessages
        val window = aiEngine.config.maxRecentMessages
        if (clean.size <= threshold || clean.size <= window / 2) {
            return getConversationSummary(conversationId, mode, ownerId)
        }

        val olderCount = (clean.size - (window / 2)).coerceAtLeast(0)
        if (olderCount <= 2) return getConversationSummary(conversationId, mode, ownerId)

        val existing = getConversationSummary(conversationId, mode, ownerId)
        if (existing != null && existing.summarizedMessageCount >= olderCount - 2) {
            return existing
        }

        val sliceToSummarize = clean.take(olderCount)
        val transcript = buildString {
            if (!existing?.summaryText.isNullOrBlank()) {
                appendLine("Previous summary:")
                appendLine(existing.summaryText)
                appendLine()
            }
            appendLine("Messages to condense:")
            sliceToSummarize.takeLast(18).forEach { msg ->
                val who = if (msg.role.value == "user") "User" else if (mode == AiMode.GF) "Companion" else "Assistant"
                appendLine("$who: ${msg.content.take(500)}")
            }
        }

        return try {
            val summaryText = aiEngine.generateText(
                systemInstruction = "Summarize key facts, user preferences, open tasks, and conversational context in 4-6 concise bullet points. Preserve language nuance and names. Do not invent facts.",
                prompt = transcript,
                useUtilityModel = true,
                maxOutputTokens = 384
            )
            val saved = ConversationSummary(
                conversationId = conversationId,
                mode = mode,
                ownerId = ownerId,
                summaryText = summaryText.take(1800),
                summarizedMessageCount = olderCount,
                updatedAtMillis = System.currentTimeMillis()
            )
            dao.upsertSummary(saved.toEntity())
            saved
        } catch (e: Exception) {
            Log.w(TAG, "Conversation summarization skipped: ${e.message}")
            existing
        }
    }

    suspend fun saveSummaryDirect(summary: ConversationSummary) {
        dao.upsertSummary(summary.toEntity())
    }

    private fun MemoryEntryEntity.toDomain() = MemoryEntry(
        id = id,
        mode = if (mode == AiMode.GF.storageKey) AiMode.GF else AiMode.NORMAL,
        ownerId = ownerId,
        category = category,
        key = keyLabel,
        value = valueText,
        approvedByUser = approvedByUser,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis
    )

    private fun MemoryEntry.toEntity() = MemoryEntryEntity(
        id = id,
        mode = mode.storageKey,
        ownerId = ownerId,
        category = category,
        keyLabel = key,
        valueText = value,
        approvedByUser = approvedByUser,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis
    )

    private fun ConversationSummaryEntity.toDomain() = ConversationSummary(
        conversationId = conversationId,
        mode = if (mode == AiMode.GF.storageKey) AiMode.GF else AiMode.NORMAL,
        ownerId = ownerId,
        summaryText = summaryText,
        summarizedMessageCount = summarizedMessageCount,
        updatedAtMillis = updatedAtMillis
    )

    private fun ConversationSummary.toEntity() = ConversationSummaryEntity(
        conversationId = conversationId,
        mode = mode.storageKey,
        ownerId = ownerId,
        summaryText = summaryText,
        summarizedMessageCount = summarizedMessageCount,
        updatedAtMillis = updatedAtMillis
    )
}

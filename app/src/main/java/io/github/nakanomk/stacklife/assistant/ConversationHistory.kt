package io.github.nakanomk.stacklife.assistant

import androidx.room.*
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.planner.PlannerChange
import io.github.nakanomk.stacklife.planner.historyJson
import io.github.nakanomk.stacklife.planner.upgradeV1Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal enum class HistoryRole { USER, ASSISTANT, NOTICE }

@Serializable internal enum class ProposalStatus { PROPOSED, APPLIED, DISCARDED, STALE, FAILED }
@Serializable internal data class ChatEvent(val status: ProposalStatus, val changes: List<PlannerChange>, val reason: String? = null)

internal fun decodeChatEvent(version: Int, payload: String): ChatEvent = when (version) {
    1 -> historyJson.decodeFromJsonElement(ChatEvent.serializer(), upgradeV1Snapshot(historyJson.parseToJsonElement(payload)))
    2 -> historyJson.decodeFromString(payload)
    else -> throw IllegalArgumentException("Unsupported chat event version")
}
internal data class ChatPayload(val payloadVersion: Int, val eventJson: String)

internal data class ChatLine(val id: Long, val role: HistoryRole, val text: String = "",
    val attachments: List<ChatAttachment> = emptyList(), val event: ChatEvent? = null)

@Entity(tableName = "conversations", indices = [Index(value = ["lastMessageId"])])
internal data class ConversationRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val scope: String,
    val title: String,
    val updatedAtMillis: Long = 0,
    val lastMessageId: Long = 0,
    val scopeKey: String? = null,
)

@Entity(
    tableName = "conversation_messages",
    foreignKeys = [ForeignKey(entity = ConversationRow::class, parentColumns = ["id"], childColumns = ["conversationId"],
        onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["conversationId"])],
)
internal data class ConversationMessageRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val role: HistoryRole,
    val text: String,
    @ColumnInfo(defaultValue = "0") val payloadVersion: Int = 0,
    val eventJson: String? = null,
)

@Entity(tableName = "conversation_images",
    foreignKeys = [ForeignKey(entity = ConversationMessageRow::class, parentColumns = ["id"], childColumns = ["messageId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["messageId", "ordinal"], unique = true)])
internal data class ConversationImageRow(@PrimaryKey val id: String, val messageId: Long, val ordinal: Int,
    val mime: String, val width: Int, val height: Int, val bytes: Long)

@Entity(tableName = "conversation_documents",
    foreignKeys = [ForeignKey(entity = ConversationMessageRow::class, parentColumns = ["id"], childColumns = ["messageId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["messageId", "ordinal"], unique = true)])
internal data class ConversationDocumentRow(@PrimaryKey val id: String, val messageId: Long, val ordinal: Int,
    val mime: String, val displayName: String, val bytes: Long)

internal data class SavedChatLine(@Embedded val row: ConversationMessageRow,
    @Relation(parentColumn = "id", entityColumn = "messageId") val images: List<ConversationImageRow>,
    @Relation(parentColumn = "id", entityColumn = "messageId") val documents: List<ConversationDocumentRow>) {
    fun line(): ChatLine {
        val event = if (row.eventJson != null) try {
            decodeChatEvent(row.payloadVersion, row.eventJson)
        } catch (_: IllegalArgumentException) { null } else null
        val text = if (row.payloadVersion != 0 && event == null)
            uiText("This saved preview cannot be displayed.", "无法显示这条已保存的预览。") else row.text
        val ordered = arrayOfNulls<ChatAttachment>(images.size + documents.size)
        for (i in images) ordered[i.ordinal] = ChatImage(i.id, i.mime, i.width, i.height, i.bytes)
        for (d in documents) ordered[d.ordinal] = ChatDocument(d.id, d.mime, d.displayName, d.bytes)
        return ChatLine(row.id, row.role, text, ordered.requireNoNulls().asList(), event)
    }
}

internal data class SentMessage(val conversationId: Long, val messageId: Long)

@Dao
internal abstract class ConversationHistory {
    // The global message sequence, unlike wall time, orders simultaneous sends and survives clock changes.
    @Query("SELECT * FROM conversations ORDER BY lastMessageId DESC")
    abstract fun observeConversations(): Flow<List<ConversationRow>>

    @Transaction
    @Query("SELECT * FROM conversation_messages WHERE conversationId = :id ORDER BY id")
    protected abstract fun observeRows(id: Long): Flow<List<SavedChatLine>>

    fun observeMessages(id: Long): Flow<List<ChatLine>> = observeRows(id).map { rows ->
        withContext(Dispatchers.Default) { rows.map { it.line() } }
    }

    @Query("SELECT * FROM conversation_messages WHERE conversationId = :id AND role IN ('USER', 'ASSISTANT') AND text != '' ORDER BY id DESC LIMIT :limit")
    abstract suspend fun recentDialogue(id: Long, limit: Int): List<ConversationMessageRow>

    @Query("SELECT payloadVersion,eventJson FROM conversation_messages WHERE eventJson IS NOT NULL AND (instr(eventJson, '\"backgroundId\"') > 0 OR instr(eventJson, '\"imageId\"') > 0)")
    protected abstract suspend fun backgroundEvents(): List<ChatPayload>

    suspend fun backgroundIds(): Set<String> = buildSet {
        fun collect(snapshot: io.github.nakanomk.stacklife.planner.ChangeSnapshot?) { when (snapshot) {
            is io.github.nakanomk.stacklife.planner.CountdownSnapshot -> snapshot.value.backgroundId?.let(::add)
            is io.github.nakanomk.stacklife.planner.AppearanceSnapshot -> addAll(snapshot.value.backgroundIds())
            else -> Unit
        } }
        for ((version, json) in backgroundEvents()) for (change in decodeChatEvent(version,json).changes) {
            collect(change.before); collect(change.after)
        }
    }

    @Query("SELECT id FROM conversation_images UNION ALL SELECT id FROM conversation_documents")
    abstract suspend fun attachmentIds(): List<String>

    @Query("""SELECT i.id FROM conversation_images i INNER JOIN conversation_messages m ON m.id = i.messageId WHERE m.conversationId = :id
        UNION ALL SELECT d.id FROM conversation_documents d INNER JOIN conversation_messages m ON m.id = d.messageId WHERE m.conversationId = :id""")
    protected abstract suspend fun threadAttachments(id: Long): List<String>

    @Query("DELETE FROM conversations WHERE id = :id")
    protected abstract suspend fun deleteRows(id: Long)

    @Transaction
    open suspend fun delete(id: Long): List<String> = threadAttachments(id).also { deleteRows(id) }

    @Transaction
    open suspend fun sendUser(threadId: Long?, scope: String, prompt: String, scopeKey: String?, attachments: List<ChatAttachment>): SentMessage {
        require((prompt.isNotBlank() || attachments.isNotEmpty()) && attachments.size <= MAX_CHAT_ATTACHMENTS)
        require(attachments.map { it.id }.distinct().size == attachments.size)
        val title = prompt.trimStart().take(80).trimEnd { it.isWhitespace() || it.isHighSurrogate() }
        val id = threadId ?: insertConversation(ConversationRow(scope = scope, scopeKey = scopeKey,
            title = title.ifEmpty { if (attachments.any { it is ChatDocument }) uiText("File message", "文件消息") else uiText("Image message", "图片消息") }))
        val message = record(ConversationMessageRow(conversationId = id, role = HistoryRole.USER, text = prompt))
        attachments.forEachIndexed { ordinal, part -> when (part) {
            is ChatImage -> insertImage(ConversationImageRow(part.id, message, ordinal, part.mime, part.width, part.height, part.bytes))
            is ChatDocument -> insertDocument(ConversationDocumentRow(part.id, message, ordinal, part.mime, part.displayName, part.bytes))
        } }
        return SentMessage(id, message)
    }

    @Transaction
    open suspend fun append(id: Long, role: HistoryRole, text: String): Long? {
        require(text.isNotBlank())
        if (!exists(id)) return null
        return record(ConversationMessageRow(conversationId = id, role = role, text = text))
    }

    @Transaction
    open suspend fun propose(id: Long, event: ChatEvent): Long {
        require(event.status == ProposalStatus.PROPOSED && event.changes.isNotEmpty())
        return record(ConversationMessageRow(conversationId = id, role = HistoryRole.NOTICE, text = "",
            payloadVersion = 2, eventJson = historyJson.encodeToString(event)))
    }

    @Query("UPDATE conversation_messages SET eventJson = :payload WHERE id = :id AND role = 'NOTICE' AND payloadVersion = 2")
    abstract suspend fun updateEvent(id: Long, payload: String): Int

    private suspend fun record(row: ConversationMessageRow): Long {
        val message = insertMessage(row)
        markRecent(row.conversationId, message, System.currentTimeMillis())
        return message
    }

    @Insert protected abstract suspend fun insertImage(row: ConversationImageRow)
    @Insert protected abstract suspend fun insertDocument(row: ConversationDocumentRow)

    @Insert protected abstract suspend fun insertConversation(row: ConversationRow): Long
    @Insert protected abstract suspend fun insertMessage(row: ConversationMessageRow): Long

    @Query("SELECT EXISTS(SELECT 1 FROM conversations WHERE id = :id)")
    protected abstract suspend fun exists(id: Long): Boolean

    @Query("UPDATE conversations SET lastMessageId = :messageId, updatedAtMillis = :now WHERE id = :id")
    protected abstract suspend fun markRecent(id: Long, messageId: Long, now: Long)
}

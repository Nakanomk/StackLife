package io.github.nakanomk.stacklife.assistant

import io.github.nakanomk.stacklife.i18n.uiText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.nakanomk.stacklife.planner.*
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

internal enum class AssistantWork { IDLE, LOADING, REQUEST, COMMIT }
internal enum class NoticeLevel(private val en: String, private val zh: String) {
    INFO("Information", "提示"), WARNING("Warning", "警告"), ERROR("Error", "错误");

    val label: String get() = uiText(en, zh)
}
internal data class AssistantState(
    val page: AssistantPage? = null, val profile: ServiceProfile? = null, val grant: Disclosure = Disclosure.All,
    val work: AssistantWork = AssistantWork.IDLE, val lines: List<ChatLine> = emptyList(),
    val pending: PreviewResult.Ready? = null, val eventId: Long? = null, val requestedPreview: Long? = null,
    val reviewAgain: Boolean = false, val importRequested: Boolean = false,
    val plan: AssistantPlan? = null, val ticket: ApprovalTicket? = null, val confirming: Boolean = false,
    val strictApproval: Boolean = true, val enhanced: Boolean = false,
    val message: String? = null, val importedDraft: String? = null,
    val composerId: String? = null, val noticeLevel: NoticeLevel = NoticeLevel.INFO,
)

private const val resumedEditor = "active-history"

internal class AssistantModel(private val api: PlannerApi, val connections: ConnectionStore, private val transport: ChatTransport,
    val history: ConversationHistory, val attachments: AttachmentStore, private val collectBackgrounds: (suspend () -> Unit)? = null,
    sessions: AssistantSessions? = null, private val clock: java.time.Clock = java.time.Clock.systemUTC()) : ViewModel() {
    private val mutable = MutableStateFlow(AssistantState())
    val state = mutable.asStateFlow()
    private var ui: AssistantState get() = mutable.value; set(value) { mutable.value = value }
    private var job: Job? = null
    private var acceptingInput = true
    private var deviceEnabled = true
    private var backupPaused = false
    private val deleting = Mutex()
    private var committingThread: Long? = null
    @Volatile private var generation = 0L
    private var serviceEpoch = -1L
    private val harness = AssistantHarness(transport)

    private var configurationDraft: String? = null
    private var sessionConnection: ServiceConnection? = null
    private var conversationId: Long? = null

    // Replacing the editor registry invalidates retained composer slots even if off/on occurs
    // before Compose gets a frame. Normal typing and individual draft changes stay local.
    private var drafts by mutableStateOf(mutableMapOf<String, ChatDraft>(), androidx.compose.runtime.referentialEqualityPolicy())
    var browsingHistory by mutableStateOf(false)
    init { sessions?.register(this) }
    private var draftEpoch = connections.changes.value
    private val connectionWatcher = viewModelScope.launch {
        connections.changes.collect { epoch ->
            if (epoch != draftEpoch) {
                draftEpoch = epoch
                // Republishing identical credentials invalidates proposals but is not a new recipient.
                val pinned = sessionConnection
                val same = pinned != null && drafts.values.any { it.grant != Disclosure.All } && try {
                    val loaded = connections.load()
                    loaded != null && loaded.profile == pinned.profile && loaded.key == pinned.key
                } catch (e: CancellationException) { throw e } catch (_: IllegalStateException) { false }
                if (!same) {
                    for (draft in drafts.values) if (draft.grant != Disclosure.All) {
                        draft.grant = Disclosure.All
                        draft.recipientChanged = true
                    }
                    ui = ui.copy(grant = Disclosure.All)
                }
            }
            if (sessionConnection != null && epoch != serviceEpoch && ui.work != AssistantWork.COMMIT &&
                (ui.work == AssistantWork.REQUEST || ui.plan != null)) {
                val page = ui.page
                clearTurn()
                ui = AssistantState(page = page, composerId = ui.composerId, profile = ui.profile, grant = ui.grant,
                    strictApproval = ui.strictApproval, message = uiText("Service settings changed. The previous request and approval are no longer active.",
                        "服务配置已变更，原请求和审批已失效。"), noticeLevel = NoticeLevel.WARNING)
            }
        }
    }

    fun setEnabled(value: Boolean) {
        deviceEnabled = value
        updateAvailability()
    }

    internal fun pauseForBackup(value: Boolean) { backupPaused = value; updateAvailability() }
    internal suspend fun drainHistory() {
        viewModelScope.coroutineContext.job.children.filter { it !== connectionWatcher }.toList().joinAll()
        deleting.withLock { }
    }

    private fun updateAvailability() {
        val enabled = deviceEnabled && !backupPaused
        if (acceptingInput == enabled) return
        acceptingInput = enabled
        if (enabled) return
        clearTurn()
        drafts.values.forEach { it.dispose() }
        drafts = mutableMapOf()
        configurationDraft = null
        sessionConnection = null
        browsingHistory = false
        ui = AssistantState(work = if (committingThread == null) AssistantWork.IDLE else AssistantWork.COMMIT)
    }

    fun draft(id: String): ChatDraft = drafts.getOrPut(id) { ChatDraft(attachments, viewModelScope) }
    fun leaveDraft(id: String) {
        if ((ui.page == null || id != ui.composerId) && id != configurationDraft) drafts.remove(id)?.dispose()
    }
    fun composerReturned(id: String) {
        if (configurationDraft == id) configurationDraft = null
    }

    fun composerLeft(id: String) = leaveDraft(id)

    fun openEnergyExplanation(from: java.time.LocalDate, through: java.time.LocalDate, zone: ZoneId) {
        if (!acceptingInput || ui.page != null || ui.work != AssistantWork.IDLE) return
        require(through.toEpochDay() - from.toEpochDay() in 0..27)
        clearTurn()
        val id = "energy-explanation"
        val draft = draft(id).also { it.clear() }
        val page = AssistantPage.Settings
        draft.origin = page
        draft.energyPickerSeed = PlannerQuery.EnergyHistory(from, through, zone)
        val question = uiText("Explain my logged and planned loads for $from to $through (${zone.id}).",
            "请解释 $from 至 $through（${zone.id}）的计划和登记负荷。")
        draft.field.edit { replace(0, length, question) }
        sessionConnection = null
        val serial = generation
        val epoch = connections.changes.value
        ui = AssistantState(page = page, composerId = id, grant = draft.grant, work = AssistantWork.LOADING)
        job = viewModelScope.launch {
            try {
                val connection = connections.load()
                if (serial != generation) return@launch
                if (epoch != connections.changes.value) { fail(IllegalStateException(serviceChanged())); return@launch }
                serviceEpoch = epoch
                sessionConnection = connection
                ui = ui.copy(work = AssistantWork.IDLE, profile = connection?.profile)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (serial == generation) fail(e) }
        }
    }

    fun submitLocal(id: String, target: () -> AssistantPage) {
        if (!acceptingInput || ui.page != null || ui.work != AssistantWork.IDLE) return
        val draft = drafts[id]?.takeIf { it.sendable } ?: return
        val page = draft.origin ?: target()
        configurationDraft = null
        clearTurn()
        sessionConnection = null
        ui = AssistantState(page = page, composerId = id, grant = draft.grant)
        send()
    }

    fun close() {
        if (ui.work == AssistantWork.COMMIT) return
        clearTurn()
        ui.composerId?.let { drafts[it]?.clear() }
        sessionConnection = null; configurationDraft = null; ui = AssistantState()
    }

    fun leaveForConfiguration() {
        if (ui.work != AssistantWork.IDLE || ui.profile != null || ui.page == null) return
        configurationDraft = ui.composerId
        clearTurn()
        sessionConnection = null
        ui = AssistantState(composerId = ui.composerId)
    }

    fun setGrant(grant: Disclosure) {
        val page = ui.page ?: return
        if (ui.work != AssistantWork.IDLE || ui.profile == null || grant == ui.grant || ui.importRequested) return
        clearTurn()
        ui.composerId?.let { drafts[it]?.grant = grant }
        ui = AssistantState(page = page, profile = ui.profile, grant = grant, composerId = ui.composerId, strictApproval = ui.strictApproval,
            message = uiText("Your next message will use the new data scope.", "下一条消息使用新的数据范围。"))
    }

    fun setStrictApproval(value: Boolean) {
        if (ui.page != null && ui.work == AssistantWork.IDLE) ui = ui.copy(strictApproval = value, confirming = false)
    }

    suspend fun deleteConversation(id: Long) = deleting.withLock { withContext(NonCancellable) {
        if (!acceptingInput) throw CancellationException("Assistant inactive")
        if (committingThread == id) error(uiText("Wait for the save receipt.", "请等待保存回执。"))
        val files = history.delete(id)
        if (conversationId == id) close()
        files.forEach { attachments.remove(it) }
        collectBackgrounds?.invoke()
    } }

    fun cancel() {
        if (ui.work == AssistantWork.COMMIT || ui.work == AssistantWork.LOADING) return
        val keepDraft = ui.work == AssistantWork.REQUEST && ui.plan != null
        generation++
        job?.cancel(); job = null
        revokePending()
        ui = ui.copy(work = AssistantWork.IDLE, plan = ui.plan.takeIf { keepDraft }, ticket = null, confirming = false,
            reviewAgain = keepDraft, eventId = ui.eventId.takeIf { keepDraft }, importRequested = false,
            message = uiText("Canceled. No changes were applied.", "已取消，未应用更改。"), noticeLevel = NoticeLevel.INFO)
    }

    private fun clearTurn() {
        generation++
        job?.cancel(); job = null
        revokePending()
        conversationId = null
    }

    private fun revokePending() {
        ui.pending?.let { ready ->
            api.discard(ready.proposalId)
            ui.eventId?.let { id ->
                val reason = ui.lines.firstOrNull { it.id == id }?.event?.reason
                val event = ChatEvent(ProposalStatus.DISCARDED, ready.changes, reason)
                replaceEvent(id, event)
                viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) {
                    if (!saveEvent(id, event) && ui.lines.any { it.id == id }) ui = ui.copy(
                        message = uiText("The proposal was discarded, but its local record could not be updated.", "提案已放弃，但未能更新本地记录。"),
                        noticeLevel = NoticeLevel.WARNING)
                } }
            }
        }
        ui = ui.copy(pending = null, ticket = null, confirming = false)
    }


    fun continueConversation(id: Long, page: AssistantPage, recipient: ServiceConnection): Boolean {
        val key = "history:$id"
        if (!acceptingInput || ui.work != AssistantWork.IDLE || ui.pending != null || ui.reviewAgain || ui.importRequested || drafts[key]?.sendable != true) return false
        clearTurn()
        configurationDraft = null
        conversationId = id
        sessionConnection = recipient
        // A history pane gets a fresh editor even if the live chat resumes this same thread again.
        val editor = drafts.remove(key)!!
        ui.composerId?.let { drafts[it]?.clear() }
        drafts[resumedEditor] = editor
        serviceEpoch = connections.changes.value
        ui = AssistantState(page = page, profile = recipient.profile, grant = editor.grant, composerId = resumedEditor)
        send()
        return true
    }

    fun send() {
        val resumeId = conversationId?.takeIf { ui.lines.isEmpty() }
        val page = ui.page ?: return
        if (ui.work != AssistantWork.IDLE || ui.importRequested) return
        val editor = ui.composerId?.let(drafts::get) ?: return
        if (!editor.sendable) return
        val prompt = editor.field.text.toString().ifBlank { "" }
        val selected = editor.items.toList()
        val files = selected.map { (it.status as AttachmentPreparation.Ready).attachment }
        revokePending()
        val grant = editor.grant.copy(extra = editor.grant.extra.toSet())
        val old = ui.copy(grant = editor.grant, reviewAgain = ui.plan != null)
        val serial = ++generation
        val expected = sessionConnection
        val epoch = connections.changes.value
        val started = android.os.SystemClock.elapsedRealtime()
        val now = clock.millis()
        ui = old.copy(work = AssistantWork.LOADING, message = null)
        job = viewModelScope.launch {
            var sentThread: Long? = null
            try {
                withTimeout(assistantDeadlineMillis) {
                val connection = connections.load()
                ensureActive()
                if (editor.recipientChanged || epoch != connections.changes.value || editor.displayedServiceEpoch?.let { it != epoch } == true ||
                    expected != null && (connection == null || connection.profile != expected.profile || connection.key != expected.key)) {
                    conversationId = null; sessionConnection = connection; serviceEpoch = connections.changes.value
                    editor.clear()
                    ui = AssistantState(page = page, profile = connection?.profile, composerId = old.composerId,
                        strictApproval = old.strictApproval,
                        message = serviceChanged(),
                        noticeLevel = NoticeLevel.WARNING)
                    return@withTimeout
                }
                if (connection == null) {
                    ui = old.copy(work = AssistantWork.IDLE)
                    return@withTimeout
                }
                serviceEpoch = epoch
                sessionConnection = connection
                if (old.profile == null) ui = ui.copy(profile = connection.profile)
                if (selected.any { item -> (item.source as? AttachmentSource.Document)?.recipient?.let { it != connection.profile } == true }) {
                    throw ChatProblem(uiText("The recipient changed. Remove the document and choose it again for this connection.",
                        "文件接收方已更改，请移除文件并为当前连接重新选择。"))
                }
                val includePageIds = old.composerId != resumedEditor
                val policy = PlannerTools(api, page, grant, now, includePageIds)
                val previous = when {
                    resumeId == null -> old.lines
                    grant == Disclosure.All -> history.observeMessages(resumeId).first()
                    else -> emptyList() // Prior replies may quote fields the user just excluded.
                }
                val messages = withContext(Dispatchers.Default) { turnMessages(page, grant, previous, old.plan, prompt, now, includePageIds) }
                val turn = files.takeIf { it.isNotEmpty() }?.let { list ->
                    TurnAttachments(messages.lastIndex, list.map { it to attachments.file(it.id) })
                }
                if (turn != null) validateAttachmentTurn(connection.profile, JsonArray(messages), plannerToolDefinitions, turn)
                // Remove draft ownership before suspending; a concurrent Close must not unlink a
                // file from underneath a successful Room transaction. A failed insert returns all
                // files to the same draft (or deletes them if that draft was abandoned).
                ensureActive()
                editor.items.clear()
                val sent = withContext(NonCancellable) {
                    try {
                        history.sendUser(conversationId, page.scopeName(), prompt, page.historyKey(), files)
                    } catch (e: Exception) {
                        if (generation == serial) editor.items.addAll(selected)
                        else files.forEach { attachments.remove(it.id) }
                        throw IllegalStateException(uiText("Could not save this conversation on your device. The message was not sent.", "无法保存本地对话，消息未发送。"), e)
                    }
                }
                ensureActive()
                val thread = sent.conversationId
                conversationId = thread
                sentThread = thread
                editor.clearText()
                ui = old.copy(profile = connection.profile, lines = previous + ChatLine(sent.messageId, HistoryRole.USER, prompt, files),
                    work = AssistantWork.REQUEST, message = null)
                when (val result = harness.run(connection, messages, turn, policy, old.plan,
                    assistantDeadlineMillis - (android.os.SystemClock.elapsedRealtime() - started)) {
                        if (serial != generation || epoch != connections.changes.value) throw ChatProblem(serviceChanged())
                    }) {
                    is HarnessResult.Answer -> {
                        val saved = record(thread, HistoryRole.ASSISTANT, result.text)
                        ensureActive()
                        if (generation != serial) return@withTimeout
                        ui = ui.copy(lines = ui.lines + ChatLine(saved ?: nextLocalId--, HistoryRole.ASSISTANT, result.text), work = AssistantWork.IDLE,
                            message = if (saved != null) uiText("The model replied. No changes were made to your schedule.", "仅收到模型答复，本轮未更改日程。")
                                else uiText("No changes were made. The reply could not be saved locally.", "日程未更改，答复未能保存到历史对话。"),
                            noticeLevel = if (saved != null) NoticeLevel.INFO else NoticeLevel.WARNING)
                    }
                    is HarnessResult.Proposal -> when (val proposed = result.result) {
                        ToolPlan.OpenImporter -> {
                            val notice = uiText("Open the local importer and review the classes first.", "需要你打开本地导入器并核对课程。")
                            val id = record(thread, HistoryRole.NOTICE, notice) ?: nextLocalId--
                            ensureActive()
                            if (generation == serial) ui = ui.copy(work = AssistantWork.IDLE, lines = ui.lines + ChatLine(id, HistoryRole.NOTICE, notice),
                                importRequested = true, message = notice, noticeLevel = NoticeLevel.INFO)
                        }
                        is ToolPlan.Commands -> preview(proposed.plan, serial)
                    }
                }
                }
            } catch (e: TimeoutCancellationException) {
                if (generation == serial) {
                    revokePending()
                    fail(ChatProblem(uiText("The message timed out. No changes were made.", "本条消息已超时，未应用更改。")))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation != serial) return@launch
                sentThread?.let { id ->
                    val notice = uiText("The request did not finish. Your schedule was not changed.", "请求未完成，本轮未更改日程。")
                    val noticeId = record(id, HistoryRole.NOTICE, notice)
                    if (generation == serial) ui = ui.copy(lines = ui.lines + ChatLine(noticeId ?: nextLocalId--, HistoryRole.NOTICE, notice))
                }
                if (generation == serial) fail(e)
            }
        }
    }

    private var nextLocalId = -1L
    private suspend fun record(id: Long, role: HistoryRole, text: String): Long? = try {
        history.append(id, role, text)
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }

    private suspend fun preview(plan: AssistantPlan, serial: Long) {
        val thread = conversationId ?: return
        val reason = planReason(plan, ui.plan?.version)
        suspend fun noChanges() {
            val text = reason + "\n" + uiText("This proposal would not change anything.", "提案没有实际变更。")
            val id = record(thread, HistoryRole.NOTICE, text) ?: nextLocalId--
            if (serial == generation) ui = ui.copy(work = AssistantWork.IDLE, plan = plan, reviewAgain = false, eventId = id,
                lines = ui.lines + ChatLine(id, HistoryRole.NOTICE, text), message = text, noticeLevel = NoticeLevel.INFO)
        }
        if (plan.commands.isEmpty()) { noChanges(); return }
        withContext(NonCancellable) {
            when (val result = api.preview(plan.commands)) {
                is PreviewResult.Rejected -> if (serial == generation) ui = ui.copy(work = AssistantWork.IDLE,
                    message = result.message, noticeLevel = NoticeLevel.ERROR)
                is PreviewResult.Ready -> if (serial != generation || serviceEpoch != connections.changes.value) {
                    api.discard(result.proposalId)
                } else if (plan.baseRevision != null && result.baseRevision != plan.baseRevision) {
                    api.discard(result.proposalId)
                    ui = ui.copy(work = AssistantWork.IDLE, reviewAgain = true, plan = ui.plan ?: plan,
                        message = uiText("The schedule changed during planning. Review it again.", "生成方案期间日程已变化，请重新核对。"), noticeLevel = NoticeLevel.WARNING)
                } else if (result.changes.isEmpty()) {
                    api.discard(result.proposalId); noChanges()
                } else {
                    val event = ChatEvent(ProposalStatus.PROPOSED, result.changes, reason)
                    val eventId = try { history.propose(thread, event) }
                        catch (e: Exception) { api.discard(result.proposalId); throw e }
                    if (serial != generation || serviceEpoch != connections.changes.value) {
                        api.discard(result.proposalId)
                        saveEvent(eventId, event.copy(status = ProposalStatus.DISCARDED))
                    } else {
                        val ticket = ApprovalTicket(result.proposalId, plan.version, result.baseRevision, serial)
                        ui = ui.copy(work = AssistantWork.IDLE, plan = plan, ticket = ticket, pending = result, reviewAgain = false, eventId = eventId,
                            enhanced = AssistantApprovalPolicy.enhanced(plan.commands, result.changes, plan.warnings), confirming = false,
                            requestedPreview = eventId.takeIf { ui.reviewAgain },
                            lines = ui.lines + ChatLine(eventId, HistoryRole.NOTICE, event = event), message = null)
                    }
                }
            }
        }
    }

    fun refreshProposal() {
        val plan = ui.plan ?: return
        if (!ui.reviewAgain || ui.work != AssistantWork.IDLE) return
        val tools = PlannerTools(api, ui.page ?: return, ui.grant, clock.millis(), includePageIds = ui.composerId != resumedEditor)
        val serial = ++generation
        ui = ui.copy(work = AssistantWork.REQUEST, message = null)
        job = viewModelScope.launch {
            try {
                val refreshed = withContext(Dispatchers.Default) { tools.recheck(plan) }
                if (generation == serial) preview(refreshed, serial)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (serial == generation) fail(e) }
        }
    }

    fun dismissApproval() { ui = ui.copy(confirming = false) }

    private fun current(ticket: ApprovalTicket): Boolean = ui.work == AssistantWork.IDLE && ui.ticket == ticket &&
        ticket.generation == generation && ticket.planVersion == ui.plan?.version &&
        ticket.proposalId == ui.pending?.proposalId && ticket.baseRevision == ui.pending?.baseRevision && serviceEpoch == connections.changes.value

    fun requestApply(ticket: ApprovalTicket) {
        if (!current(ticket)) return
        if (ui.strictApproval || ui.enhanced) ui = ui.copy(confirming = true) else commit(ticket)
    }

    fun confirm(ticket: ApprovalTicket) {
        if (ui.confirming && current(ticket)) commit(ticket)
    }

    private fun commit(ticket: ApprovalTicket) {
        val ready = checkNotNull(ui.pending)
        val eventId = checkNotNull(ui.eventId)
        val id = ticket.proposalId
        val serial = generation
        val reason = ui.lines.first { it.id == eventId }.event?.reason
        val importId = ui.plan?.commands?.firstNotNullOfOrNull { (it as? PlannerCommand.CourseImport)?.draftId }
        committingThread = checkNotNull(conversationId)
        // Confirmation transfers the proposal from the cancellable turn to its own receipt.
        ui = ui.copy(work = AssistantWork.COMMIT, pending = null, ticket = null, confirming = false)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) {
            val receipt = try { api.commit(id) } catch (_: Exception) { null } finally { api.discard(id) }
            val event = when (receipt) {
                is CommitResult.Applied -> ChatEvent(ProposalStatus.APPLIED, ready.changes, reason)
                is CommitResult.Rejected -> ChatEvent(if (receipt.code == CommitFailure.STALE_PREVIEW) ProposalStatus.STALE else ProposalStatus.FAILED,
                    ready.changes, listOfNotNull(reason, receipt.message).joinToString("\n"))
                null -> ChatEvent(ProposalStatus.FAILED, ready.changes, listOfNotNull(reason,
                    uiText("No save receipt was received. Check your schedule; the request will not be resubmitted.", "未取得保存回执，请核对日程；不会重新提交。")).joinToString("\n"))
            }
            val imported = importId.takeIf { receipt is CommitResult.Applied }
            imported?.let(api::discardCourseImport)
            val stale = event.status == ProposalStatus.STALE
            // Persist the outcome even if the originating composer/permission no longer exists.
            val saved = saveEvent(eventId, event)
            committingThread = null
            if (generation != serial) {
                ui = AssistantState()
                return@withContext
            }
            replaceEvent(eventId, event)
            ui = ui.copy(work = AssistantWork.IDLE, pending = null, plan = ui.plan.takeIf { stale }, reviewAgain = stale, importedDraft = imported,
                message = if (saved) null else if (receipt is CommitResult.Applied)
                    uiText("Changes saved. Their local history record could not be updated; do not apply again.", "更改已保存，但本地历史记录更新失败；请勿重复应用。")
                    else uiText("Could not update the local history record.", "未能更新本地历史记录。"),
                noticeLevel = if (saved) NoticeLevel.INFO else NoticeLevel.WARNING)
        } }
    }

    private suspend fun saveEvent(id: Long, event: ChatEvent): Boolean = try {
        val json = withContext(Dispatchers.Default) { io.github.nakanomk.stacklife.planner.historyJson.encodeToString(event) }
        history.updateEvent(id, json) == 1
    } catch (e: CancellationException) { throw e }
      catch (_: Exception) { false }

    private fun replaceEvent(id: Long, value: ChatEvent) {
        ui = ui.copy(lines = ui.lines.map { if (it.id == id) it.copy(event = value) else it })
    }

    private fun fail(e: Exception) {
        val message = when (e) {
            is SerializationException -> uiText("The model returned JSON that does not match the tool protocol.", "模型返回的 JSON 不符合工具协议。")
            is IllegalArgumentException, is IllegalStateException -> e.message?.take(300) ?: uiText("The model or service configuration does not meet the requirements.", "模型或服务配置不符合要求。")
            else -> uiText("Could not complete the request. Check your service settings and network.", "无法完成此次请求，请检查服务配置与网络。")
        }
        ui = ui.copy(work = AssistantWork.IDLE, message = message, noticeLevel = NoticeLevel.ERROR)
    }

    override fun onCleared() {
        clearTurn()
        drafts.values.forEach { it.dispose() }
    }
}

private fun serviceChanged() = uiText("Service settings changed. This message was not sent. Enter it again.", "服务配置已变更，本条消息未发送。请重新输入。")

private fun planReason(plan: AssistantPlan, previous: Int?) = buildString {
    append(plan.summary)
    if (previous != null) append(uiText("\nReplaces plan $previous.", "\n替代方案 $previous。"))
}

internal fun AssistantPage.contextData(nowMillis: Long, includeIds: Boolean = true) = buildJsonObject {
    put("page", label)
    val zone = (this@contextData as? AssistantPage.Day)?.zone ?: ZoneId.systemDefault()
    val now = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone)
    put("today", now.toLocalDate().toString()); put("now", now.toOffsetDateTime().toString()); put("zone", zone.id)
    if (!includeIds && this@contextData !is AssistantPage.Day) return@buildJsonObject
    when (val p = this@contextData) {
        is AssistantPage.Day -> put("selectedDate", p.date.toString())
        is AssistantPage.Countdown -> put("countdownId", p.id)
        is AssistantPage.Frame -> put("frameId", p.id)
        is AssistantPage.Task -> put("taskId", p.id)
        is AssistantPage.Graph -> { put("graphId", p.id); p.nodeId?.let { put("goalId", it) } }
        is AssistantPage.Week -> { put("termId", p.termId); put("week", p.week) }
        is AssistantPage.CourseDraft -> { put("draftId", p.draftId); put("termId", p.termId) }
        else -> Unit
    }
}

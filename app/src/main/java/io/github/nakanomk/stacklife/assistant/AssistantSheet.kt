package io.github.nakanomk.stacklife.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.nakanomk.stacklife.ReadState
import io.github.nakanomk.stacklife.i18n.uiText
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.appearance.CapsuleScene
import io.github.nakanomk.stacklife.appearance.StackLifeSurface
import io.github.nakanomk.stacklife.appearance.PlannerModalBottomSheet
import io.github.nakanomk.stacklife.appearance.PlannerAlertDialog
import io.github.nakanomk.stacklife.workspace.ActionPill
import io.github.nakanomk.stacklife.appearance.LocalPanelBack
import io.github.nakanomk.stacklife.transitions.PaneMotion
import io.github.nakanomk.stacklife.transitions.PaneOrigins
import io.github.nakanomk.stacklife.transitions.paneOrigin
import io.github.nakanomk.stacklife.transitions.rememberRouteLaunch
import io.github.nakanomk.stacklife.workspace.CheckRow
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.nakanomk.stacklife.markdown.MarkdownComposer
import java.util.UUID
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal val LocalAssistant = staticCompositionLocalOf<AssistantModel?> { null }
internal val LocalRootDraftId = staticCompositionLocalOf<String?> { null }
internal val LocalOpenChatHistory = staticCompositionLocalOf<(AssistantPage) -> Unit> { error("Missing conversation history host") }

@Composable
internal fun AssistantComposer(page: AssistantPage, persistentRoot: Boolean = false) {
    ScopedComposer(page.label, page, if (persistentRoot) null else page, if (persistentRoot) LocalRootDraftId.current else null) { page }
}

@Composable
internal fun AssistantComposer(target: () -> AssistantPage) {
    ScopedComposer(stringResource(R.string.assistant_import_scope), null, null, target = target)
}

@Composable
private fun ScopedComposer(scope: String, page: AssistantPage?, privateScope: AssistantPage?, retainedId: String? = null, target: () -> AssistantPage) {
    val model = LocalAssistant.current ?: return
    val id = retainedId ?: rememberSaveable(privateScope) { UUID.randomUUID().toString() }
    val activity = LocalActivity.current
    val draft = model.draft(id)
    DisposableEffect(model, id) {
        model.composerReturned(id)
        onDispose { if (retainedId == null && activity?.isChangingConfigurations != true) model.composerLeft(id) }
    }
    val blocked by remember(model) { model.state.map { it.page != null || it.work == AssistantWork.COMMIT }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = model.state.value.let { it.page != null || it.work == AssistantWork.COMMIT })
    val active = !blocked && !model.browsingHistory
    LaunchedEffect(draft, active, page) {
        if (active) snapshotFlow { draft.field.text.isNotEmpty() || draft.items.isNotEmpty() }.collect { hasContent ->
            val previousPage = draft.origin ?: draft.composerPage
            if (!hasContent && previousPage != null && previousPage != page) draft.grant = Disclosure.All
            draft.origin = if (hasContent) draft.origin ?: page else null
            draft.composerPage = page
        }
    }
    val openHistory = LocalOpenChatHistory.current
    MessageEditor(model, draft, draft.origin?.scopeName() ?: scope, { model.submitLocal(id, target) },
        active = active, keepField = true, openHistory = { openHistory(page ?: AssistantPage.Terms) })
}

// BiliPai AppCompactInputField.kt (5893c2c, GPL-3.0): separate text and action slots.
// Keep the original single-line capsule's radius as the native multiline field grows.
@Composable
internal fun MessageEditor(model: AssistantModel, draft: ChatDraft, scope: String, onSend: () -> Unit,
    active: Boolean = true, openHistory: (() -> Unit)? = null, tagPrefix: String = "assistant", historyOrigin: Modifier = Modifier,
    keepField: Boolean = false, recipient: ServiceProfile? = null, changeGrant: (Disclosure) -> Unit = { draft.grant = it }) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val haptics = LocalHapticFeedback.current
    var editing by remember { mutableStateOf(false) }
    val grant = draft.grant
    val scopeHint = grantSummary(grant)
    var choosing by remember(draft, active) { mutableStateOf(false) }
    var energyDates by remember(draft, active) { mutableStateOf(false) }
    val sendable = active && draft.sendable
    val needRecipient = sendable || choosing
    val epoch by model.connections.changes.collectAsStateWithLifecycle()
    val lookup by key(model.connections, recipient, epoch, needRecipient) {
        produceState<ReadState<ServiceProfile?>>(if (recipient == null) ReadState.Loading else ReadState.Loaded(recipient)) {
            if (recipient == null && needRecipient) value = try { ReadState.Loaded(model.connections.profile()) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: IllegalStateException) { ReadState.ReadFailed }
        }
    }
    val destination = when (val result = lookup) {
        is ReadState.Loaded -> result.value?.origin ?: stringResource(R.string.assistant_not_connected)
        ReadState.Loading -> stringResource(R.string.assistant_loading_settings)
        ReadState.ReadFailed -> stringResource(R.string.assistant_settings_unavailable)
    }
    val disclosure = stringResource(R.string.assistant_send_scope, scopeHint, destination)
    val canSend = sendable && lookup is ReadState.Loaded
    if (choosing && active) PlannerAlertDialog(onDismissRequest = { choosing = false },
        title = { Text(stringResource(R.string.assistant_edit_scope)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(destination)
            Text(stringResource(R.string.assistant_draft_scope, scope))
            ScopeChoices(grant, changeGrant)
            EnergyScopeChoice(draft, grant, (lookup as? ReadState.Loaded)?.value, epoch, changeGrant, startWithDates = energyDates)
        } }, confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.ui_ok)) } })
    DisposableEffect(draft, focus, keyboard) {
        onDispose {
            if (editing) {
                focus.clearFocus(force = true)
                keyboard?.hide()
            }
        }
    }
    val solidBorder = when {
        active && editing -> BorderStroke(1.5.dp, colors.primary)
        colors.surface.luminance() < .5f -> BorderStroke(1.dp, colors.outline)
        else -> null
    }
    val fieldDescription = stringResource(R.string.assistant_message_field, scope)
    val submit: () -> Unit = {
        if (canSend) {
            draft.displayedServiceEpoch = epoch
            keyboard?.hide()
            focus.clearFocus()
            haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
            onSend()
        }
    }
    val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
    val singleLine = maxOf(48.dp, lineHeight + 16.dp)
    Column(if (active) Modifier.testTag("$tagPrefix-composer") else Modifier.clearAndSetSemantics {}) {
        if (active) DraftAttachmentStrip(model.attachments, draft)
        StackLifeSurface(CapsuleScene.ASSISTANT, Modifier.fillMaxWidth(), colors.surfaceContainerHigh,
            shape = RoundedCornerShape(singleLine / 2), solidBorder = solidBorder) {
            Row(Modifier.fillMaxWidth().heightIn(min = singleLine), verticalAlignment = Alignment.CenterVertically) {
                val button = Modifier.align(Alignment.Bottom).size(48.dp)
                if (openHistory != null) IconButton(onClick = { keyboard?.hide(); openHistory() }, enabled = active,
                    modifier = historyOrigin.then(button).testTag("assistant-history")) {
                    Icon(painterResource(R.drawable.ic_history), stringResource(R.string.assistant_history), Modifier.size(24.dp), tint = colors.onSurfaceVariant)
                }
                val field = Modifier.weight(1f).padding(start = if (openHistory == null) 16.dp else 0.dp, top = 8.dp, bottom = 8.dp)
                val placeholder: @Composable () -> Unit = {
                    Text(stringResource(R.string.assistant_message_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                }
                if (active || keepField) {
                    val label = if (active) Modifier.testTag("$tagPrefix-input").semantics { contentDescription = fieldDescription } else Modifier
                    MarkdownComposer(draft.field, field.then(label).onFocusChanged { editing = it.isFocused }, submit, placeholder, enabled = active)
                } else Box(field) { placeholder() }
                AttachmentMenu(model.connections, draft, active, tagPrefix, button, changeGrant) { dates -> energyDates = dates; choosing = true }
                IconButton(onClick = submit, enabled = canSend, modifier = button.testTag("$tagPrefix-send"),
                    colors = IconButtonDefaults.iconButtonColors(contentColor = colors.primary)) {
                    Icon(painterResource(R.drawable.ic_assistant_send), stringResource(R.string.assistant_send, disclosure), Modifier.size(24.dp))
                }
            }
        }
    }
}


private sealed interface AssistantPanel {
    data object Chat : AssistantPanel
    data class History(val fallback: AssistantPage) : AssistantPanel
    data class Thread(val fallback: AssistantPage, val id: Long) : AssistantPanel
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantPanels(model: AssistantModel, history: AssistantPage?, configuring: Boolean,
    onCloseHistory: () -> Unit, onSettings: () -> Unit, onImport: () -> Unit) {
    val state = model.state.collectAsStateWithLifecycle()
    // The activity hosts the window, not the transcript. Only a change of
    // visibility or commit protection needs to recompose the sheet's caller.
    val chatOpen by remember(state) { derivedStateOf { state.value.page != null } }
    val canDismiss by remember(state) { derivedStateOf { state.value.work != AssistantWork.COMMIT } }
    SideEffect { model.browsingHistory = history != null }
    var selected by rememberSaveable(history) { mutableStateOf<Long?>(null) }
    if (history == null && !chatOpen) return
    val origins = remember { PaneOrigins() }
    val paneState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    if (configuring) return
    val thread = selected
    val panel = when {
        history == null -> AssistantPanel.Chat
        thread == null -> AssistantPanel.History(history)
        else -> AssistantPanel.Thread(history, thread)
    }
    val previous = when (panel) {
        is AssistantPanel.Thread -> AssistantPanel.History(panel.fallback)
        is AssistantPanel.History -> AssistantPanel.Chat.takeIf { chatOpen }
        AssistantPanel.Chat -> null
    }
    val back: () -> Unit = {
        when (panel) {
            is AssistantPanel.Thread -> { model.leaveDraft("history:${panel.id}"); selected = null }
            is AssistantPanel.History -> onCloseHistory()
            AssistantPanel.Chat -> model.close()
        }
    }
    PlannerModalBottomSheet(back, nested = previous != null, onNestedBack = back,
        canDismiss = canDismiss) {
        val threads = if (history != null) remember(model) { model.history.observeConversations() }
            .collectAsStateWithLifecycle(initialValue = null).value else null
        PaneMotion(panel, origins, depth = { when (it) {
            AssistantPanel.Chat -> 0; is AssistantPanel.History -> 1; is AssistantPanel.Thread -> 2
        } }, originKey = { when (it) {
            AssistantPanel.Chat -> "chat"; is AssistantPanel.History -> "history"; is AssistantPanel.Thread -> "thread:${it.id}"
        } }, parent = previous.takeIf { canDismiss }, onBack = back, modifier = Modifier.fillMaxSize()) { shown ->
            when (shown) {
                AssistantPanel.Chat -> paneState.SaveableStateProvider("chat") { ChatPanel(model, state.value, shown == panel, origins, onSettings, onImport) }
                else -> {
                    val id = (shown as? AssistantPanel.Thread)?.id
                    val fallback = if (shown is AssistantPanel.Thread) shown.fallback else (shown as AssistantPanel.History).fallback
                    ConversationHistoryPane(model, fallback, id, origins, threads, paneState, shown == panel, onThread = {
                        if (it == null && id != null) model.leaveDraft("history:$id")
                        selected = it
                    },
                        onBack = LocalPanelBack.current ?: back,
                        onSettings = onSettings, onClose = onCloseHistory)
                }
            }
        }
    }
}

@Composable
private fun ChatPanel(model: AssistantModel, ui: AssistantState, active: Boolean, origins: PaneOrigins, onSettings: () -> Unit, onImport: () -> Unit) {
    val page = ui.page ?: return
    val openHistory = LocalOpenChatHistory.current
    var options by remember(page) { mutableStateOf(false) }
    val service = ui.profile
    val ready = ui.pending
    val severity = when {
        ui.message != null -> ui.noticeLevel
        ready != null || service == null && ui.work != AssistantWork.LOADING -> NoticeLevel.WARNING
        else -> NoticeLevel.INFO
    }
    val help = ui.message ?: when {
        ui.work == AssistantWork.LOADING -> stringResource(R.string.assistant_loading_settings)
        service == null -> stringResource(R.string.assistant_offline_help)
        ready != null -> stringResource(R.string.assistant_proposal_help)
        else -> stringResource(R.string.assistant_privacy_help)
    }
    var noticeOpen by remember(page) { mutableStateOf(false) }
    val noticeDescription = stringResource(R.string.assistant_notice_description, severity.label)
    val noticeState = stringResource(if (noticeOpen) R.string.assistant_expanded else R.string.assistant_collapsed)
    val canChangeGrant = service != null && !ui.importRequested && ui.work == AssistantWork.IDLE
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val tint = when (severity) {
        NoticeLevel.INFO -> if (dark) Color(0xFF0C2D6B) else Color(0xFFDDF4FF)
        NoticeLevel.WARNING -> if (dark) Color(0xFF4B2900) else Color(0xFFFFF8C5)
        NoticeLevel.ERROR -> if (dark) Color(0xFF67060C) else Color(0xFFFFEBE9)
    }
    val ink = when (severity) {
        NoticeLevel.INFO -> if (dark) Color(0xFFA5D6FF) else Color(0xFF0550AE)
        NoticeLevel.WARNING -> if (dark) Color(0xFFF2CC60) else Color(0xFF7D4E00)
        NoticeLevel.ERROR -> if (dark) Color(0xFFFFC1BA) else Color(0xFFA40E26)
    }
    val draft = ui.composerId?.let(model::draft) ?: return
    val ticket = ui.ticket
    if (active && ui.confirming && ticket != null) PlannerAlertDialog(onDismissRequest = model::dismissApproval,
        title = { Text(stringResource(R.string.assistant_confirm_version, ticket.planVersion)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(if (ui.enhanced) R.string.assistant_enhanced_review else R.string.assistant_review_only))
            Text(ui.plan?.summary.orEmpty())
        } }, dismissButton = { TextButton(onClick = model::dismissApproval) { Text(stringResource(R.string.assistant_cancel)) } },
        confirmButton = { TextButton(onClick = { model.confirm(ticket) }, modifier = Modifier.testTag("assistant-confirm-apply")) {
            Text(stringResource(R.string.assistant_apply))
        } })
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 4.dp).testTag("assistant-sheet")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.assistant_page_title, page.label), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(page.scopeName(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { noticeOpen = !noticeOpen }, modifier = Modifier.size(48.dp).testTag("assistant-notice")
                    .semantics {
                        contentDescription = noticeDescription
                        stateDescription = noticeState
                    }) {
                    Surface(shape = CircleShape, color = tint, contentColor = ink) {
                        Box(Modifier.sizeIn(minWidth = 28.dp, minHeight = 28.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                            Text("!", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
                TextButton(onClick = LocalPanelBack.current ?: model::close, enabled = ui.work != AssistantWork.COMMIT) { Text(stringResource(R.string.assistant_close)) }
            }
            if (service != null) Text("${service.origin} · ${service.model}", style = MaterialTheme.typography.labelMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            if (noticeOpen) {
                Column(Modifier.fillMaxWidth().weight(if (options) 1.6f else 0.9f, fill = false).verticalScroll(rememberScrollState()).testTag("assistant-notice-scroll")) {
                    Surface(Modifier.fillMaxWidth().testTag("assistant-notice-details"), shape = MaterialTheme.shapes.small,
                        color = tint, contentColor = ink) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(severity.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                if (canChangeGrant) TextButton(onClick = { options = !options }) {
                                    Text(stringResource(if (options) R.string.assistant_hide_scope else R.string.assistant_edit_scope))
                                }
                            }
                            if (!options || !canChangeGrant) {
                                Text(help, style = MaterialTheme.typography.bodyMedium)
                                if (service != null) Text(grantSummary(ui.grant), style = MaterialTheme.typography.bodyMedium)
                                CheckRow(stringResource(R.string.assistant_strict_approval), ui.strictApproval) {
                                    model.setStrictApproval(!ui.strictApproval)
                                }
                            }
                        }
                    }
                    if (options && canChangeGrant) {
                        ScopeChoices(ui.grant, model::setGrant)
                        val epoch by model.connections.changes.collectAsStateWithLifecycle()
                        EnergyScopeChoice(draft, ui.grant, service, epoch, model::setGrant)
                    }
                }
            }
            ChatMessages(ui.lines, model.attachments, Modifier.weight(1f), "assistant-scroll",
                emptyText = when {
                    ui.work == AssistantWork.LOADING -> stringResource(R.string.assistant_loading_settings)
                    service == null -> stringResource(R.string.assistant_not_connected)
                    else -> stringResource(R.string.assistant_empty_hint)
                }, live = true, requestedLine = ui.requestedPreview, reattach = if (active && canChangeGrant) ({ draft.add(listOf(AttachmentSource.SavedImage(it))) }) else null) { line ->
                if (active && line.id == ui.eventId && ui.work == AssistantWork.IDLE) {
                    if (ready != null && ticket != null) FlowRow {
                        TextButton(onClick = model::cancel) { Text(stringResource(R.string.assistant_discard)) }
                        ActionPill(stringResource(R.string.assistant_apply), { model.requestApply(ticket) }, Modifier.testTag("assistant-apply"), prominent = true)
                    } else if (ui.reviewAgain) FlowRow {
                        TextButton(onClick = model::cancel) { Text(stringResource(R.string.assistant_discard)) }
                        ActionPill(stringResource(R.string.assistant_preview_again), model::refreshProposal)
                    }
                }
            }
            if (ui.work == AssistantWork.IDLE && ui.plan != null && ready == null &&
                ui.lines.none { it.id == ui.eventId && it.event != null }) FlowRow {
                TextButton(onClick = model::cancel) { Text(stringResource(R.string.assistant_discard)) }
                if (ui.reviewAgain) ActionPill(stringResource(R.string.assistant_preview_again), model::refreshProposal)
            }
            ui.message?.takeIf { !noticeOpen && (severity != NoticeLevel.INFO || ui.importRequested) }?.let {
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    .testTag("assistant-status"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(severity.label, color = ink, style = MaterialTheme.typography.labelLarge)
                    Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
            }
            when {
                ui.work == AssistantWork.LOADING -> Unit
                service == null -> {
                    val launch = rememberRouteLaunch("model")
                    ActionPill(stringResource(R.string.assistant_configure_service),
                        { launch.open { model.leaveForConfiguration(); onSettings() } }, launch.modifier, prominent = true)
                }
                ui.work == AssistantWork.COMMIT -> Text(stringResource(R.string.assistant_saving))
                ui.work == AssistantWork.REQUEST -> Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp))
                    Text(stringResource(R.string.assistant_processing), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    TextButton(onClick = model::cancel) { Text(stringResource(R.string.assistant_cancel_request)) }
                }
                ui.importRequested -> Row {
                    val launch = rememberRouteLaunch("course-import")
                    ActionPill(stringResource(R.string.assistant_cancel), model::cancel)
                    ActionPill(stringResource(R.string.assistant_open_importer),
                        { launch.open { model.close(); onImport() } }, launch.modifier, prominent = true)
                }
                else -> MessageEditor(model, draft, page.scopeName(), model::send, active = active, openHistory = { openHistory(page) },
                    historyOrigin = Modifier.paneOrigin(origins, "history"), recipient = service, changeGrant = model::setGrant)
            }
        }
}


@Composable
private fun grantSummary(grant: Disclosure): String {
    if (grant == Disclosure.All) return stringResource(R.string.assistant_scope_all)
    val separator = stringResource(R.string.assistant_list_separator)
    val areas = buildList {
        if (grant.currentPage) add(stringResource(R.string.assistant_current_page))
        for (area in grant.extra) add(area.label)
    }
    val fields = buildList {
        if (grant.notes) add(stringResource(R.string.assistant_notes))
        if (grant.reasons) add(stringResource(R.string.assistant_reasons))
        if (grant.courseDetails) add(stringResource(R.string.assistant_classes))
        if (grant.steps) add(uiText("Task steps", "任务步骤"))
        when (val energy = grant.energy) {
            EnergyDisclosure.AnyDates -> add(uiText("Energy summaries (up to 28 days per query)", "精力摘要（每次最多 28 天）"))
            is EnergyDisclosureRange -> add("${energy.from}–${energy.through} (${energy.zoneId}) · " + uiText("energy summary", "精力摘要"))
            null -> Unit
        }
    }
    return stringResource(R.string.assistant_scope_summary, if (areas.isEmpty()) stringResource(R.string.assistant_none) else areas.joinToString(separator),
        if (fields.isEmpty()) stringResource(R.string.assistant_none) else fields.joinToString(separator))
}

@Composable
private fun ScopeChoices(grant: Disclosure, change: (Disclosure) -> Unit) {
    FlowRow {
        TextButton({ change(Disclosure.All) }, enabled = grant != Disclosure.All, modifier = Modifier.testTag("assistant-scope-all")) {
            Text(uiText("Select all", "全选"))
        }
        TextButton({ change(Disclosure.None) }, enabled = grant != Disclosure.None, modifier = Modifier.testTag("assistant-scope-none")) {
            Text(uiText("Select none", "全不选"))
        }
        TextButton({ change(Disclosure()) }, enabled = grant != Disclosure()) { Text(uiText("Current page only", "仅当前页")) }
    }
    CheckRow(stringResource(R.string.assistant_share_notes), grant.notes) { change(grant.copy(notes = !grant.notes)) }
    CheckRow(stringResource(R.string.assistant_share_reasons), grant.reasons) { change(grant.copy(reasons = !grant.reasons)) }
    CheckRow(stringResource(R.string.assistant_share_classes), grant.courseDetails) { change(grant.copy(courseDetails = !grant.courseDetails)) }
    CheckRow(uiText("Send steps of authorized items", "发送已授权事项的步骤"), grant.steps) { change(grant.copy(steps = !grant.steps)) }
    ReadArea.entries.forEach { area -> CheckRow(area.label, area in grant.extra) {
        change(grant.copy(extra = if (area in grant.extra) grant.extra - area else grant.extra + area, currentPage = false))
    } }
}

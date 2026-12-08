package io.github.nakanomk.stacklife.assistant

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.nakanomk.stacklife.R
import io.github.nakanomk.stacklife.ReadState
import io.github.nakanomk.stacklife.appearance.PlannerAlertDialog
import io.github.nakanomk.stacklife.appearance.PlannerDropdownMenu
import io.github.nakanomk.stacklife.i18n.uiText
import kotlinx.coroutines.CancellationException

private enum class AttachmentKind(val label: Int, val icon: Int) {
    Photos(R.string.chat_pick_images, R.drawable.ic_wallpaper),
    Document(R.string.chat_pick_document, R.drawable.ic_document),
}

@Composable
internal fun AttachmentMenu(connections: ConnectionStore, draft: ChatDraft, active: Boolean, prefix: String, modifier: Modifier,
    changeGrant: (Disclosure) -> Unit, onEditScope: (energyDates: Boolean) -> Unit) {
    val epoch = draft.pickerEpoch
    key(draft, epoch) {
        var open by remember(active) { mutableStateOf(false) }
        val photos = rememberLauncherForActivityResult(remember { PickMultipleVisualMedia(MAX_CHAT_ATTACHMENTS) }) {
            draft.receivePicker(epoch, it, active, document = false)
        }
        val document = rememberLauncherForActivityResult(remember { OpenDocument() }) {
            draft.receivePicker(epoch, listOfNotNull(it), active, document = true)
        }
        Box(modifier) {
            IconButton(onClick = { open = true }, enabled = active, modifier = Modifier.fillMaxSize().testTag("$prefix-attach")) {
                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.chat_message_options), Modifier.size(24.dp))
            }
            if (open) {
                val recipient by produceState<ReadState<ServiceProfile?>>(ReadState.Loading, connections) {
                    value = try { ReadState.Loaded(connections.profile()) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { ReadState.ReadFailed }
                }
                val profile = (recipient as? ReadState.Loaded)?.value
                var help by remember { mutableStateOf<AttachmentKind?>(null) }
                val explaining = help
                // Swap windows, rather than capturing the transcript or opening another popup over the menu.
                if (explaining == null) PlannerDropdownMenu(expanded = true, onDismissRequest = { open = false }) {
                    AttachmentChoice(AttachmentKind.Photos, "$prefix-pick-photos", onHelp = { help = AttachmentKind.Photos }) {
                        open = false
                        draft.launchPicker { photos.launch(PickVisualMediaRequest.Builder().setMediaType(PickVisualMedia.ImageOnly).setOrderedSelection(true).build()) }
                    }
                    AttachmentChoice(AttachmentKind.Document, "$prefix-pick-document", enabled = recipient is ReadState.Loaded,
                        onHelp = { help = AttachmentKind.Document }) {
                        open = false
                        draft.launchPicker(profile) { document.launch(documentMimeTypes(profile.acceptsPdf)) }
                    }
                    DropdownMenuItem(text = { Text(uiText("Share task steps", "分享任务步骤")) },
                        trailingIcon = { Checkbox(draft.grant.steps, null) }, onClick = {
                            open = false; changeGrant(draft.grant.copy(steps = !draft.grant.steps))
                        }, modifier = Modifier.testTag("$prefix-share-steps"))
                    DropdownMenuItem(text = { Text(uiText("Daily energy summary…", "每日精力摘要…")) },
                        enabled = profile != null, leadingIcon = { Icon(painterResource(R.drawable.ic_symbol_bolt), null) },
                        onClick = { open = false; onEditScope(true) }, modifier = Modifier.testTag("$prefix-energy-summary"))
                    DropdownMenuItem(text = { Text(stringResource(R.string.assistant_edit_scope)) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_settings), null) },
                        onClick = { open = false; onEditScope(false) }, modifier = Modifier.testTag("$prefix-edit-scope"))
                } else {
                    val body = when (explaining) {
                        AttachmentKind.Photos -> R.string.chat_image_limits
                        AttachmentKind.Document -> when (recipient) {
                            ReadState.Loading -> R.string.chat_reading_capabilities
                            ReadState.ReadFailed -> R.string.chat_recipient_unavailable
                            is ReadState.Loaded -> if (profile.acceptsPdf) R.string.chat_document_pdf_limits else R.string.chat_document_text_limits
                        }
                    }
                    PlannerAlertDialog(onDismissRequest = { help = null }, title = { Text(stringResource(explaining.label)) },
                        text = { Text(stringResource(body), Modifier.verticalScroll(rememberScrollState())) },
                        confirmButton = { TextButton(onClick = { help = null }) { Text(stringResource(R.string.ui_ok)) } })
                }
            }
        }
    }
}

@Composable
private fun AttachmentChoice(kind: AttachmentKind, tag: String, enabled: Boolean = true, onHelp: () -> Unit, onPick: () -> Unit) {
    val title = stringResource(kind.label)
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        DropdownMenuItem(text = { Text(title) }, leadingIcon = { Icon(painterResource(kind.icon), null) },
            onClick = onPick, enabled = enabled, modifier = Modifier.weight(1f).testTag(tag))
        IconButton(onClick = onHelp, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_info), stringResource(R.string.setting_info, title), Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

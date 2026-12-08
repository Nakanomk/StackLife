package io.github.nakanomk.stacklife

import androidx.compose.ui.res.stringResource

import android.os.Bundle
import android.content.Intent
import io.github.nakanomk.stacklife.i18n.LocalizedActivity
import io.github.nakanomk.stacklife.i18n.AppLocales
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import io.github.nakanomk.stacklife.appearance.WallpaperHost
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import io.github.nakanomk.stacklife.about.AppDiagnostics
import io.github.nakanomk.stacklife.about.HelpAboutScreen
import io.github.nakanomk.stacklife.updates.AppUpdates
import io.github.nakanomk.stacklife.updates.RELEASE_PACKAGE
import io.github.nakanomk.stacklife.updates.UpdateScreen
import io.github.nakanomk.stacklife.archive.BackupScreen
import io.github.nakanomk.stacklife.archive.FullBackup
import io.github.nakanomk.stacklife.archive.label
import io.github.nakanomk.stacklife.courses.*
import io.github.nakanomk.stacklife.countdown.*
import io.github.nakanomk.stacklife.assistant.*
import io.github.nakanomk.stacklife.appearance.LocalPlannerGlassAllowed
import io.github.nakanomk.stacklife.appearance.AppearanceEditor
import io.github.nakanomk.stacklife.appearance.LocalAppearance
import io.github.nakanomk.stacklife.appearance.LocalMotionEnabled
import io.github.nakanomk.stacklife.transitions.*
import io.github.nakanomk.stacklife.appearance.LocalGlassLight
import io.github.nakanomk.stacklife.appearance.PlannerPopupHost
import io.github.nakanomk.stacklife.appearance.rememberGlassLight
import io.github.nakanomk.stacklife.graphs.GraphEditorRoute
import io.github.nakanomk.stacklife.graphs.GraphsRoute
import io.github.nakanomk.stacklife.notes.LocalOpenNote
import io.github.nakanomk.stacklife.notes.NoteEditorKey
import io.github.nakanomk.stacklife.notes.NoteEditorScreen
import io.github.nakanomk.stacklife.markdown.LocalMarkdownReadCache
import io.github.nakanomk.stacklife.markdown.MarkdownReadCache
import io.github.nakanomk.stacklife.planner.*
import io.github.nakanomk.stacklife.reminders.ReminderTarget
import io.github.nakanomk.stacklife.reminders.reminderTarget
import io.github.nakanomk.stacklife.settings.SettingsScreen
import io.github.nakanomk.stacklife.settings.WallpaperSettingsOrigin
import io.github.nakanomk.stacklife.i18n.uiText
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import io.github.nakanomk.stacklife.today.*
import io.github.nakanomk.stacklife.workspace.*
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

class MainActivity : LocalizedActivity() {
    private var reminder by mutableStateOf<ReminderTarget?>(null)
    private var widgetToday by mutableStateOf(false)
    private fun readTarget(intent: Intent) {
        reminder = intent.reminderTarget()
        widgetToday = intent.action == Intent.ACTION_VIEW && intent.dataString == "stacklife://today"
    }
    private val appUpdates: AppUpdates? by lazy(LazyThreadSafetyMode.NONE) {
        if (packageName == RELEASE_PACKAGE) (application as StackLifeApplication).updates else null
    }
    override fun onResume() {
        super.onResume()
        appUpdates?.enterForeground()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readTarget(intent)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppDiagnostics.bind(this)
        val planner = (application as StackLifeApplication).planner
        readTarget(intent)
        setContent {
            val delivered = reminder
            val openToday = widgetToday
            StackLifeApp(viewModel { WorkspaceViewModel(planner) }, firstRunGuide = true, updates = appUpdates,
                backup = (application as StackLifeApplication).backup, reminder = delivered, widgetToday = openToday, onReminderHandled = {
                    if (reminder === delivered && widgetToday == openToday) {
                        widgetToday = false
                        reminder = null
                        setIntent(Intent(intent).setData(null))
                    }
                })
        }
    }
}

@Serializable @SerialName("io.github.nakanomk.stacklife.Workbench") internal data object Home : NavKey
@Serializable internal data class TaskDetail(val id: String) : NavKey
@Serializable private data class EditTask(val id: String, val frameId: String? = null, val revision: Long? = null) : NavKey
@Serializable private data class CountDetail(val id: String) : NavKey
@Serializable private data class CountEdit(val id: String? = null, val seed: CountdownSeed? = null) : NavKey
@Serializable private data class SourceOccurrence(val link: GraphLink.Occurrence) : NavKey
@Serializable private data class FrameDetail(val id: String, val generated: Boolean = false) : NavKey
@Serializable private data class Feature(val destination: Destination) : NavKey
@Serializable private data object Guidance : NavKey
@Serializable private data object Preferences : PageSwipeBackRoute
@Serializable private data class EnergyHistory(val dateEpochDay: Long) : PageSwipeBackRoute
@Serializable private data object HelpAbout : PageSwipeBackRoute
@Serializable private data object Updates : PageSwipeBackRoute
@Serializable private data object Backups : NavKey
@Serializable private data class EditAppearance(val group: String, val startAtWallpaper: Boolean = false) : NavKey
@Serializable private data object ModelConnection : NavKey
@Serializable private data object AddTask : NavKey
@Serializable private data object CreateFrame : NavKey
@Serializable private data object ImportCourses : NavKey
@Serializable private data class RemoveTerm(val id: String, val source: String = SchoolImports.default.id) : NavKey
@Serializable private data class GraphEditor(val id: String) : NavKey

private fun NavKey.motionKey(): String = when (this) {
    Home -> "home"
    is TaskDetail -> "task:$id"
    is FrameDetail -> if (generated) "generated-frame" else "frame:$id"
    is EditTask -> "edit:$id"
    is CountDetail -> "countdown:$id"
    is CountEdit -> id?.let { "countdown:edit:$it" } ?: "countdown:new"
    is SourceOccurrence -> "source:" + link.storageKey()
    is NoteEditorKey -> "note:$draftId"
    is SlotEditorKey -> origin
    is GraphEditor -> "graph:$id"
    is EditAppearance -> if (startAtWallpaper) WallpaperSettingsOrigin else "appearance:$group"
    is RemoveTerm -> "remove-term:$id:$source"
    is Feature -> "feature:${destination.key}"
    Guidance -> "guidance"
    Preferences -> "settings"
    is EnergyHistory -> "energy"
    HelpAbout -> "about"
    Updates -> "updates"
    Backups -> "backup"
    ModelConnection -> "model"
    AddTask -> "add-task"
    CreateFrame -> "create-frame"
    ImportCourses -> "course-import"
    else -> error("Unknown planner entry: ${this::class}")
}

@Composable
internal fun SourcePanel(model: WorkspaceViewModel, link: GraphLink, content: @Composable (SourceView) -> Unit) {
    val state by remember(model, link) { model.read<SourceView>(PlannerQuery.Source(link)) }.collectAsStateWithLifecycle(ReadState.Loading)
    ReadPanel(state, content)
}

@Composable
internal fun StackLifeApp(model: WorkspaceViewModel, assistantModel: AssistantModel? = null,
    initialDetail: DetailTarget? = null, onDetailBack: () -> Unit = {}, reminder: ReminderTarget? = null,
    firstRunGuide: Boolean = false, updates: AppUpdates? = null, assistantPreference: AssistantPreference? = null,
    backup: FullBackup? = null, widgetToday: Boolean = false, onReminderHandled: () -> Unit = {}) {
    val app = LocalContext.current.applicationContext as StackLifeApplication
    val assistant = assistantModel ?: viewModel { AssistantModel(model.planner, app.connections, app.chat, app.history, app.attachments, app.backgrounds::collect, app.assistantSessions) }
    val assistantSettings = assistantPreference ?: app.assistantPreference
    val assistantEnabled = assistantSettings.enabled
    LaunchedEffect(assistant, assistantEnabled) { assistant.setEnabled(assistantEnabled) }
    val restored = backup?.lastRestore?.collectAsStateWithLifecycle()?.value
    val entryRevision by rememberSaveable { mutableLongStateOf(backup?.lastRestore?.value?.revision ?: -1L) }
    val activity = LocalActivity.current
    var seenRestore by rememberSaveable { mutableLongStateOf(backup?.lastRestore?.value?.revision ?: -1L) }
    val settings by model.settings.collectAsStateWithLifecycle()
    ReadPanel(settings) { preferences ->
        StackLifeTheme(preferences.appearance) {
            val messages = remember { SnackbarHostState() }
            LaunchedEffect(model) { model.notices.collect { messages.showSnackbar(it) } }
            LaunchedEffect(restored) {
                if (restored != null && restored.revision != seenRestore) {
                    model.forgetRestoredWorkspace()
                    if (android.os.Build.VERSION.SDK_INT < 33 && activity != null &&
                        activity.resources.configuration.locales[0] != AppLocales.sync(activity)) {
                        activity.recreate()
                        return@LaunchedEffect
                    }
                    seenRestore = restored.revision
                    messages.showSnackbar(restored.label())
                }
            }
            Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                Box {
                    CompositionLocalProvider(LocalAssistant provides assistant.takeIf { assistantEnabled }, LocalPlannerGlassAllowed provides true,
                        LocalMarkdownReadCache provides remember { MarkdownReadCache() },
                        LocalGlassLight provides rememberGlassLight()) {
                        key(restored?.revision) {
                            PlannerNavigation(model, assistant, assistantSettings, preferences,
                                initialDetail.takeIf { restored == null || restored.revision == entryRevision }, onDetailBack,
                                reminder, onReminderHandled, messages, firstRunGuide, updates, backup, widgetToday)
                        }
                    }
                    SnackbarHost(messages, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().imePadding().padding(12.dp))
                }
            }
        }
    }
}

@Composable
private fun PlannerNavigation(model: WorkspaceViewModel, assistant: AssistantModel, assistantSettings: AssistantPreference, preferences: PolicyView,
    initialDetail: DetailTarget?, onDetailBack: () -> Unit, reminder: ReminderTarget?, onReminderHandled: () -> Unit, messages: SnackbarHostState,
    firstRunGuide: Boolean, updates: AppUpdates?, backup: FullBackup?, widgetToday: Boolean) {
    val start: NavKey = when (initialDetail?.kind) {
        "task" -> TaskDetail(initialDetail.id)
        "frame" -> FrameDetail(initialDetail.id)
        else -> Home
    }
    val stack = rememberNavBackStack(start)
    var selectedDate by rememberSaveable { mutableStateOf<Long?>(null) }
    var revealIdentity by rememberSaveable { mutableStateOf<String?>(null) }
    val revealKey = remember(revealIdentity) { revealIdentity?.let { Json.decodeFromString<OccurrenceKey>(it) } }
    var occurrenceVisit by rememberSaveable { mutableLongStateOf(0L) }
    var todayVisit by rememberSaveable { mutableIntStateOf(0) }
    val returnToNow = { selectedDate = null; revealIdentity = null; todayVisit++; Unit }
    var destination by rememberSaveable { mutableStateOf(preferences.appearance.start) }
    var courseSelection by rememberSaveable { mutableStateOf(CourseSelection()) }
    val origins = remember { RouteOrigins() }
    val back = {
        if (stack.size > 1) {
            if (!origins.interceptPop(stack.last().motionKey())) origins.pop(stack.removeAt(stack.lastIndex).motionKey())
        }
        else if (initialDetail != null) onDetailBack()
        Unit
    }
    val navigate: (NavKey) -> Unit = { key -> origins.navigate(stack, key, NavKey::motionKey) }
    val openSource: (GraphLink) -> Unit = { link -> navigate(when (link) {
        is GraphLink.Task -> TaskDetail(link.taskId)
        is GraphLink.Occurrence -> SourceOccurrence(link)
    }) }
    val pages = rememberSaveableStateHolder()
    var frames by rememberSaveable { mutableStateOf(false) }
    var courseScope by remember { mutableStateOf<AssistantPage>(AssistantPage.Terms) }
    val local = deviceDay()
    val date = selectedDate?.let(LocalDate::ofEpochDay) ?: local.date
    fun featureScope(page: Destination): AssistantPage = when (page) {
        Destination.TODAY -> AssistantPage.Day(date, local.zone)
        Destination.WORKSPACE -> if (frames) AssistantPage.Frames else AssistantPage.Queue
        Destination.GRAPHS -> AssistantPage.Graphs
        Destination.COURSES -> courseScope
        Destination.COUNTDOWN -> AssistantPage.Countdowns
    }
    var offerGuide by rememberSaveable { mutableStateOf(firstRunGuide && initialDetail == null && reminder == null && !widgetToday && preferences.onboardingVersion == 0) }
    LaunchedEffect(offerGuide) { if (offerGuide) { offerGuide = false; if (stack.last() == Home) navigate(Guidance) } }
    var widgetCourseKey by rememberSaveable { mutableStateOf<String?>(null) }
    val notifications = rememberCoroutineScope()
    LaunchedEffect(reminder, widgetToday) {
        if (widgetToday) {
            while (stack.size > 1) origins.pop(stack.removeAt(stack.lastIndex).motionKey())
            widgetCourseKey = null
            returnToNow()
            if (Destination.TODAY in preferences.appearance.visible) { destination = Destination.TODAY; occurrenceVisit++ }
            else navigate(Feature(Destination.TODAY))
            onReminderHandled()
            return@LaunchedEffect
        }
        val target = reminder ?: return@LaunchedEffect
        val zone = ZoneId.systemDefault()
        val state = model.read<OccurrenceView>(PlannerQuery.Occurrence(target.key,zone)).first()
        val view = (state as? ReadState.Loaded)?.value
        val occurrence = view?.occurrence
        if (occurrence != null) {
            val hidden = Destination.TODAY !in preferences.appearance.visible
            if (!hidden) while (stack.size > 1) origins.pop(stack.removeAt(stack.lastIndex).motionKey())
            if (hidden) navigate(Feature(Destination.TODAY)) else if (stack.last() != Home) navigate(Home)
            selectedDate = java.time.Instant.ofEpochMilli(occurrence.startMillis).atZone(zone).toLocalDate().toEpochDay()
            revealIdentity = occurrence.key.storageKey()
            widgetCourseKey=null
            if (target.widgetDetail) when(val key=occurrence.key) {
                is OccurrenceKey.Course -> { widgetCourseKey=key.storageKey(); revealIdentity=null }
                is OccurrenceKey.Schedule -> navigate(io.github.nakanomk.stacklife.today.SlotEditorKey(key.scheduleId,occurrence.title,requireNotNull(selectedDate),zone.id,
                    ((occurrence.endMillis-occurrence.startMillis)/60_000L).coerceIn(if (occurrence.point) 0L else 1L,Int.MAX_VALUE.toLong()).toInt(),
                    view.revision,key,occurrence.role))
            }
            if (!hidden && destination != Destination.TODAY) {
                destination = Destination.TODAY
                occurrenceVisit++ // Only switch the root pager when the target is on another tab.
            }
        }
        onReminderHandled()
        if (occurrence == null) notifications.launch { messages.showSnackbar(if (state == ReadState.ReadFailed)
            uiText("Could not read the event.", "无法读取事件。") else uiText("This event no longer exists.", "该事件已不存在。")) }
    }
    val animate = LocalMotionEnabled.current
    val privateScreens = remember { mutableIntStateOf(0) }
    var historySource by rememberSaveable { mutableStateOf<String?>(null) }
    val assistantEnabled = assistantSettings.enabled
    if (!assistantEnabled && historySource != null) SideEffect { historySource = null }
    val rootDraft = rememberSaveable { java.util.UUID.randomUUID().toString() }
    CompositionLocalProvider(LocalRootDraftId provides rootDraft, LocalRouteOrigins provides origins, LocalOpenNote provides { navigate(it) },
        LocalWorkflowNavigation provides WorkflowNavigation(navigate, { navigate(FrameDetail(it)) }, { navigate(EnergyHistory(it.toEpochDay())) }),
        LocalNewCountdown provides { navigate(CountEdit(seed = it)) },
        LocalOpenChatHistory provides { if (assistantSettings.enabled) historySource = it.historyKey() }) {
    PlannerPopupHost(stack.last() != ModelConnection && stack.last() != ImportCourses && privateScreens.intValue == 0) {
    val latestAppearance by rememberUpdatedState(preferences.appearance)
    val home = preferences.appearance.nearestVisible(destination)
    // Keep Home's decoded photo available for the first frame of Back, without painting it
    // over another entry or using a private wallpaper as the cross-window popup donor.
    WallpaperHost(preferences.appearance.wallpaper(home), drawBehindContent = false) {
        val shared: SharedModifier = { key ->
            if (animate && initialDetail == null) cardBoundsModifier(key) else Modifier
        }
        val dayCanLand = when (val top = stack.last()) {
            Home -> true
            is Feature -> top.destination == Destination.TODAY
            else -> false
        }
        val showFeature: @Composable (Destination, Boolean) -> Unit = { page, front ->
            pages.SaveableStateProvider(if (LocalFeatureBack.current == null) page.key else "feature:${page.key}") {
            when (page) {
                Destination.TODAY -> TodayRoute(model, date, local.zone,
                    onDate = { day ->
                        if (day != date) revealIdentity = null
                        selectedDate = day.takeUnless { it == local.date }?.toEpochDay()
                    },
                    onEdit = navigate, onSettings = { navigate(Preferences) }, revealKey = revealKey,
                    onRevealed = { located -> if (revealIdentity == located.storageKey()) revealIdentity = null }, onAdd = { navigate(AddTask) },
                    todayVisit = todayVisit.takeIf { front && dayCanLand }, currentDate = local.date,
                    requestedCourse = remember(widgetCourseKey) { widgetCourseKey?.let { Json.decodeFromString<OccurrenceKey>(it) as? OccurrenceKey.Course } },
                    onCourseOpened={ widgetCourseKey=null })
                Destination.WORKSPACE -> WorkspacePanel(model) { workspace ->
                    WorkspaceScreen(workspace, model, { navigate(TaskDetail(it)) }, { navigate(FrameDetail(it)) },
                        { navigate(Preferences) }, if (front) shared else noCardBounds, frames, { frames = it },
                        { navigate(CreateFrame) }, { navigate(AddTask) })
                }
                Destination.GRAPHS -> GraphsRoute(model, { navigate(GraphEditor(it)) }, { navigate(Preferences) })
                Destination.COUNTDOWN -> CountdownRoute(model, { navigate(CountDetail(it)) }, { navigate(CountEdit()) }, { navigate(Preferences) })
                Destination.COURSES -> CoursesRoute(model, courseSelection, onSelection = { courseSelection = it },
                    onImport = { navigate(ImportCourses) }, onRemove = { term, source -> navigate(RemoveTerm(term.id, source)) },
                    onSettings = { navigate(Preferences) }, onScope = { courseScope = it })
            }
            }
        }
        val entries = entryProvider<NavKey> {
                entry<Home> {
                    val order = preferences.appearance.visibleOrder
                    val active = preferences.appearance.nearestVisible(destination)
                    RootPages(order, active, occurrenceVisit, { target ->
                        if (target == Destination.TODAY && destination != target) returnToNow()
                        destination = target
                    }, featureScope(active), onReselectToday = returnToNow, content = showFeature)
                }
                entry<Feature> { key ->
                    CompositionLocalProvider(LocalFeatureBack provides back, LocalPlannerGlassAllowed provides true) {
                        Page { DockOverlay(assistantPage = featureScope(key.destination)) { bottom ->
                            CompositionLocalProvider(LocalRootBottom provides bottom) { showFeature(key.destination, true) }
                        } }
                    }
                }
                entry<Guidance> { io.github.nakanomk.stacklife.onboarding.OnboardingScreen(preferences, model, back,
                    onSchedule = navigate, onAdd = { navigate(AddTask) }, onImport = { navigate(ImportCourses) },
                    onStarterQueue = { inNavigation ->
                        frames = false
                        while (stack.size > 1) back()
                        if (inNavigation) destination = Destination.WORKSPACE else navigate(Feature(Destination.WORKSPACE))
                    }) }
                entry<CountDetail> { key ->
                    CountdownDetail(model, key.id, { navigate(CountEdit(it)) }, back)
                }
                entry<CountEdit> { key ->
                    CountdownEditor(model, key.id, back, seed = key.seed)
                }
                entry<SlotEditorKey> { key ->
                    SlotEditor(key, model, onBack = back, onSaved = { occurrence, start ->
                        if (start != null) {
                            val zone = ZoneId.systemDefault()
                            selectedDate = start.atZone(zone).toLocalDate().takeUnless { it == LocalDate.now(zone) }?.toEpochDay()
                            revealIdentity = occurrence?.storageKey()
                        }
                        back()
                    })
                }
                entry<CreateFrame> { TaskEditor(model, back, createFrame = true) }
                entry<AddTask> { TaskEditor(model, back, onPlaced = { item ->
                    back(); selectedDate = java.time.Instant.ofEpochMilli(item.startMillis).atZone(local.zone).toLocalDate().toEpochDay()
                    revealIdentity = item.key.storageKey()
                    if (Destination.TODAY in preferences.appearance.visible) { destination = Destination.TODAY; occurrenceVisit++ }
                    else navigate(Feature(Destination.TODAY))
                }) }
                entry<NoteEditorKey> { key -> NoteEditorScreen(key, model, back) }
                entry<ImportCourses> { PrivateScreen(privateScreens) {
                    CourseImportScreen(model, back) { id -> courseSelection = CourseSelection(id, 1); back() }
                } }
                entry<RemoveTerm> { key -> RemoveTermReview(key.id, key.source, model, back) }
                entry<GraphEditor> { key -> GraphEditorRoute(model, key.id, back, openSource) { navigate(FrameDetail(it, generated = true)) } }
                entry<SourceOccurrence> { key -> SourcePanel(model, key.link) { view ->
                    val source = view.source
                    if (source == null || source.occurrence == null && source.pending == null)
                        MissingDetail(stringResource(R.string.graph_linked_event), stringResource(R.string.graph_source_removed), back)
                    else {
                        val revision = rememberSaveable { view.revision }
                        val editor = remember(key.link, revision) { source.editorFor(key.link, revision, local.date, local.zone) }
                        SlotEditor(editor, model, onBack = back, onSaved = { _, _ -> back() })
                    }
                } }
                entry<TaskDetail> { key ->
                    DetailRoute("task:${key.id}", animate && initialDetail == null) {
                        SourcePanel(model, GraphLink.Task(key.id)) { view ->
                            DetailSourceAvailable(view.source?.owner == Owner.QUEUE)
                            TaskScreen(key.id, view, model, back, shared) { navigate(EditTask(key.id, view.source?.frameId, view.revision)) }
                        }
                    }
                }
                entry<EditTask> { key -> SourcePanel(model, GraphLink.Task(key.id)) { view ->
                    val task = view.source
                    if (task == null || key.frameId != null && task.frameId != key.frameId) MissingDetail(stringResource(R.string.ui_edit_task),
                        stringResource(if (key.frameId == null) R.string.graph_source_removed else R.string.ui_task_not_in_frame), back)
                    else TaskEditor(model, back, original = QueueTask(key.id, task.title, task.notes, task.minutes, task.schedule, task.icon, task.scheduleDefaults, task.steps),
                        frameId = key.frameId, expectedRevision = key.revision ?: rememberSaveable { view.revision }, stepsEditable = task.owner != Owner.DONE)
                } }
                entry<FrameDetail> { key ->
                    DetailRoute("frame:${key.id}", animate && initialDetail == null && !key.generated) {
                        WorkspacePanel(model) { workspace ->
                            DetailSourceAvailable(model.transfers.current?.fromFrame == key.id || workspace.frames.any { it.id == key.id })
                            FrameScreen(key.id, workspace, model, back, shared, openSource) { task ->
                                navigate(EditTask(task, key.id, workspace.revision))
                            }
                        }
                    }
                }
                entry<Preferences> {
                    SettingsHelpHost { SettingsScreen(preferences, model, back, { navigate(ModelConnection) }, { navigate(EditAppearance(it.key)) },
                        onWallpaper = { navigate(EditAppearance(AppearanceGroup.MATERIAL.key, startAtWallpaper = true)) },
                        onAbout = { navigate(HelpAbout) }, onUpdates = updates?.let { { navigate(Updates) } },
                        onBackup = backup?.let { { navigate(Backups) } },
                        assistantPreference = { AssistantEnabledPreference(assistantSettings, assistant) },
                        onFeature = { page ->
                            if (page == Destination.TODAY) returnToNow()
                            navigate(Feature(page))
                        }, onSchedule = navigate) }
                }
                entry<EnergyHistory> { key -> io.github.nakanomk.stacklife.energy.EnergyScreen(model, LocalDate.ofEpochDay(key.dateEpochDay),
                    local.zone, back, if (assistantEnabled) assistant::openEnergyExplanation else null) }
                entry<HelpAbout> { HelpAboutScreen(back) { navigate(Guidance) } }
                if (updates != null) entry<Updates> { UpdateScreen(updates, back) }
                if (backup != null) entry<Backups> { BackupScreen(backup, back) }
                entry<EditAppearance> { key -> SettingsHelpHost { AppearanceEditor(preferences.appearance,
                    AppearanceGroup.entries.first { it.key == key.group }, model, planner = model.planner, startAtWallpaper = key.startAtWallpaper, onBack = back) } }
                entry<ModelConnection> { PrivateScreen(privateScreens) { SettingsHelpHost { ConnectionScreen(assistant.connections, back) } } }
        }
        BiliStackDisplay(stack, back, animate && initialDetail == null, Modifier.onGloballyPositioned {
            origins.host = it; origins.size = it.size; origins.viewportSize = it.size
        }) { key ->
            val entry = entries(key)
            val depth = remember(key) { stack.indexOfLast { it == key } }
            val parent = remember(key) { stack.getOrNull(depth - 1)?.motionKey() }
            val appearance = latestAppearance
            val owner = when (key) {
                Home -> appearance.nearestVisible(destination)
                Preferences, HelpAbout, Updates, Backups, ModelConnection, Guidance, is EditAppearance -> null
                is Feature -> key.destination
                else -> remember(key) {
                    (depth - 1 downTo 0).firstNotNullOfOrNull { (stack.getOrNull(it) as? Feature)?.destination }
                        ?: appearance.nearestVisible(destination)
                }
            }
            WallpaperHost(appearance.wallpaper(owner), drawBehindContent = false) {
                origins.Entry(key.motionKey(), key == stack.last(), parent, animate && initialDetail == null,
                    ordinary = key != Home && key !is TaskDetail && (key !is FrameDetail || key.generated)) {
                    CompositionLocalProvider(LocalWorkspaceFeedback provides model.takeIf { key == stack.last() }) { entry.Content() }
                }
            }
        }
    }
    val source = historySource
    if (assistantEnabled) AssistantPanels(assistant, source?.let { remember(it) { historyPage(it) } }, configuring = stack.last() == ModelConnection,
        onCloseHistory = { historySource = null }, onSettings = { navigate(ModelConnection) }, onImport = { navigate(ImportCourses) })
    }
    }
}

@Composable
private fun PrivateScreen(count: MutableIntState, content: @Composable () -> Unit) {
    DisposableEffect(count) {
        count.intValue++
        onDispose { count.intValue-- }
    }
    content()
}

@Composable
private fun WorkspacePanel(model: WorkspaceViewModel, content: @Composable (Workspace) -> Unit) {
    val state by model.workspace.collectAsStateWithLifecycle()
    ReadPanel(state, content)
}

@Composable
internal fun <T> ReadPanel(state: ReadState<T>, content: @Composable (T) -> Unit) {
    if (state is ReadState.Loaded) content(state.value)
    else Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        if (state == ReadState.Loading) CircularProgressIndicator() else Text(stringResource(R.string.ui_read_failed))
    }
}

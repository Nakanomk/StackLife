# StackLife 长线产品与验收路线图

StackLife 是用 Kotlin + Jetpack Compose 开发的、手机优先的原生 Android 日程工具。**队列**回答「我现在要做什么」，**栈帧**记录「我为什么停下、怎样接回去」。**DAG** 决定为选定目标先做什么，**时间轴**决定哪天几点做，**课表**标出已经占用的时段。一项工作不因换视图而变成几份任务。

**项目许可：** StackLife 采用 [GNU 通用公共许可证第 3 版或任何后续版本](../LICENSE)（`GPL-3.0-or-later`）。第三方代码与资源保留[各自的许可和署名](../app/src/main/assets/licenses/)。

**当前源码：v0.12.3（build 54），Room v20。** [首次使用示例](#v0110-首次使用示例)只由新用户在引导中确认创建，升级不填充日程。M1–M6 是历史契约；排程与图节点的基础规则见[排程与链接升级](#v01012-排程链接倒数日与外观)。普通包不含联盟 SDK。

Build 54：「备份与恢复」默认勾选全部分类，包括精力与学习记录；导出前可逐项取消。

Build 53：「首选刷新率」设置行只显示当前选择，分辨率和说明放进选档弹窗。「材质与动态」增加[与 BiliPai 同源的页内侧滑返回](https://github.com/jay3-yy/BiliPai/blob/81c03b24fec75a0b07fafc6e9809fd191c117021/app/src/main/java/com/android/purebilibili/navigation3/BiliPaiNavDisplayHost.kt#L1103-L1115)：默认关闭，可在设置等纵向子页内滑动预览上一级、反拖取消。它与 Android 系统边缘返回分别处理。

工作台空栈使用与栈帧卡片相同的材质。删除栈帧默认保留仍属该帧的任务，按原顺序追加到队尾；也可明确选择一并删除，并清掉这些任务的排程。已取走的任务、外部引用的来源不随帧删除。

Build 52：精力首页的数值与单位同排，按栏宽选字号；放大字体或较长读数放不下时，两项上下排列，保留完整小数。

Build 51：精力首页先看当日的登记与计划负荷，再自评或调整参考容量。设置的精力管理位于就寝与日程提醒之间。工作台队列、栈卡片增加描边；栈帧内任务点开才显示详细内容。可直接从栈列表删帧，仍属该帧的任务按原序追加到队尾，保留时段和链接目标。长按流程图列表卡片可上移、下移；顺序随备份保存，不改变图内坐标与依赖。软件更新页按 Markdown 排版 GitHub 公告。

系统手势按 BiliPai [弹层返回](https://github.com/jay3-yy/BiliPai/blob/6f33ca1e9d769619f65e84cbb4627e09d9ad3230/design-system/src/main/java/com/android/purebilibili/core/ui/AppSheetComponents.kt#L770-L816)和活动导航分发处理，隐藏的标签不抢返回。刷新率沿用其[窗口模式请求](https://github.com/jay3-yy/BiliPai/blob/6f33ca1e9d769619f65e84cbb4627e09d9ad3230/app/src/main/java/com/android/purebilibili/core/ui/performance/AppDisplayModePreference.kt#L22-L80)，默认跟随系统；可从当前分辨率真实支持的档位选择 165 Hz。两项均不需要厂商 SDK 或系统设置写权限。

一加 PLR110（ColorOS 16.1）上，build 52 普通包从「精力记录」侧滑回「设置」可反拖取消、可松手返回；手指按住时页面没有移动。系统报告未向 StackLife 开放预测返回回调。这台手机的跟手预览仍未通过验收。

Build 50：安排时间和调整时段直接列出提醒。编辑沿用的规则只更改本次，不改默认值；时区说明从时间标题的信息按钮查看，系列的时区仍可编辑。

## Build 49：排程布局、步骤、桌面提示与精力

任务步骤按顺序勾选，独立于父任务完成状态。栈帧保存当时的步骤；模板生成新任务时重新分配步骤。排程页的完成按钮只针对当前项，放弃草稿须确认。时间轴上的重复事项退回待排后保留原发生键，其他次数不变；桌面「日程提示」只显示实际进行中或接下来的事项。

「精力管理」默认关闭。启用后可以标注耗力、修正已登记分钟、填写每日自评；有 7 个有效历史日后提供参考负荷。旧完成状态不补造耗时。助理可按需查询指定日期与时区的精力摘要，每次最多 28 天；在数据范围中可限制日期或关闭。完整备份写 v3，兼读 v1/v2；仅恢复「精力与学习记录」不改任务或活动标注。

## 起点与产品决定

- 规划时仓库仅有 `.git/`，无可迁移的 App 或项目级 Agent 文件。架构从 [Android 官方建议](https://developer.android.com/topic/architecture/recommendations) 起步，不复制大型示例的模块拓扑。
- 本文的 `../WadwaitaUp/…` 均相对 **StackLife 项目根目录**。`browser.py:37–62,103–169` 有真正的 HUB/Vue 提取路径；`models.py:33–62` 有夏/冬两套 12 节表。这是桌面来源，不是可装到 Android 的插件。
- 规划时本机有 Android Studio、`adb`、JDK 17/21，系统默认 Java 27。`~/Android/Sdk/platforms` 仅有 `android-36.1`，37.0 的 x86_64 镜像目录仅见 `.installer`，`~/.android/avd` 为空。不能当成可启动设备；规划阶段未装 SDK、未启设备、未运行应用。
- 恢复默认按帧内原序插队首，可改队尾或整帧切换，不得覆盖眼前未完成的工作。「顶级」指**选定的目标事件**：取前置及目标本身的合法顺序，不做截止时间倒排。
- 日程留在设备。模型连接可选官方预设或自定义 OpenAI 兼容地址，由用户提供自己的 API Key。「接口」指 UI 和模型共用的本地业务接口；不监听端口、不对外开放。模型可查询和提案，不能确认写入。
- 华科网页导入参照 [WakeUp 的教务导入流程](https://www.wakeup.fun/doc/import_from_eas.html)：手机登录、进入课表、点提取、核对。只借交互，不复制源码。网页和本人导出的 JSON 共用 Kotlin 解析器和确认事务；不采集密码、Cookie，不把校方页面给模型。

## 交付顺序

|阶段|依赖|可验收的用户结果|
|---|---|---|
|M0 约束落盘|无|根 `AGENTS.md` 提供执行入口，`docs/roadmap.md` 保存产品契约、依据、里程碑与验收表。只留两份长期文档。|
|M1 可以放心中断|M0|可安装的原生应用：真实队列、带原因的持久栈帧、整帧/部分恢复及三种策略。从第一屏使用 Expressive 主题和 fumo 图标；只显示已可用的目的地。|
|M2 安排今天|M1|从同屏托盘把队列任务拖到当天时间轴，时间选择器可做等价操作。|
|M3 课表占位|M2|华科用户本人登录或选文件，预览、导入、看周课表；课程占用同一条日程轴。|
|M4 从目标拆解工作|M1；与 M2 独立|手绘编辑 DAG，预览所选目标的前置顺序，一次生成新栈帧，不扰动队列。|
|M5 用对话改真实日程|M1–M4|各业务页可打开轻量对话，BYOK、受限查询、一次确认整批写入；不配网络也能手动使用。|
|M6 自定义与系统动效|M1–M4；助理入口材质验收需 M5|完整外观设置、可开关的局部折射、联盟 SharedView Kit 适配与真机流畅性验收。基础无障碍和应用内转场从 M1 就做。|

## 原生底座与本地事务

从 M1 随切片增加，不先造一套空框架。只建一个生产 `:app`，包名 `io.github.nakanomk.stacklife`。主 Activity + 按功能分包的 Compose 屏幕；只有联盟系统路径另需一个不导出的详情 Activity。应用级容器做构造器注入；ViewModel 暴露 `StateFlow`，页面用 `collectAsStateWithLifecycle()`。不建服务端、微服务、动态插件框架或每按钮一个 use case。

|构建面|规划锁定与依据|
|---|---|
|平台与界面|`compileSdk 37.2`、`targetSdk 37`、`minSdk 26`（涵盖联盟 Kit 下限）。[Compose 稳定发布](https://developer.android.com/blog/posts/jetpack-compose-november-2026-release)对应 BOM `2026.11.01` / Compose `1.13.0` / Material3 `1.5.0`。|
|工具链|[AGP 9.5.0 / Gradle wrapper 9.6.0 / JDK 17](https://developer.android.com/build/releases/agp-9-5-0-release-notes)，用 [AGP 内建 Kotlin](https://developer.android.com/build/migrate-to-built-in-kotlin)；Compose 编译插件和序列化插件统一 Kotlin `2.4.10`，KSP2 `2.3.14`。|
|导航与存储|[Navigation 3 `1.2.2`](https://developer.android.com/jetpack/androidx/releases/navigation3)、[Room `2.8.5`](https://developer.android.com/jetpack/androidx/releases/room)。版本集中在 `gradle/libs.versions.toml`，不用 `+`、snapshot 或 beta BOM。|

本地入口在 `app/src/main/java/io/github/nakanomk/stacklife/planner/PlannerApi.kt`。`discard` 只撤销未消费的内存提案，不写业务表：

```kotlin
interface PlannerApi {
    fun observe(query: PlannerQuery): Flow<QueryResult>
    suspend fun preview(commands: List<PlannerCommand>): PreviewResult
    suspend fun commit(proposalId: String): CommitResult
    fun discard(proposalId: String)
    fun stageCourseImport(term: TermSpec, meetings: List<CourseMeeting>): String
    fun discardCourseImport(draftId: String)
}
```

- `PlannerQuery`、`PlannerCommand` 为封闭类型，随里程碑加入真实操作。Compose 订阅 Flow，对话只取一次。UI、导入器、LLM 不直接拿 DAO。明确的手动点击可在内部连续预览/提交，无额外确认框；模型**没有 `commit` 工具**。需选文件、登录、授权等动作返回 `UserActionRequired`，不可报成已完成。
- `preview` 在同一读快照中按顺序校验整批命令，分配批内新增实体的 ID，算出明确增删改和 `baseRevision`。已声明的批内唯一别名可供后续命令引用；未声明、重复或歧义则拒绝。不可变提案及差异只留本机内存，不写业务表。
- M3 两个 `stage/discardCourseImport` 草稿方法只接收本人已核对的课次，在设备内存中临时登记；原始 JSON、网页登录数据不进 `PlannerApi`。预览取得独立差异后即释放输入草稿，未确认不改 Room。
- `commit` 只消费本机生成的对应提案。Room 写事务复核全局业务修订号，仅落下已预览的变更，修订号加一。过期返回 `STALE_PREVIEW`，须重新预览；不再询问模型决定写什么。重复点不能生第二份，取消/进程死亡丢弃未确认提案，中途失败整批回滚。校验只写一处。
- 非敏感外观与恢复偏好放在同库一行，保证与日程混合写入时仍能原子提交；密钥不进 Room。应用私有空间持久化，日程、登录数据与密钥不进系统云备份。Room 升级写迁移，不销毁重建。自行实现的是本项目的归属/快照、命令语义和交互连接；画布、主题、布局、解析依据与材质均有下列参考。

## M1 工作台

**一份任务，一个当前归属，一份可回看的现场。** `Task` 有稳定 ID、标题、备注、预计分钟、归属、位置；归属只有 `QUEUE / FRAME / DONE / REMOVED` 之一，仅 `QUEUE` 有队列序号，仅 `FRAME` 有当前帧 ID。`Frame` 记原因、保存时间、来源；`FrameItem` 记帧 ID、原位置、任务 ID、当时的标题/备注/时长以及当时已有的排程起止。历史项只读，不随任务编辑回写。删除用移出标记，不级联删帧历史；只有任务仍归该帧时才可恢复。

工作台分「队列 / 栈」。队列可新增、编辑、完成、移出、拖排/菜单移动；显示未完成数及预计总时长。队首是当前优先项，不强制计时；显示排程也不按时间重排队列。标题非空，预计时长为正，未填默认 30 分钟。手柄借 [Reorderable 3.1.0](https://github.com/Calvin-LL/Reorderable) 的稳定 key、拖动、边缘滚动，结束才提交新次序。栈按保存时间倒序，最新可恢复帧优先；原因作标题，显示保存时刻、原始项目和剩余数。取空的帧仍可看历史，也可在栈内直接新建一帧事件清单。

- **压栈：**点「压栈」立即按原序保存整个未完成队列；「多选 → 压入所选」只移动勾选项。原因可空，不弹预填对话框。事务成功后才在底部显示「已压栈 · 补充原因」；保存原因只更新本次回执指定的帧，关闭提示不影响栈帧。无原因时显示「暂存的队列」，不写假原因。空集合、失效选项及事务失败均不建帧。反馈参考 BiliPai 的[底部宿主](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/home/HomeScreen.kt#L2576-L2582)和[下载成功后的附加动作](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/home/HomeBatchDownload.kt#L170-L181)，未移植 GPL 代码。
- **恢复：**手动「全部恢复」一次执行；「选择恢复」按帧内源序而非勾选顺序。已取走/完成/移出的项不复活、不重复。操作与预览均说明实际策略。空帧即使连点也不触发切换。
- **帧内编辑：**点帧内尚未取走的任务旁的「编辑任务」，可改标题、备注和时长，无需先恢复。恢复移动修改后的原任务；已取走的条目只读。历史帧保存时的文字和时长不回写。事务会核对帧归属，不把过期编辑应用到另一帧。

|本机偏好|全部恢复帧 `[A,B]` 到当前 `[X]`|选择恢复|
|---|---|---|
|`PREPEND`（默认）|`[A,B,X]`|所选按原序插队首。|
|`APPEND`|`[X,A,B]`|所选按原序加队尾。|
|`SWAP`（整帧切换）|`[A,B]`；先把 X 存为原因「切换栈帧前自动保存」的新帧。|始终插队首；只选 B 得 `[B,X]`，不另存 X。|

只有「全部恢复」且策略为 `SWAP` 且当前队列非空，才自动保存眼前队列，与恢复同一事务；失败/取消不改队列、两帧或次序。**占位独立于工作归属**：压栈保留预约，轴上注明「已压栈 · 仍占用时段」；恢复不复制、不改时，旧快照不覆盖用户后来的安排。

**清理历史。** 详情可删除一条已取空的栈帧，栈列表「清除历史」可一次删除确认时所列的空帧。两者都先说明数量和不可撤销，再在同一事务删除快照与帧，不移除任务、不释放预约。帧内仍有未完成任务或确认期间状态改变时不执行。

## M2 今天

**完成、作息与提醒。** 时间／事件视图的右侧复选框与正文、拖动手柄各自响应。任务完成仍保留时段；取消完成回原栈帧或原队列位置。原帧已清除，或旧版本未记录原归属时，放回队尾，不复活历史。固定课次按来源、学期及具体课次独立打勾。起床／就寝参照 [Structured 日时间轴](https://help.structured.app/en/articles/380546)；在设置最上方分别设定或清除，默认都未设置。按设备当地日期显示为不挤占其他预约的时间点。完成只影响当天；夏令时跳时向后顺延，重复小时取第一次，整日不存在则跳过。

系统提醒使用 [Android AlarmManager](https://developer.android.com/develop/background-work/services/alarms) 与[通知运行时授权](https://developer.android.com/develop/ui/views/notifications/notification-permission)。只为已排程且未完成的任务、课次与作息提醒，默认提前 15 分钟；进入提前窗口才添加的立即提醒，已经开始的不补发。同刻合并。改时、取消和完成后重新核对，不靠常驻轮询。重启、更新、改时区后重新安排；锁屏不展示内容。Android 13+ 在设置中请求通知；未获精确闹钟权限时使用可能延迟的系统提醒。

完整导航为「今天 / 工作台 / 流程图 / 课表」，设置从顶栏进；今天默认设备所在日期。时间轴延伸至日程助理输入栏的上沿，不藏在输入栏或导航下面。右下加号下的**非模态**待排队列默认展开；点标题可收成小球，再点原地展开，收起后时间轴仍用满输入栏上方的空间。切日、切页和旋转不重置用户刚选的开合状态。收起时箭头向上，展开时向下，队列上缘渐变磨砂。「布局 → 待排队列」可改回常驻托盘。待排先列无时段的在队任务，再列仅挂起本次的重复发生项，后者按原发生日排列。轴和拖动参考 [Structured](https://structured.app/visual-planning) 与 [Planner Hours](https://github.com/baslawson/Planner#features)，小球变列表参考 [Material Container Transform](https://github.com/material-components/material-components-android/blob/master/docs/theming/Motion.md#container-transform)。

队列是覆盖层：开合不改变轴线、滚动位置或拖放的时刻映射。收起的小球与加号同为 56dp。左上圆钮用时钟／事件列表图标表示当前视图，点开才显示选项文字。**时间视图**保留比例刻度；只有滚到日末时，当地次日零点、「一天结束」下沿和竖线末端一起停在助理上方 16dp。这段间距不能落任务，也不续画空线；平时不为它截短时间轴。展开队列时末刻显示在左侧时刻栏，收起队列可直接点开深夜任务。**事件视图**沿用原布局：竖线贯穿至助理上沿，列表保留让末项滚出队列遮挡区的余量。参考 [Structured Full 布局](https://help.structured.app/en/articles/354306#2_change_app_layout)，左侧标刻、沿线排列任务和固定课。连续空档只占一行，注明真实时长；点该行可将新任务直接排入其中。根据重叠时段的并集取空档，跨日裁剪、夏令时和空白日均按当地日界计算。

- Compose 可滚动刻度接[原生拖动手势](https://developer.android.com/develop/ui/compose/touch-input/pointer-input/drag-swipe-fling)。长按拖动，边缘滚动；指针换算为含滚动偏移的轴内容坐标，按 5 分钟就近吸附。预览半透明落点、起止与冲突。松手才落库；轴外、取消、目标失效不改原数据。「安排时间」打开同一日期/时间/时长编辑器，无需拖动也可完成全部安排。
- `TimeBlock(taskId UNIQUE, startInstant, endInstant)` 引用原任务。长按标题拖动整段；长按任务旁竖条，松开后直接拖下端点，只改结束时间，起点不动。交互参考 [Google 日历的底部圆形时长手柄](https://support.google.com/calendar/answer/72143?co=GENIE.Platform%3DAndroid)和 [FullCalendar 的触摸选择](https://fullcalendar.io/docs/touch)。课程、完成项和没有真实结束点的续段不提供手柄。取消只释放时段；移出任务释放占位，完成任务保留历史块。
- 用当地午夜到次日午夜换算一天，不假定恒为 24 小时。跨日按日裁剪显示，底层仍一条；课程按学期换算到同一时间基准。冲突按半开区间 `[start,end)`，移动排除自身。撞已有预约或固定课程须指出具体冲突并保留原状，不推走别项。课程导入撞上既有块则预览、标记双项，不抹掉用户安排。

已实现 `PlannerQuery.Day(date, zone)`：一次事务读出同修订号的待排队列与当日相交的原始时段。`SlotSet(taskId, start, durationMinutes, expectedRevision)` 新增或移动，`SlotClear` 只释放占位；拖动读到的旧修订不可覆写新日程。两条界面路径共享 `preview/commit`。编辑器标明时区，拒绝不存在的当地时刻；秋季同一时刻出现两次时可选 UTC 偏移。Room v2 只新增占位表和索引，没有新增运行依赖。

## M3 华科课表

`SchoolImports` 编译期登记真正可用的学校，现在仅华科（`hust-hub`）。每校提供采集入口、原始格式解析／纠错、帮助、时区和节次表。通用预览与存储接收 `ReviewedTimetable(source, term, meetings)`；重导和删除只作用于同来源、同学期。同学期多来源且未指定学校时不会猜测，手动课程独立。新增学校不需要修改「今天」或新增数据库表。华科的纯 Kotlin 解析器无网络、DAO 或密码，两种已知输入共用解析／预览：

1. 「从 HUB 网页提取课表」在手机内打开[校方登录页](https://hubs.hust.edu.cn/login)。本人完成认证后点「总课表」，选学期，点「提取」进入学期确认，无需电脑或中间文件。`app/src/main/assets/importers/hust-hub.js` 的 Vue 父链查找依据 `../WadwaitaUp/browser.py:37–62`。
2. Android 系统文件选择器选本人导出的原始周数组 JSON；格式依据 `../WadwaitaUp/tools/hust_converter.py:6–16,84–100`。不架中转服务，不承诺兼容未核实格式。

**独立浏览。** 先选导入方式；网页方式再选择实际支持的学校。「用浏览器浏览教务网站」通过系统 `ACTION_VIEW` 打开固定登录入口，不传认证重定向、DOM 或 Cookie，不指定 Chrome。这一入口只浏览，不提取。

**浏览与提取分开。** 手机提取器用 [Android System WebView](https://developer.android.com/reference/android/webkit/WebView)。HTTP/HTTPS 页面及跨域验证交给 Chromium，不设校方域名白名单，不改写重定向。HTTP 是明文，App 不会把它变成安全连接。第三方登录 Cookie 仅限该会话；保留系统证书验证，不注册原生 JS bridge。只有当前显示的页面是 [HUB 总课表](https://hubs.hust.edu.cn/basicInformation/scheduleInformation/index) 且用户点提取，才运行 APK 内脚本；只取周次、日期、星期、课名、节次、教室。导航或换学期会使未完成的提取失效。

退出提取器清理其 WebView 站点数据，不清外部浏览器数据，也不代替校方登出。给用户安装的包用 `./gradlew :app:assemblePreview` 构建，路径为 `app/build/outputs/apk/preview/app-preview.apk`，不可调试、与上一版同签名。`debug` 包只用于开发。

**从原始行到实际上课日期。** `ZC` 为周序，周集合去重排序。按周保留课名 `KCMC`、星期、节次 `JC`、教室 `JSMC`；仅完全相同条目去重，同课换教室不能并掉。`JC` 完整匹配单节或数字区间，支持 `-`、`–`、`—`；倒序、越界、「实践」均保留原文待修正，不默认为第一节。`KS` 只是第一周日期候选。用户确认学期标识、首周周一、总周数和夏/冬作息，可指定中途切换作息的生效日，不猜当年校历。按 `Asia/Shanghai` 实际上课日期套用 `../WadwaitaUp/models.py:33–62` 的两套 12 节预设；来源没有的教师等字段留空。

**写入边界。** 展示差异、有效/待修正数、同名不同地点和冲突；有问题的条目须修正或明确排除。无课或无有效数据不得覆盖已有课表。确认后仅替换所选学期 `hust-hub` 来源的课程集合；相同内容重复导入无新增，不动用户任务、其他来源或学期。**不移植** `../WadwaitaUp/window.py:3155–3188` 的 `_apply_imported_courses` 按课名跳过/覆盖；同名不是身份。移除某学期课表也须预览，不删除工作台内容。

核对清单的上端和末尾都可预览差异，差异页两端都可确认，同一份提案只消费一次。校历、预约时刻、任务时长及导入纠错的周次／起止节次使用 [Android NumberPicker](https://developer.android.com/reference/android/widget/NumberPicker)，列的编排参考 [BiliPai 的时间滚轮](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/settings/screen/ThemeTimeWheelPicker.kt)。关闭滚轮不写入默认值；作息切换日可清除，无效原文在明确修正前保留。内嵌 HUB 右下角的信息按钮提供「登录 → 总课表 → 切换到总课表 → 导入」说明，不读取登录页内容。

**离线录课。** 入口和字段分组参考 [WakeUp 官方录课说明](https://wakeup.fun/doc/add_course.html)。选择已有学期或填写新校历，填写课名、可选地点、上课周、星期和起止节次。预览列出实际课次，保存后同步显示在周表与当天时间轴；点手动课格可编辑或移除这一组课次。来源 `manual` 独立于 `hust-hub`，同名同地点也不相互覆盖。助理 `manual_course_add` 须先获得课程详情授权，跨周／学期还需相应范围；本机核对提案后才能写入。

单次导入预览先计数，再生成冲突明细。超过 256 对受影响的重叠时，提示检查源文件，不截断课次后提交；课名和教室各限 256 个 UTF-16 单元，超长进入可修正条目。日/周视图中一门课超过 8 个冲突对象时显示确切总数，避免把大量课程两两展开。

**阅读与失败路径。** 周视图按 [WakeUp](https://www.wakeup.fun/images/mobile3.png) 的「七日列 × 实际节次」排列。课块用已有的 [MaterialKolor](https://github.com/jordond/MaterialKolor/releases/tag/6.1.0) 生成 [HCT](https://github.com/material-foundation/material-color-utilities/blob/main/concepts/color_spaces.md#hct) 底色：按学期确定起始色相，再按课程序号错开色相；目标色度 39、明度 71–83，取自 WakeUp 白字周表的明亮色域，不跟随壁纸或深色主题调暗。课名、地点和冲突标记统一白字，描边默认关闭；「材质与动态」可预览并开启。同课跨周或换教室不变色。冲突并列，点课看教室、节次、实际起止及冲突；点日期或「课表选项 → 课程列表」提供等价入口。横向切相邻周，纵向滚节次，周次胶囊可直接跳周。切学期、导入和移除集中在课表选项。无课表时胶囊直接提供导入。当天实例仍是时间轴的锁定块。登录、加载或校园网失败不覆盖原课表，文件通过不代表在线登录通过。

周数读取 [Compose Pager](https://developer.android.com/develop/ui/compose/layouts/pager#page-state) 的手势方向与目标页：箭头、选周和横向拖动一开始就更新标题，回拉取消恢复原周；业务查询与助理范围不因为一次未完成的触摸而提前提交。

**许可。** 移植部分随附 `../WadwaitaUp/LICENSE` 完整 MIT 文本及 `Copyright (c) 2024–2026 Nakanomk`；不携带个人样本。

## M4 流程图

节点是计划模板，不是已有队列任务。存图、节点（标题、备注、预计时长、创建顺序、画布位置）和有向边（前置 → 后继）。画布可新建、改名、拖动、连线、删边/节点、平移缩放；手机另有点选两节点连线和可朗读依赖列表。删节点一起删关联边，不反向改写已生成任务与帧。

- 画布使用 [KotlinFlow 1.0.1 / MIT](https://repo.maven.apache.org/maven2/io/github/joaonart/kotlinflow/1.0.1/) 绘制有向边并处理平移、双指缩放与全图适配；不引示例皮肤、不当数据库。该版本内建节点拖动把取消和松手交给同一回调，`onConnect` 不派发；节点移动、箭头拖到后继的命中及取消由应用适配。库用物理像素，节点位置按 dp 保存。领域层拒绝自环、重复边、缺失/跨图端点、会成环的边；说明具体冲突，不留半条边或部分生成物。
- 选一个目标，取其**传递前驱和自身**的诱导子图，稳定拓扑排序；并列就绪节点按创建顺序，再按 ID，不用坐标或画布排版决定优先级。用 [JGraphT Core](https://jgrapht.org/) `org.jgrapht:jgrapht-core:1.5.3`（[上游双许可](https://github.com/jgrapht/jgrapht/blob/jgrapht-1.5.3/README.md)，StackLife 选用 LGPL 2.1，同时保留 EPL 2.0 原文）：`DirectedAcyclicGraph.addEdge/getAncestors`、包含目标的子图、带显式比较器的 [`TopologicalOrderIterator`](https://jgrapht.org/javadoc/org.jgrapht.core/org/jgrapht/traverse/TopologicalOrderIterator.html)。拖节点只保存布局。
- 「生成拓扑排序」打开同一张操作单：使用已选节点，或自动选择唯一终点；多个终点可手选。选目标即展示依次要做的事，不写库。点「加入队列」一次按序追加新任务，不动现有队列和帧；「存为栈帧」一次生成有序快照，不动当前队列。帧原因默认「为目标〈标题〉生成」，可修改。两者均校验用户看到的修订，数据变了才要求重新核对；重复点击不重复写入。
- 画布右下角「一键整理」按最长前置链从左到右分层，同层保持原序，未连线节点另排。沿每条边前置都在后继左侧；按节点实际高度留白。一次只提交坐标并适配全图，不动依赖、目标生成顺序、队列或历史帧。重复整理同一布局不增加修订。

## M5 对话

业务根页共用底部输入框：切页、切日或切周不会丢草稿；换页时非空草稿仍使用最初的范围。软键盘回车只换行，确认输入法候选也不发送。已配置服务时，点纸飞机或在实体键盘按 Ctrl+Enter 才发送；未配置时保留草稿，保存服务不会代发。参考 [Telegram Android 输入栏](https://github.com/DrKLO/Telegram/blob/master/TMessagesProj/src/main/java/org/telegram/ui/Components/ChatActivityEnterView.java)与[消息气泡](https://github.com/TelegramMessenger/Telegram-Android/blob/21f7d109da6ab3506c9e9577f98c6a38771ab335/TMessagesProj/src/main/java/org/telegram/ui/Cells/ChatMessageCell.java#L19055-L19067)；圆形 `!` 收起提示、警告、错误及可选的数据范围。原始课表、HUB 登录与密钥页无助理。

**连接。** 用 OkHttp `5.5.1` + `kotlinx.serialization`。用户提供含 API 前缀的 HTTPS base URL、模型、Key；在 base URL 后追加 `chat/completions`。使用 [OpenAI 兼容 function tools](https://platform.openai.com/docs/guides/function-calling) 和 `tool_calls`，不从散文猜命令；模型必须支持这套协议，只支持 Responses 的不冒充兼容。用 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 中不可导出的 AES-GCM 密钥加密 BYOK，每次写用新 IV，密文放私有 `noBackupFilesDir`。换服务域需重新授权/填 key，不跨域转发鉴权。无账号、无托管中转、无后台自动操作。

运行时 HTTP 为 [OkHttp 5.5.1](https://github.com/lysine-dev/okhttp/tree/parent-5.5.1) 和 [Okio 3.18.1](https://github.com/lysine-dev/okio/tree/parent-3.18.1)，两者发布标签的 Apache-2.0 完整许可一并放在 APK 的 `assets/licenses/OkHttp-Okio-Apache-2.0.txt`。`MockWebServer` 和测试 TLS 证书仅在测试包。

**仅两种模型工具。** `planner_query` 按本条消息选定的范围和字段分页；`planning_context` 读取同一修订的 1–7 个民用日。`planner_propose` 创建有序方案，或用 `baseVersion` 与原输入步骤的索引修改已有方案。不提供 raw SQL、任意 URL/文件、脚本执行、任意 UI 点击或确认按钮；隐私、连接配置、认证、系统选文件都要显式用户操作。

|领域|写命令与关键输入|
|---|---|
|队列 / 栈|`task_add`（每项一条，可成批）、`task_edit`、`task_finish`、`task_remove`、`queue_order`（当前完整 ID 排列）；`frame_create(reason, tasks)`、`frame_push(taskIds, reason?)`、`frame_add_reason(frameId, reason)`、`frame_restore(frameId, mode, taskIds)`。`mode=all/selected`；是否切换队列由本机偏好决定。|
|DAG|`graph_create`、`graph_patch`（按 ID 增改删节点、位置、边）、`graph_remove`、`graph_frame(graphId, goalId, reason)`。新实体可声明批内唯一 `ref`；`graph_frame` 还可声明新帧 `ref` 和 `taskRefs`（图节点 → 新任务别名），让「生成 → 选取 → 排程」不猜数据库 ID。|
|日程 / 课表|`auto_schedule` 在用户给定的窗口中找连续空档；`set_schedule` 新排或改排，`set_occurrence_override` 按 THIS/FOLLOWING/ALL 修改发生项。`manual_course_add` 按学期、周集合与节次提议手动课程；`course_import(draftId)` 使用已核对的本地草稿。|
|外观 / 偏好|`prefs_set`、`prefs_reset` 只接受已公开的外观/交互字段与合法值；重设只动所选组。配置凭据或扩大披露范围不能走模型授权捷径。|

**数据披露。** 在任何页面开始对话或从历史续聊，默认均可按需查询全部业务页，包括笔记、步骤、栈帧原因、课程名与地点，以及指定日期和时区的精力摘要。发送前可从「＋ → 调整数据范围」查看接收服务，并收窄或关闭读取；发送键的无障碍说明保留接收方和范围。数据分页投影，每条消息只授予实际披露的实体与发生项能力。改变范围不转发旧对话。整库、原始课表、Cookie 不发送；BYOK 仅作鉴权头。课程名、备注和模型输出都是不可信文本。关闭对话取消在途请求。历史只存已发送文字、所选附件和不可执行的差异，浏览不联网。

**谁能提交。** 只读答复明确未写入。方案列出顺序、时间、未排原因、假设及具体前后差异；局部修订保留未指定步骤。同一回复可包含多次独立查询；本机按调用顺序回传结果。需要新查询结果的调用须等下一轮。每条主动消息合计最多八次只读查询、九次 HTTP 请求、120 秒。多项更改合为一个提案，放在回复末尾；收到提案后不再请求模型。模型没有 `commit`。用户针对当前版本点「应用这些更改」，本机才消费绑定的提案，收到事务回执才报成功。默认每次再次确认；关闭后只省略普通变更的额外确认。过期须以新事实重新预览，不自动重提或提交。

**使用。** 「设置 → 模型服务配置」可选 [DeepSeek](https://api-docs.deepseek.com/guides/tool_calls/)、[Claude](https://platform.claude.com/docs/en/cli-sdks-libraries/libraries/openai-sdk)、[GPT](https://developers.openai.com/api/docs/models/gpt-5.4-mini) 或自定义。预设填入官方 API 地址和可编辑的模型，用户填写 API Key，不是登录聊天软件账号。选择和保存均不联网，切换服务不携带未保存的密钥。点输入栏左侧的「历史对话」按最近消息浏览，未配置服务或重启后也可读；详情可删除整段，不能重放提案。课程来源页只能问已保存数据，核对完成的差异页才可生成本地草稿 ID。模型要写日程仍须逐次确认差异，失效提案须重新预览。

点开历史对话后可直接在底部输入并发送。只从该条记录恢复最多 12 条已发送的用户/模型文字，同一条记录追加新消息；本机回执、旧提案、草稿 ID 和旧授权不作为对话上下文发送。点「对话记录」旁的 ⓘ 可查看续聊的接收服务。Room v7 为新对话保留原页面定位；旧版只保存了显示名，能还原的日期或教学周沿用，不能还原的短实体 ID 不猜测，显示并使用打开历史时的页面。

## 设计与外观

基线是 Android 标准 Material 3。字形走平台 sans-serif 与中文回退，不分发苹方或按品牌模拟字形。页名使用 `titleLarge`（22/28sp），普通列表标题 `bodyLarge`（16/24sp），次要信息 `bodyMedium`（14/20sp），导航与时间刻度使用标签角色（12/16sp）。是否强调由信息角色决定，不把普通任务当成展示大标题。使用标准 motion scheme；减少动效仍然生效。

- 四个根页面在同一横向分页容器中，导航与助理位于容器外。默认浮动导航，支持改为贴底；键盘出现时收起主导航。根页不重复页名，顶栏中间胶囊放日期、队列/栈、流程图创建或教学周；独立动作用圆形按钮。右下加号属于页面。手动操作不依赖模型。
- 设置首页先显示「日程与作息」，随后是外观、通用、日程助理和工作台恢复策略。「色彩」「布局」「材质与动态」各有独立目的地，只显示、保存或恢复本页字段。色彩支持随系统/浅/深、Android 12+ 动态色或种子（默认 `#435D92`）；使用 [MaterialKolor 6.1.0](https://github.com/jordond/MaterialKolor/releases/tag/6.1.0) 生成 `SPEC_2025` 颜色角色。
- 「通用 → 语言」使用和外观相同的[单选项设置](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/settings/SettingsSelectionComponents.kt#L14-L45)：**跟随系统**（默认）、**English**、**中文**。跟随系统按语言顺序选择中／英文，均不匹配或列表为空时用英文。Android 13 起与[系统的应用语言设置](https://developer.android.com/guide/topics/resources/app-languages#app-language-settings)双向同步，旧系统在本机保存。语言选择不改任务、课程、栈帧快照和历史对话原文。
- 「通用 → 帮助与关于」参照 [BiliPai 关于页](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/settings/ui/MaterialAboutContent.kt)，列出开发者、仓库、实装版本、基础 APK 和签名证书各自的 SHA-256。「开源许可」可离线阅读 StackLife 与第三方组件的许可全文。诊断仅在主动开始后监听主窗口的 [FrameMetrics](https://developer.android.com/reference/android/view/FrameMetrics)，退到后台即结束；帧超时和丢失采样分别计数。事件日志只含固定代码，不含账号、密钥、任务或消息正文；只有手动选择[系统文件位置](https://developer.android.com/training/data-storage/shared/documents-files#create-file)才会导出。
- 关于页四项菜单和许可正文都从实际点到的行展开，返回收回该行；保留各列表位置并响应预测返回与减弱动画，不把抽屉动效用于全页。「版本与项目」和许可列表顶部都能离线打开与仓库 [`LICENSE`](../LICENSE) 相同的 GPL 文本。项目声明为 `GPL-3.0-or-later`，第三方声明单列。
- 支持标准/紧凑留白、主导航次序/启动页、任务时长/备注、贴底/浮动、常驻/悬浮队列、材质总开关和导航/助理分项、减弱动效、减少透明度、增强对比及系统触感。默认舒适、今天、动态色、悬浮队列、玻璃开启。首次启动和升级时没有 `glass` 字段的配置均用开启；显式 `false` 不因升级改变，减少透明度和增强对比仍优先。三种恢复策略不受外观重置影响。
- 首发图标为原创 fumo 颜文字 **`ᗜˬᗜ`**：两只对称方眼和低位短弧嘴，用独立矢量笔画，不依赖字库、商业布偶照片，不强画天子肖像。按 [Android Adaptive Icon](https://developer.android.com/develop/ui/views/launch/icon_design_adaptive) 做 108×108 dp 分层，识别区在中心 66×66 dp，彩色前景/背景及 monochrome 层共用轮廓，不预烘启动器圆角/阴影。空队列小标沿用同一张脸，不用颜文字代替操作标签。

设置草稿只存在于编辑页；退出不写库，保存使用 `PlannerApi` 的同一预览/提交事务。持久化契约是 `planner/Appearance.kt`，Room 4→5 为原设置行加入缺省 `{}` 的外观字段，不迁移队列、快照、时段或模型凭据。主题/平台能力、局部绘制和设置编辑分别在 `StackLifeTheme.kt`、`appearance/`；业务页只读取对应偏好。以后替换导航及页面布局不需要更改排程或恢复规则。

**交互参考与借用边界：**

|来源|具体借用点|
|---|---|
|[Now in Android 字级](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/core/designsystem/src/main/kotlin/com/google/samples/apps/nowinandroid/core/designsystem/theme/Type.kt) / [顶栏](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/core/designsystem/src/main/kotlin/com/google/samples/apps/nowinandroid/core/designsystem/component/TopAppBar.kt) / [标签](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/core/designsystem/src/main/kotlin/com/google/samples/apps/nowinandroid/core/designsystem/component/Tabs.kt)|只借控件角色：单行应用栏和图标动作、下划线标签、单选整行。字体采用 [BiliPai 的标准 MD3 档](https://github.com/jay3-yy/BiliPai/blob/796a876eee5dabd7e364550422c9a9ecbc1cc06d/design-system/src/main/java/com/android/purebilibili/core/theme/Type.kt)，不取已废弃的 iOS 字阶。|
|[PiliPlus 私信编辑器](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/217fb54f51f6764176319bbdedab2a7522d75401/lib/pages/whisper_detail/view.dart#L267-L375) / [设置列表](https://github.com/bggRGjQaUbCoE/PiliPlus/blob/217fb54f51f6764176319bbdedab2a7522d75401/lib/pages/whisper_settings/widgets/item.dart) / [Tasks.org 预计时长行](https://github.com/tasks/tasks/blob/main/app/src/main/java/org/tasks/compose/edit/TimerRow.kt)|底部直接编辑、尾部纸飞机；设置行显示当前值；任务时长按需编辑，不常驻第三个大输入框。三者只借交互，不复制源码。|
|[BiliPai 浮动导航几何](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/home/components/FloatingBottomBarGeometry.kt) / [Miuix 导航前景行](https://github.com/compose-miuix-ui/miuix/blob/d27cbb0b375912cdf42670553fdb564d8ff7fc23/miuix-glass/src/commonMain/kotlin/top/yukonga/miuix/kmp/glass/GlassNavigationBar.kt)|常规字号 56dp 导航壳、48dp 目的地、上下各 4dp；大字号撑高。按压水滴按当前壳高伸展，壳体与水滴分层。玻璃分色不影响独立的图标与文字前景；滑动不中断，也不映出第二个图标。|
|[BiliPai 外观](https://github.com/jay3-yy/BiliPai/wiki/Guide-Appearance) / [设置实现](https://github.com/jay3-yy/BiliPai/blob/main/app/src/main/java/com/android/purebilibili/feature/settings/screen/AnimationSettingsScreen.kt)|总开关、分场景开关和能力门控；外观偏好与渲染分离。不复制其设置或存储实现。|
|[BiliPai 悬浮分段](https://github.com/jay3-yy/BiliPai/blob/796a876eee5dabd7e364550422c9a9ecbc1cc06d/app/src/main/java/com/android/purebilibili/feature/home/components/HomeTopTabFloatingDock.kt#L64-L143) / [底搜栏对齐](https://github.com/jay3-yy/BiliPai/blob/796a876eee5dabd7e364550422c9a9ecbc1cc06d/app/src/main/java/com/android/purebilibili/feature/home/components/BottomBarSearchContentLayout.kt) / [分类设置](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/settings/screen/SettingsScreen.kt#L1186-L1221)|工作台悬浮分段、选中指示器、底部搜索与导航对齐、设置分类独立进出。|
|Apple [Liquid Glass](https://developer.apple.com/videos/play/wwdc2025/219/) / [工具栏](https://developer.apple.com/design/human-interface-guidelines/toolbars) / Android [HorizontalPager](https://developer.android.com/develop/ui/compose/layouts/pager)|工具与内容分层、渐淡磨砂滚动边缘；页间位移由真实分页位置驱动。实色与光学档不替换输入或按钮。|
|[WakeUp 周表实物](https://www.wakeup.fun/images/mobile3.png) / [周视图实现](https://github.com/YZune/WakeUpSchedule/blob/5d439287a22a64b36d14c08c81bd9fc7bb9a53db/app/src/main/java/com/suda/yzune/wakeupschedule/view/fragment/ScheduleFragment.java#L224-L266) / [Etar 日手势](https://github.com/Etar-Group/Etar-Calendar/blob/6fb46d1606622aecc719b7e5dc15a48528768c94/app/src/main/java/com/android/calendar/DayView.java#L4184-L4202)|七日列、跨节课程色块、点击详情；横向翻页和纵向滚动分开。不搬源码、配色或截图；课程局部发光是本项目要求。|
|[Telegram 消息左右对齐](https://github.com/TelegramMessenger/Telegram-Android/blob/21f7d109da6ab3506c9e9577f98c6a38771ab335/TMessagesProj/src/main/java/org/telegram/ui/Cells/ChatMessageCell.java#L19055-L19067) / [按对话保存草稿](https://github.com/TelegramMessenger/Telegram-Android/blob/21f7d109da6ab3506c9e9577f98c6a38771ab335/TMessagesProj/src/main/java/org/telegram/messenger/MediaDataController.java#L7916-L7922) / [GitHub Alerts](https://docs.github.com/en/get-started/writing-on-github/getting-started-with-writing-and-formatting-on-github/basic-writing-and-formatting-syntax#alerts)|左右短气泡、固定输入栏、草稿不改投；提示分级且有可读文字。无云端草稿，不复制代码或图标。|
|[GitHub Actions 手动执行](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow#running-a-workflow)|同一处选择输入和执行一次；这里只借交互，拓扑和本地持久化沿用 JGraphT 与 PlannerApi。|
|[Breezy Weather](https://github.com/breezy-weather/breezy-weather) / [Auxio](https://github.com/OxygenCobalt/Auxio)|今天页的概要/细节排版；当前任务与队列之间的入口（Auxio 是原生 Views，不是 Compose）。|
|[Metrolist](https://github.com/MetrolistGroup/Metrolist) / [Mihon](https://github.com/mihonapp/mihon)|助理从收起到展开的层次；队列手柄及移动到顶/底。|
|Flutter [PiliPlus](https://github.com/bggRGjQaUbCoE/PiliPlus) / [LocalSend](https://github.com/localsend/localsend)|中文标签分组、多选排序；单一目的操作。只借信息结构，不搬旧视觉、播放器架构或插画。|

**时间轴与底栏。** [Structured 日视图](https://help.structured.app/en/articles/380546)在同一竖轴左侧标时刻、右侧读事件；StackLife 保留比例空白供五分钟拖放。参考 [Etar 的当前时刻线](https://github.com/Etar-Group/Etar-Calendar/blob/6fb46d1606622aecc719b7e5dc15a48528768c94/app/src/main/java/com/android/calendar/DayView.java#L2425-L2440)，分钟线从轴起画，不用标签覆盖整点；刻度列按系统字号实测文本宽度。[Etar 的 FAB](https://github.com/Etar-Group/Etar-Calendar/blob/6fb46d1606622aecc719b7e5dc15a48528768c94/app/src/main/res/layout/all_in_one_material.xml) 对应今天和工作台的页面级加号；队列、加号、助理和导航覆盖的区域不是时间轴落点，末项可滚到控件上方。导航和工具栏矢量取自 [Google Material Design Icons](https://github.com/google/material-design-icons)，Apache-2.0 许可随 APK 分发。

工作台「队列／栈」沿用 [BiliPai 首页浮动分段的内边距](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/home/components/HomeTopTabFloatingDock.kt#L295-L309)：48 dp 的槽位内，选中胶囊四周各收进 4 dp，普通字号下高 40 dp。字号变大时轨道随文字撑高；玻璃和实色档的轮廓、点击与横拖区域相同。底部导航尺寸独立。


## 动效与材质

**应用内连续性。** 四个根页、队列／栈和相邻日／周保留分页器，根页的助理输入框不参与翻页。层级导航不推走前一页：设置齿轮、加号、列表项和操作按钮按实际屏幕位置展开为目的页，参照 [Material Container Transform](https://github.com/material-components/material-components-android/blob/master/docs/theming/Motion.md#container-transform)。工作台按实体 ID 和标题位置配对[共享容器](https://developer.android.com/develop/ui/compose/animation/shared-elements/customize)：标题和正文随卡片展开，详情工具栏和底部输入框留在最终屏幕位置，由同一张卡片逐步揭开。源卡不可见或已删除时不缩回替代项。[Nav3 预测返回](https://developer.android.com/guide/navigation/navigation-3/animate-destinations)可反向拖动和取消，不改草稿或业务数据。助理历史与消息、添加课程的选周与预览都在原弹层内切换，不重开窗口。系统选择器和默认浏览器保留平台动效；系统动画比例为零或勾选「减弱」时，应用内直接切换。

返回时，工作台真实列表行及相邻项留在原位；共享边界使用不绘制的等大锚点，避免重新测量列表项或把文字采样到半像素位置。目的页在来源范围之外保持不透明，在真实控件范围内按 [BiliPai 共享容器交接](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/navigation3/SettingsContainerMotionPolicy.kt) 揭开原有材质和文字。**抽屉例外**：点课程、历史、添加课程或拓扑排序时用 [Android `ModalBottomSheet`](https://developer.android.com/develop/ui/compose/components/bottom-sheets) 从底部抽出，返回或下拉则滑回底部，不把源按钮放大；抽屉内选择条目不重开窗口。

**联盟系统能力（M6 单列验收）。** 依据 [ITGSA SharedViewDemo](https://gitee.com/itgsa_sharedviewkit/SharedViewDemo)。`gsai.sdk:sharedview-kit` 运行时调用 `ViewAnimationManager.isViewAnimationSupported()`，不按品牌猜。仅在协议支持、动效允许、源卡片完整可见时，对队列事件/栈帧卡片用非导出 `EntityDetailActivity`，复用同一详情 Composable，Intent 只传实体类型和 ID。用 `PixelCopy` 取被点卡片的 window 矩形，不把整屏 `LocalView` 当卡片。按 Kit 能力约定区分屏幕/窗口坐标、转换 bounds，圆角转 px，交给 `makeViewAnimationOptions(bitmap, bounds, radius, …)`；成功只让系统播一次。返回按实体 key 刷新落点，在详情 Activity 的 `finish()` **之前** `overrideViewAnimationTransition`；源丢失跟随系统。能力为 0、options 为空或取图失败，走同一应用内详情路径，不叠动画、不阻断导航。

依赖候选为[官方 HTTPS 固定提交的 1.0.0.5 AAR](https://gitee.com/itgsa_sharedviewkit/SharedViewDemo/tree/b449a426a340f1827d942592bddf0a416eae3ac4/app/libs)；核对来源/授权，记录并校验 SHA-256，不用示例的 HTTP 内测 Maven 或动态 `+`。[NOTICE](https://gitee.com/itgsa_sharedviewkit/SharedViewDemo/blob/master/NOTICE) 的 MIT 只覆盖示例，SDK 授权另计。**正式分发许可和真实支持设备均未核实。** 许可明确后才以单一发行包按能力分支；此前不得分发含 SDK 的包，普通版只含真实 Compose 转场。联盟验收仍受阻，模拟器截图不能证明系统 OPEN/BACK，更不能称已支持或已获金标认证。

本地实验变体只接受 `-PstacklifeKitAar=/绝对路径/sharedview-kit-1.0.0.5.aar`，SHA-256 必须为 `7c0937ecde545a262619e5fa19d56a21b0ad3fd8013cbc4fe058c497808702bd`。`./gradlew -PstacklifeKitAar=… :app:assembleKitLab` 生成独立 `.kitlab`，只在获准设备本地测试，不交付；`StackLifeKit` 日志仅记协议值。普通 `:app:assemblePreview` 不需要 AAR，也不会打入适配器或详情 Activity。

**可选光学层。** 壳体沿用 [BiliPai FloatingDockChrome](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/home/components/FloatingDockChrome.kt)：Miuix `drawBackdrop` 采样 → 调色与模糊 → 透镜 → `drawEdgeStroke`。随手机倾斜转动主光源，次光源固定；矮壳体按相对高度减弱折射与边光，不加整圈实线。透镜的普通／色散着色器直接取自 [BiliPai LiquidLens.kt](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/design-system/src/main/java/com/android/purebilibili/core/ui/effect/LiquidLens.kt)（该文件独立标明 Apache-2.0）；[Miuix 边缘着色器](https://github.com/compose-miuix-ui/miuix/blob/d27cbb0b375912cdf42670553fdb564d8ff7fc23/miuix-material/src/commonMain/kotlin/top/yukonga/miuix/kmp/material/EdgeStrokeDrawing.kt)通过固定版本 `0.9.5-beta02` 调用。页面和对话里的助理共用一个编辑器：玻璃无论是否聚焦都只画材质边光，不叠输入框描边；实色在深色静置时保留可辨边界，编辑时用主色边界。不采样登录网页、模型密钥或地址输入区。

浮动导航、队列／栈和作息分段都可横拖水滴，松手选定、取消保留原项；点按、键盘和 TalkBack 仍使用原来的选项。玻璃档采样真实页面和壳体，按住时向四周有弹性，释放后回到分页器的位置；实色档不建立透镜。玻璃课格恢复有深度的透镜：透过有色材质能看到实际节次线在两侧弯折，按住时透镜和内容一起轻微放大；不在课格里另画装饰弧线，白字也不参与背景折射。材质页与周视图共用 `PeriodGrid` / `CourseTile`；关闭玻璃时课程变为不透明实色，色相、位置与点击区域不变。外观编辑沿用 [Apple Sheets](https://developer.apple.com/design/human-interface-guidelines/sheets)：顶栏取消／保存，居中重置只影响当前分组草稿。

流程图「生成拓扑排序」与「添加节点」是两个独立的胶囊，中间留 8 dp 空隙，没有共用底板。操作单按 [BiliPai 的抽屉握柄](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/design-system/src/main/java/com/android/purebilibili/core/ui/AppSheetComponents.kt#L682-L695)将 36×5 dp 的可见握柄与 56×48 dp 的可点区域分开。目标选择参照 [BiliPai 的弹出选项行](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/core/ui/popup/AppGlassPopupHost.kt#L1474-L1534)：选中行用材质底和 20 dp 尾部勾选，不另放 MD3 单选圆点。看清顺序后可直接加入队列或存为栈帧，两者不是互斥模式。

课格先对真实节次线做 [Miuix 高斯模糊](https://github.com/compose-miuix-ui/miuix/blob/v0.9.5-beta02/miuix-blur/src/commonMain/kotlin/top/yukonga/miuix/kmp/blur/internal/BlurEffect.kt)，再折射；白字最后绘制。周表沿用 [BiliPai 的渐变模糊](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/home/components/OfficialProgressiveTopBlur.kt)：顶栏与星期／日期共用一个取自滚动网格的 [ProgressiveBlur](https://github.com/compose-miuix-ui/miuix/blob/v0.9.5-beta02/miuix-blur/src/commonMain/kotlin/top/yukonga/miuix/kmp/blur/ProgressiveBlur.kt)。渐变从时间条下沿上方 24 dp 开始，恰好止于星期／日期行的实际下沿；下方第一行课表像素不再叠加顶部模糊。不单独模糊时间条，不挪动课程或扩大日期点击区；周次与日期文字绘在效果上方。添加课程的顶栏、表单组、选周和核对页沿用当前材质。关闭玻璃、减少透明度或增强对比时，表头使用同样大小的不透明表面。

玻璃仅在 API 33+、硬件加速、非低内存/省电、无减少透明度/高对比要求时可用。否则提示「当前使用实色」及原因，不把模糊称为折射；关玻璃完全卸下光学层。按 [Google 无障碍标准](https://developer.android.com/guide/topics/ui/accessibility/apps)，触控目标至少 48×48 dp，普通文字对比 4.5:1、大字 3:1；TalkBack 读状态并有等价非拖拽操作。系统字体缩放、edge-to-edge 安全区、输入法和旋转都不能遮操作。减少动态与减少透明度分开处理。

## 研发分工与交接

这些是**开发职责**，不是手机里运行的 Agent 群。根 [AGENTS.md](../AGENTS.md) 是短入口；任务契约放 Issue/当前会话，只写一个结果的目标、参考及许可、写集与依赖、不改什么、输入 → 可观察结果。

|角色|职责与交接物|
|---|---|
|负责人 / 集成 Agent|给验收输入和预期，冻结接口、写集；维护公共构建、schema/迁移、根导航和契约。集成后对实际证据负责；小改可兼任实现。|
|研究 / 交互 Agent（按需、只读）|仅在新视觉、平台 API、外部格式需要时介入，给一手链接/本机位置、借用点、许可和关键帧/失败路径，不另造架构或重开已批设计。|
|实现 Agent|限域交付数据 → 命令 → 界面 → 相关用例的纵向切片，沿用已选组件；共享契约冲突交回负责人。给可复现输入与未验项，不自行宣布验收。|
|独立验收 Agent（只读）|先看漏做/多做，再看质量与运行证据；UI 看截图，动效看录屏，数据看事务后与重启状态。只给「通过 / 需修复 / 证据不足」，不验收自己的实现。|

```mermaid
flowchart LR
    G[选一个可验证目标] --> C[冻结契约与所有权]
    G --> R[必要时查来源或做关键帧]
    R --> C
    C --> I[实现纵向切片]
    I --> V[负责人集成并取证]
    V --> Q{独立验收}
    Q -->|具体偏差| I
    Q -->|符合目标| D[交付并选择下一目标]
```

默认单实现者。接口冻结、切片独立且写集不相交、确能减少工作才并行，常规最多两位；如 M2 轴和 M4 画布可分包，但两方不同时改 Room 迁移/根导航。按本项目、官方组件、授权库、最小适配的顺序找实现；新依赖/模块/抽象须对应当下缺口。禁止假数据、假回复、假成功与为过检查弱化断言。负责人收集最窄真实证据放 PR/会话，不提交私密样本，不建每轮目录或例会流水线。偏差以「要求 → 实际 → 偏差」退回实现者，同边界反复失败先修契约；缺条件只列该项未验。只在需决策的阻塞、验收点或完成时通知，不自动发布/合并；只为会复发的实际错误增补规则。

**依据及归属：**[Lauren Tan 署名的 xAI Engineering Lead 模板](https://x.ai/bot/marketplace/bots/engineering-lead)借的是沿用上下文、负责人跟到结果（派发不等于完成），不是她规定了以上角色。[xAI 工程实践](https://x.ai/bot/guides/grok-bot-for-engineering)作者是 Lingxi Li，借其证据回流。另参考 [Codex 的 AGENTS.md 约定](https://developers.openai.com/codex/guides/agents-md)作短入口、[GitHub Spec Kit 项目规则](https://github.com/github/spec-kit/blob/main/AGENTS.md)作规格 → 行为正反例、[Superpowers reviewer 契约](https://github.com/obra/superpowers/blob/main/skills/subagent-driven-development/task-reviewer-prompt.md)作先符合性后质量的验收顺序。[Android 官方 skills](https://github.com/android/skills)按具体 Compose/性能疑难查阅，不引入整套编排 CLI。

## 验收方法

**M0 不需要 Gradle。** 从根规则入口应能找到华科提取代码与许可，推演帧 `[A,B]` 恢复到 `[X]` 的结果，指出模型提案后谁能提交，以及解释为什么模拟器截图不能验联盟能力或证明金标认证。两文件可独立阅读、未把未实现项标为完成，即达到本轮目标。

**开发环境。** 安装 **Android SDK Platform 37.2**（不只是 `build-tools`）；工程 DSL 用 `compileSdk { version = release(37) { minorApiLevel = 2 } }`。启动专用 API 37 手机 AVD 或连接获授权的测试手机，`adb devices -l` 须见 `device`；不用个人主账号/日程做破坏性实验。项目已带校验分发包的 Gradle wrapper，在根目录执行：

```bash
export ANDROID_HOME="$HOME/Android/Sdk" JAVA_HOME=/usr/lib/jvm/java-17-openjdk
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
./gradlew :app:installDebug
adb shell am start -n io.github.nakanomk.stacklife/.MainActivity
```

**M1 复现：** `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.github.nakanomk.stacklife.acceptance.WorkspaceTest,io.github.nakanomk.stacklife.acceptance.WorkspaceUiTest`。每个用例使用独立的文件型 Room 数据库；Compose 测试运行同一工作台和导航。数据库基线在 `app/schemas/`，后续变动须保留迁移路径。APK 在 `app/build/outputs/apk/debug/app-debug.apk`。

M1 首验在 Android 17 / API 37 x86_64 专用 AVD 上通过 12 项仪器测试，涵盖三种策略、过期/重复提案、第二条快照插入失败的回滚、部分恢复和拖排/菜单移动。保存中重建 Activity 的用例锁住真实 Room 写事务：表单只恢复请求 ID，续等 ViewModel 的原回执，放锁后只创建一项并退出；若进程丢失回执则提示核对，不重发命令。

安装包另经实际界面压栈、旋转和 `am force-stop` 冷启动：队列仍为 `[A,B,X]`，历史帧保留两项、剩余零项；取消系统返回手势仍在原帧详情，完成手势才回到栈。以上不代证实体机性能、TalkBack 实机体验或联盟能力。后续阶段的纯 Kotlin 用例可用 `./gradlew :app:testDebugUnitTest --tests '*GoalOrderTest'` 等按类选择，不预造空测试。

**M2 复现：** 在专用 API 37 设备运行 `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.github.nakanomk.stacklife.acceptance.DaySlotTest,io.github.nakanomk.stacklife.acceptance.DayTimelineTest`。前者覆盖事务、所有权、重开和当地日边界；后者向真实界面发送长按、移动、松开、取消及无障碍点击事件。连同 M1 回归共 **21 项通过**。其中一项在手指静止时推进帧时钟，检查边缘滚动改变候选时段；并发改动后松手不得写入。

**升级与无障碍实测：** 在 Android 17 x86_64 测试 AVD 保留 M1 安装数据，以 `adb install -r` 覆盖启动 v0.2.0；数据库版本 1→2。原四张业务表导出的 SQL 逐字节相同（5 个任务、3 个帧、7 条快照、修订 14），新占位表为空。在另一台 Google Play API 37 AVD 启用系统 TalkBack 17.0，实际触摸聚焦并双击「安排时间」，键盘输入 15:45；同一个队列 ID 经 16:00 改时、取消后仍在原位。会话附两条操作录屏；未评估语音播报质量或实体机性能。

**M3 复现：** `./gradlew :app:testDebugUnitTest --tests '*HustImportTest'`（7 项）；专用 API 37 设备运行 `./gradlew :app:connectedDebugAndroidTest`（含 M1/M2 回归共 33 项）。`CourseConfirmationTest` 在 Room 写事务被占用时确认导入/移除并重建 Activity，两次操作分别只写一次；`CourseConflictBoundsTest` 检查密集冲突拒绝时不改库。设备上从系统选择器导入 [`hust-week-acceptance.json`](../app/src/androidTest/assets/hust-week-acceptance.json)，明确排除 `实践`，确认前学期/课次为 0/0，确认后为 1/3，再导入仍三次。冬令当天拖到 15:00 被拒，同一任务在 15:35 紧接课程成功。v0.2.0 → v0.3.0 原地升级，五张原业务表 SQL 导出逐字节一致，保留 5 个任务、3 个帧和修订 14。

**v0.3.1 定向回归：** `HubLoginNavigationTest` 在真实 WebView 中用本地 HTTPS 响应复现「HUB → 第三方认证页（含另一域的脚本）→ HUB 总课表」，检查第三方不可提取、返回后可提取。`WorkspaceUiTest.addTaskFloatsAboveCenteredNavigationOnTodayAndInTheQueue` 检查圆形加号在胶囊上方且不挤偏导航，并从今天页实际创建一项队列任务。连同投影、Cookie 清理和拖放回归，API 37 设备定向 10 项通过；这些用例不替代本人认证后的在线验收。

**v0.3.2 手机导入：** Android 17 上实际点击「用 Chrome 浏览 HUB」进入 Chrome 145 的 `CustomTabActivity`；两个入口都从 HUB 到达 `pass.hust.edu.cn` 的「您正在登录HUB系统」表单，返回可回到来源选择。未输入校园账号。`HubLoginNavigationTest` 用本机 HTTP 302、跨站验证 Cookie 和用户点击打开的新窗口验证往返；`HubMobileImportTest` 在手机显示合成总课表，通过「总课表 → 提取 → 核对 → 确认」写入一门课，确认前 Room 未变。连同 `HubProjectionTest` 共 5 项设备用例通过；`HustImportTest` 7 项通过。v0.3.1 可覆盖安装。

**M4 复现：** `./gradlew :app:testDebugUnitTest --tests '*GoalOrderTest'` 验稳定排序与非法图；专用 API 37 设备运行 `GraphTransactionTest`、`GraphEditorTest`。事务用例还覆盖同批「建图 → 生成 → 部分恢复 → 排程」、旧修订/重复确认拒绝和最后一次写边失败时整批回滚。v0.3.2 → v0.4.0 原地升级后，七张旧业务表（含任务、帧、快照、占位与课表）的 SQL 导出逐表一致，新增图表为空。手机上可从依赖列表点选前置和后继，也可直接从节点箭头拖到后继；两者写入同一关系。

JVM 上 5 项排序用例、Android 17 上 6 项图相关仪器用例通过。触控覆盖重叠节点的连线落点、取消与过期拖动；确认期间重建 Activity，放开 Room 写锁后只生成一帧，再重建仍回到同一帧。Google Play API 37 AVD 实测空白处平移、双指缩放；启用系统 TalkBack 17.0 后，可聚焦「先做 A，再做 C」并双击选择 D、进入四项目标预览。不据此宣称实体机性能或语音质量。

**M5 复现：** `./gradlew :app:testDebugUnitTest --tests '*ChatTransportTest' --tests '*PlannerToolTest'`：16 项通过，涵盖 HTTPS 路径、取消、拒绝转发密钥、协议、字段投影及范围。Android 17 / API 37 上 `AssistantProposalTest` 6 项、`ConnectionStoreTest` 2 项通过。用仅在测试包中的回环 HTTPS 服务实际经过网络、Keystore 和文件型 Room；确认前三节点两边的计划不存在，确认后仅写一个修订，生成一帧剩两项，查资料保留同一任务 ID 并排到本地 16:00–16:30。另验取消、旧修订、重复确认、401、越权、只改时长保留私密备注，以及核对过的课程草稿导入。

在 Google Play API 37 AVD（1080×2340、440 dpi、字体 1.0）由 v0.4.0 覆盖安装 v0.5.0，打开升级前手建的四边菱形并实际点击「一键整理」，四个节点和全部连线均可见。`GraphEditorTest.arrangeLayersFollowAllEdgesAndKeepExistingFrameAndOrder` 校验缩放后的卡片和连线手柄都在画布内，`GraphTransactionTest.diamondSkipsUnrelatedTemplatesAndNeverRewritesFramesOrQueue` 校验现有图只改依赖时仍以图名展示。未配置服务能返回手动界面；软件键盘弹出时，半屏面板的输入和发送仍可见。以上不代证真实外部模型的协议兼容性或回答质量。

**M6 复现：** 在 Android 17 / API 37 运行 `AppearanceTest`、`AppearanceResourcesTest`。7 项检测覆盖草稿取消与保存、跨组重置和并发覆盖、冷读后的目的地/副标题、横屏双列操作互不遮挡、系统栏预览回退、色彩角色文本对比，以及彩色/单色启动器前景均在安全圆内。`PlannerToolTest` 的 9 项包含设置范围、字段类型和导航排列验证。普通包由 v0.5.0 原地升级后仍能看到已有待排任务；实际强制停止后以所选的深色、贴底导航和工作台冷启。

Google Play API 37 AVD 上，360dp 宽、字体 200%、TalkBack 17.0 实际聚焦并双击右下 `+` 进入任务编辑器；横屏同倍率分别点到时间编辑与新增入口。取消边缘返回手势留在原详情，完成手势才回队列。AOSP API 37 录下同一份 30 项队列实色/折射滚动对照；切省电模式、以 `debug.force_low_ram` 重启测试系统后，均显示具体实色原因。`AppearanceBenchmark` 两档三种操作的 dry run 全部跑通，**不是**固定真机 P95 结论。仅本地 `.kitlab` 在 API 37 AVD 取得实际协议值 `0`，任务往返仍留在 `MainActivity`。协议 `>0` 的双向转场、打断、落点丢失及 SDK 分发许可未验。

**v0.6.1 截图复审。** API 37 上原地升级，使用同一份两项队列对照工作台；另以 30 项队列在同一位置、同一滚动手势录制实色和玻璃。第一版玻璃仍能读出输入条下面一行任务的字，最终取 BiliPai 磨砂档的 10dp 扩散、54% 主题着色，去除锐利背景混合，保留 8dp 边缘折射；复拍后不再出现两层文字。360dp、200% 字号的横竖屏保留独立加号，横屏点待排行能进入时间编辑。1800×2420、440 dpi 窗口实际开关 Gboard 并继续输入，草稿保留，导航随键盘收起和恢复。

本次 24 项 Android 定向用例与 9 项请求/传输 JVM 用例通过，涵盖预设与换站密钥、纸飞机与 IME 授权、差异确认、草稿跨尺寸、工作台和时间轴。截图来自 Android 17 模拟器；无物理设备或真实模型密钥，未据此判断真机帧率或外部模型回答。

**v0.7.0 运行截图复审（Android 17 / API 37 模拟器）。** 在同一份本地导入的两周、六门课程上对照升级前后。1080×2340、440 dpi、系统字体 100%：玻璃/实色的逐个课程边界相同。截取课程名白色字芯与文字区的主要底色，六门课中最低对比度分别为浅色玻璃 5.40:1、浅色实色 6.45:1、深色玻璃 8.51:1、深色实色 7.74:1；标准是 [Android 小字 4.5:1](https://developer.android.com/guide/topics/ui/accessibility/apps)。上滚到底，第 12 节的 22:20 结束时间完整露在输入栏上方。

录屏逐帧可见四个根页平移，草稿和标注不动；设备用例核对焦点、同一输入节点 ID、边界与原日期授权。Tab/Shift+Tab 不进入隐藏页。实际把 `Review → Ship` 追加到已有队列，原有两项保留；菱形去重、重复点击、修订过期、一次存帧、按页恢复外观、日期/周横滑与冲突拖拽另由设备用例验证。本轮分批通过 41 个不同 Android 用例及 13 个 JVM 用例。会话截图来自本地 HTTPS 验收服务；未使用外部模型密钥，录屏不作物理设备帧率结论。

**v0.7.2 课表配色复审。** 八个底色取自 WakeUp 官方商店[浅色白字周视图](https://is1-ssl.mzstatic.com/image/thumb/PurpleSource211/v4/ea/24/ff/ea24ff53-5522-1793-2759-0e5f55df649d/8f020f24-d925-446a-bdba-41ba3eedf0d2_Apple_iPad_Pro_13_Inch_Screenshot_0.png/576x768bb.png)的课块内部，不取壁纸或品牌色。课程超过八门时在相邻取样色之间补色。浅深主题共用色板；玻璃保留底下的明暗，白字只加贴近笔画的细灰边。

在同一 API 37 模拟器、同一学期与周次、100% 字号下，对照了浅深主题的玻璃和实色截图。实色中「数据结构」为杏色 `#F3C383`，「大学物理」为薄荷色 `#8AE8D8`；浅色玻璃中分别为 `#F4C78D`、`#93E9DB`。设备用例验证了三件事：32 门课各有不同颜色且都在参考明度及饱和度范围内；换周、换教室或重启不改变分色；课程名、教室和冲突标记均能渲染出白色笔画和有对比的字边。

**v0.8.0 运行截图复审。** 在同一学期、1080×2340、440 dpi、系统字号 100% 的 API 37 模拟器上，「数据结构」中部的节次线可透过有色课块，切换实色后消失；课程位置不动。将今天的时刻线滚过固定的「＋」，圆内出现随背景移动的折射光带，圆外仍是直线。分别检查了浅色、深色、设置页去除描边和保存后冷启。浅色底配无描边白字的对比较低，保留描边为默认。截图与录屏不代表物理设备的帧率。

**v0.9.0 交互复审（API 37 模拟器）。** 从已有周表实际录入 `Lab / E101 / 周六第 1–2 节 / 第 1、2 周`，核对预览中的两次日期，在课格打开详情并确认移除。将时间轴上的 `09:00–09:30` 从下端点拖到 `09:45`，松手前显示预览，保存后仍从 `09:00` 开始。日／周箭头录屏和中间帧用例检查进入页与退出页接边、导航不动。实录中系统键盘尚有按键可见时悬浮导航已出现，第一次返回后输入框保留 `Hello`；从助理面板系统侧滑回退时底页没有重建。

**材质复审。** 同一周、同一窗口下，玻璃和实色的七个课块边界一致。体育课内的节次分隔线在实色中不可见，玻璃中可见；按住课块后线在块内弯折，块外位置不动，字不随之变形。今天页的时刻线经过「＋」时在圆内偏移，圆外保持笔直。Android 8（API 26）模拟器实际安装并冷启同一签名包，设置明确提示「当前使用实色：折射需要 Android 13 或更高版本」。

**v0.10.0：水滴、长课格与连续转场。** API 37 模拟器实录：水滴横拖在松手时换页，上提／下压后经过中间帧归位，镜缘不再切字或映出第二份图标。以同一门六节课对照，旧版分隔线两侧相对空列最多偏离 26px；新版五条分隔线在五个横向采样点均对齐。设备用例另覆盖 4／6／12 节、半宽并课、按住和滚动。

任务／栈帧卡片伸展成详情正文，顶栏独立横移；实录中侧滑一半、反向取消、再返回都保留同一任务。200% 字号下检查了五个手势进度，标题不穿过返回按钮。13 项定向设备用例通过。签名普通包从 0.9.0 覆盖安装到 Android 16 真机，系统回读 0.10.0（15）；真机只验安装，不据此声称系统 Kit 支持或帧率。

**v0.10.1 复审。** 在同一台 OnePlus PLR110 的深色模式下查看了 BiliPai 首页悬浮栏、展开的搜索输入与 StackLife。StackLife 助理空输入框上下边缘中点与框内底色的真机截图取样，从旧版 1.0:1 提高到约 5.0:1；只截取控件，不保存个人日程。API 37 用例在页面和对话面板分别检查玻璃与实色输入边界至少 3:1。课表另在 4／6／12 节课格核对横线折射、按压与滚动；关闭玻璃则横线不透出。常规／200% 字号、导航松手换页及 RTL、同课跨周配色均有定向设备验证。

**v0.10.2 复审。** API 37 模拟器上用同一份课表、同一窗口比较：在同一长课中心，三条真实节次线的半峰宽均从 4 px 增到 10 px，白色课名未被滤镜处理。滚动课表时能在固定的星期文字背后看见模糊课色；实色档日期仍可点，不透出课色。今天页在展开与收起的录屏中都有小球和完整列表之间的几何中间帧，不是两页交叉淡化。

**v0.10.3 复审。** 带三项待排任务从 0.10.2 覆盖安装后，首次打开今天即展开队列；同一模拟器上，展开和收起时轴下沿均为 `y=1944 px`，助理输入区始于 `y=1955 px`。纸飞机与键盘发送均不先弹核对页；本地 HTTPS 验收中，改数据范围、看历史、删除对话均未触发模型请求。另在飞行模式下强停冷启，仍能打开历史原文。USB 覆盖安装后 OnePlus PLR110 的包管理器回读 0.10.3（18）。

**v0.10.4 复审。** API 37、440 dpi：收起的队列球与加号均为 154 × 154 px。队列展开和收起时，时间轴下沿与助理输入栏上沿均为 `y=1955 px`；末端三个像素采样位置仍有轴线。第 11 周向第 12 周拖动，手指尚未松开、11/16–11/22 的日期仍在画面内时，标题已是「第 12 周」。事件视图把 09:30–11:00 显示为一行「空闲 · 1 小时 30 分钟」。用 0.10.3 写入的对话覆盖升级后可以续聊，消息仍在同一条记录；另用本地 HTTPS 服务验证上下文只取本对话最近 12 条文字。

**v0.10.5–0.10.6 复审。** 按 OnePlus 上的参考画面对照：API 37、1080×2340、440 dpi，时间视图滚至次日 00:00；队列展开和收起时，日末标签下沿、轴线末端、助理输入框上沿均为 `y=1955 px`，间隔 `0 px`。像素回归检查最后 1、4、8 px 仍有线；23:30–00:00 的任务在收起队列后可直接点开，拖进助理不排程。事件视图仍贯穿短列表。Android 8 和 17 均实际切换中英文，选择中文后强停冷启仍为中文；API 37 系统改法语、应用选跟随系统时为英文，用系统应用语言改选中文立即生效。OnePlus USB 覆盖安装后回读 `0.10.6 (21)`。

**v0.10.8 复审。** 画面验收使用 API 37 模拟器。440 dpi 同一工作台截图中，队列选中底的中心段从 83 px 增到 110 px，点击区仍高 132 px；玻璃／实色两档点上边缘均能选栈，沿轨横拖可回队列。课表在 320、440、560 dpi 下滚动时，日期行内仍有磨砂，下沿外第一个像素起的网格分隔线与清晰处相同，日期仍可点开。深色任务详情返回时，原行与邻项不换位；逐帧覆盖落位、销毁、预测返回反拖，以及编辑器打开键盘后取消返回仍保留草稿。流程图针对真实背景变色验证握柄和选中行：玻璃透色、减少透明度不透色；换目标、加入队列、存栈和滑动关闭均通过。

**v0.10.9 复审。** API 37、1080×2340、440 dpi 上，以 24 个合成课次从差异页顶部确认导入；底部确认仍覆盖事务进行中旋转的场景。课格和历史的开合录屏显示抽屉从屏幕下沿进出，背景不横移。实测栈帧中编辑后恢复的是修改过的原任务，历史快照没有变化。系统文件选择器成功导出事件日志及含 78 行原始帧计时的报告（模拟器，不作为真机帧率）。OnePlus USB 覆盖安装 `0.10.9 (24)`，设备上基础 APK 的 SHA-256 与关于页和构建产物一致。HUB 说明和合成数据的提取流程已验证，未代登录个人账号。

**v0.10.12 · 抽屉与卡片。** API 37 隔离模拟器，1080×2340、440 dpi。课程阅读、手动录课、拓扑预览及助理／历史使用同一半高 → 全高窗口；实测上拉、回拉、IME 交接和旋转保留表单。队列、栈和图条目把标题、时间、数量及笔记分开排版，200% 字号不缩字。19 个定向设备用例覆盖可见高度、内部返回、卡片往返、手势取消和相邻行占位；不是联盟真机或绘帧性能证据。

|本地实现|固定来源、许可与适配|
|---|---|
|`appearance/PlannerPopups.kt`、`courses/{CourseHome,ManualCourseSheet}.kt`、`graphs/GoalReview.kt`、`assistant/{AssistantSheet,ConversationHistorySheet}.kt`|[BiliPai `resolveAppModalLayoutSpec`](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/design-system/src/main/java/com/android/purebilibili/core/ui/AppSheetComponents.kt#L118-L141)（GPL-3.0）；[AndroidX `BottomSheet`](https://github.com/androidx/androidx/blob/296313a488a01c84ddcb0801d4efee640a14070c/compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/BottomSheet.kt#L293-L306)（Apache-2.0）。采用手机全高壳、原生锚点／嵌套滚动；应用决定何时允许隐藏或先退内页。|
|`transitions/{SceneMotion,RouteMotion,PaneMotion,DetailCard}.kt`|[BiliPai `VideoCardReturnTimeline`](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/core/ui/transition/VideoCardReturnTimeline.kt#L29-L65)（GPL-3.0）。同一进度驱动几何和前景交接，删除来源时退为普通转场，不取播放器代码。|
|`workspace/{WorkspaceScreen,Frames}.kt`、`graphs/{GraphsRoute,GraphEditorRoute}.kt`|[Miuix `Card`](https://github.com/compose-miuix-ui/miuix/blob/d27cbb0b375912cdf42670553fdb564d8ff7fc23/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/basic/Card.kt)（Apache-2.0）及 [BiliPai `AdaptivePreferenceComponents`](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/design-system/src/main/java/com/android/purebilibili/core/ui/components/AdaptivePreferenceComponents.kt#L760-L805)（GPL-3.0）。借内容内边距及标题／支持文字层级；保留 Material 字体、事务和实体转场，不引入 Miuix 窗口和资源。|

**Markdown 与笔记。** 阅读器、消息和本地笔记共用 GFM，任务框只读，远程图片不取网。编辑器保留原文及原生选区；长笔记不进 Bundle。API 37 隔离模拟器、1080×2340、440 dpi：同一合成任务升级前显示源码，升级后显示勾选框、粗体、表格及可复制的缩进代码；200% 字号深色下，滚动可达表格两列与代码复制。Fcitx5 Android 0.1.3 的 Pinyin、Anthy、Hangul 分别确认了「你好」「日本」「한글」。后台终止进程后由最近任务恢复，未保存笔记仍在，明确放弃才还原旧文。另有定向用例覆盖 100 KB、IME composing、链接、快照、父草稿取消、过期修订及草稿文件丢失。

|本地实现|固定来源、许可与适配|
|---|---|
|`markdown/PlannerMarkdown.kt`|[Mike Penz `Markdown` 0.46.0](https://github.com/mikepenz/multiplatform-markdown-renderer/tree/v0.46.0/multiplatform-markdown-renderer-m3) 与 [JetBrains Markdown 0.7.17](https://repo.maven.apache.org/maven2/org/jetbrains/markdown-jvm/0.7.17/)（Apache-2.0；渲染库另含 MIT 通告）。[GPTMobile `ChatMarkdown`](https://github.com/Taewan-P/gpt_mobile/blob/e3a14c38b59012c88bc78bf327050ecffa44798f/app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatMarkdown.kt)（GPL-3.0）的代码复制行为。适配本地链接白名单、宽块滚动、源码缩进与禁自动取图。|
|`markdown/MarkdownComposer.kt`、`markdown/kern` 同名输入／输出变换、样式、scanner、parser、element、list syntax、projection、engine|[Kern editor 与 parser](https://github.com/iamkeeler/kern-android-markdown/tree/6b1df7d67c9fb47df654f4063144091ab5defe0e/app/src/main/java/com/attachdesign/kern)（Apache-2.0）。仅移植编辑闭包，移除智能标点和随机段标识；原文不改，移动选区复用解析。|
|`notes/{NoteDraft,NoteEditorScreen}.kt`、任务与节点编辑入口|[Telegram `getDraft/saveDraft`](https://github.com/TelegramMessenger/Telegram-Android/blob/21f7d109da6ab3506c9e9577f98c6a38771ab335/TMessagesProj/src/main/java/org/telegram/messenger/MediaDataController.java#L7908-L7940) 只借「按身份恢复本地草稿」的行为，不移植代码。应用自行管理私有草稿文件、原始 UTF-16、接受／取消和 PlannerApi 修订校验。|

**对话图片与本地提案。** `assistant/AttachmentStore.kt` 按 [GPTMobile v0.9.1 `FileUtils`](https://github.com/Taewan-P/gpt_mobile/blob/e3a14c38b59012c88bc78bf327050ecffa44798f/app/src/main/kotlin/dev/chungjungsoo/gptmobile/util/FileUtils.kt#L310-L408)（GPL-3.0）先读尺寸，按真实方向重编码，发送的字节就是可放大的本地预览。`ChatDraft` 区分准备、就绪、失败；`ChatTransport` 只为本次明确发送的消息流式写入有序图片。消息左右排列、输入框上方缩略条只参考 [RikkaHub 3.3.1 `ChatInput`](https://github.com/rikkahub/rikkahub/blob/3.3.1/app/src/main/java/me/rerere/rikkahub/ui/components/ai/ChatInput.kt#L614-L640) 和 [Telegram `ChatAttachAlert`](https://github.com/TelegramMessenger/Telegram-Android/blob/21f7d109da6ab3506c9e9577f98c6a38771ab335/TMessagesProj/src/main/java/org/telegram/ui/Components/ChatAttachAlert.java#L4895-L4909) 的行为，不移植两者代码或资源。系统选图遵循 [Photo Picker](https://developer.android.com/training/data-storage/shared/photopicker)，API 37 实际选择两张合成图片；API 26 实际打开 DocumentsUI，没有申请全图库权限。

`planner/ChangeSnapshot.kt` 保存事务的前值与后值；`assistant/ChangePreview.kt` 与 `ChangeDiagrams.kt` 复用本地卡片、日轴和 DAG 几何（[KotlinFlow 1.0.1 `components/MiniMap.kt` 源码，MIT](https://repo.maven.apache.org/maven2/io/github/joaonart/kotlinflow/1.0.1/kotlinflow-1.0.1-sources.jar)；完整通知随 APK）。仅模型可见的字段由 `ToolProjection` 逐项生成。Room v9 的旧 NOTICE 原文不变，新历史图没有可执行的 proposal ID；历史续聊只取最近 12 条文字，旧图片需再次附加。外部账户服务可用性不能由本机 TLS 测试端点证明。

**手动课程与导入。** `courses/ManualCourseSheet.kt`、`CourseTermFields.kt` 和 `HustImportScreen.kt` 沿用已有学校解析器与 `PlannerApi`，不共用覆盖操作。手动流程逐步选学期、填课程、选周次、核对差异；新学期 ID 由本机生成。草稿的任意一步可返回或重建，只有事务回执结束提交流程。校方／文件导入先选目标课表，错误行单独更正，原始行仅按需展开，长核对页顶部和底部都可确认。视觉分组只借 [Miuix Card](https://github.com/compose-miuix-ui/miuix/blob/d27cbb0b375912cdf42670553fdb564d8ff7fc23/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/basic/Card.kt) 的标题与支持信息层级，以及 [NiA ForYouScreen](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/feature/foryou/impl/src/main/kotlin/com/google/samples/apps/nowinandroid/feature/foryou/impl/ForYouScreen.kt) 的真实选择／显式完成行为；两者均 Apache-2.0，不移植资源。API 37 实际以 200% 字体滚动并提交 6 课次；API 26 复测新建、编辑、取消与删除。校方本人在线登录不以测试夹具代证。

### v0.10.12 排程、链接、倒数日与外观

|用户可做什么|写入和恢复的边界|实现与来源|
|---|---|---|
|安排重叠事件、零分钟单点和不限结束日的每日系列；在时间或事件视图点 `+N` 查看整组。|最多两列是显示规则，不是保存上限。空闲只扣非零区间的并集。每日按原始本地日期标识；改本次、之后或整个系列不会把跨日移动变成第二份事件。|`today/TimeGridPlacement.kt` 适配 [FullCalendar Standard timeGrid 6.1.22](../app/src/main/assets/licenses/FullCalendar-Standard-MIT.txt)（MIT）；`planner/DailySegment.kt` 以 [dmfs 0.17.1](../app/src/main/assets/licenses/dmfs-Recurrence-Apache-2.0.txt)（Apache-2.0）枚举有界日期，时区、跳日和例外由本机解析。|
|为日程添加多条提前提醒，或为一次发生指定绝对时间；点通知打开对应日期。|以实际触发时间排序，以发生项、规则 ID 和触发时刻去重。拒绝通知权限不丢规则；错过的提醒不补发。系统强制停止后须重新打开应用。|`today/SlotEditor.kt`、`storage/AgendaDraft.kt`：[Etar `EditEventHelper`](../app/src/main/assets/licenses/Android-Calendar-and-Onboarding-Apache-2.0.txt)（Apache-2.0）；`reminders/ReminderRulesEditor.kt`、`storage/AgendaReminders.kt`：[Tasks.org 规则和计算](../app/src/main/assets/licenses/Tasks-org-GPL-3.0.txt)（GPL-3.0）。保留本机 AlarmManager、事务和回执。|
|流程图可混排模板、原任务与特定日期的任务发生项；先预览每项去向，再加入队列或存栈。|仅模板创建新任务。链接不移动已有任务；存栈得到不可恢复的引用快照。解除链接不删源事件，来源已移除则阻止生成。课程和倒数日不在选择器内。|`graphs/GraphForms.kt` 借 [Vikunja `RelatedTasks.vue`](https://github.com/go-vikunja/vikunja/blob/2ba8cef799cf12f7d0cf1196a180d75a2890c873/frontend/src/components/tasks/partials/RelatedTasks.vue) / `Multiselect.vue` 的搜索、多选与解除关联交互；不移植 AGPL 代码。`GraphDraft` 与 `BatchDraft` 只读写本批的权威事务状态。|
|在第五个功能保存、置顶、排序倒数日，或在编辑页预览日期和私有背景。|使用本地公历日期，不以毫秒除以 24 小时。当天显示 0，过期标「已过」。不会创建待办、占时或发提醒；取消编辑不产生记录。|`countdown/{CountdownRoute,CountdownCards,CountdownEditor}.kt`、`planner/CountdownModels.kt`：[TimeTrace 固定版本、逐文件映射与 MIT 全文](../app/src/main/assets/licenses/TimeTrace-MIT.txt)。未引入上游数据库、图标或摄影图。|
|在外观设置中选择全局或逐页背景、开关课表辅助线、切换平面／滚轮、拖排和隐藏五个功能。|只录制背景，文字和导航不录进壁纸；本地图片按持久引用回收。关线保留课块与触达，滚轮不吸附。完整排列、可见集合与启动页一次保存，至少保留一项。设置仍可打开隐藏页。|`appearance/{WallpaperHost,WallpaperPolicy,BackgroundStore,NavigationFields}.kt`、`today/DayWheel.kt`：[BiliPai 固定版本和逐文件映射](../app/src/main/assets/licenses/BiliPai-GPL-3.0.txt)（GPL-3.0）。真实拖排沿用 [Reorderable 3.1.0](../app/src/main/assets/licenses/reorderable-3.1.0-LICENSE.txt)。|
|首次启动可选功能、进入真实作息编辑器、新增任务或导入；也可直接选「稍后」。|空队列不等于新安装。升级不弹引导，稍后不提交未保存的功能选择，帮助中可重看。不索要密钥或通知权限；v0.11.0 起可[明确添加入门示例](#v0110-首次使用示例)。|`onboarding/OnboardingScreen.kt`：[Now in Android `ForYouScreen`](../app/src/main/assets/licenses/Android-Calendar-and-Onboarding-Apache-2.0.txt)（Apache-2.0）；完成状态独立于外观重置。|

**迁移和授权。** API 26 `PlannerMigrationTest` 从导出的 v8 schema 实际开库，经 v9（对话与引导）、v10（排程与收据）、v11（图链接）、v12（倒数日），关闭再打开。比对同起点两项的 ID/时刻、帧历史与当前值、模板图、课程和停用作息的勾选、聊天原文、四项外观升级及旧通知收据只导入一次。API 37 `AssistantProposalTest` 和 `WorkspaceTest` 走查询、预览、手动确认、事务和重开；模型没有提交工具，读取过某任务也不等于获准读取其笔记或背景文件。

**课表玻璃取样。** API 37 `ManualCourseEntryTest#courseGlassSamplesThePageWallpaperEvenWhenGridRulesAreHidden` 在真实课表页关闭辅助线，裁切同一张红／蓝测试图；空列和同一课格内部的实测颜色随裁切改变，点击仍打开原课程。对照 `u8-wallpaper-course-red.png` 和 `u8-wallpaper-course-blue.png`，不是设置预览代证。

**画面复审。** 证据在本地 `app/build/outputs/`，只使用合成日程。API 37（1080×2340、440 dpi）与 API 26（1080×1920、420 dpi）覆盖玻璃／实色、深浅色与 200% 字号。字阶与层级对照 `u2-dark-200-detail.png`、`u7-countdown-list-200.png`：标题、日期和天数各自换行，不靠缩字。留白与对齐看 `u1-queue-before.png`／`u1-queue-after.png`；密度看 `u5-points-drawer-middle.png`：20 个同刻项改为整组可滚动而非细条。一致性看 `u8-week-grid-on.png`／`u8-week-grid-off.png`，同一课块和日期栏不移动；原生交互看 `u8-navigation-drag.png` 的实际换位及日期滚轮、系统选图、输入法记录。曾发现矮横屏的队列按钮压住设置、窄屏导航末行被圆形裁掉；两处均调整布局，不缩小 48 dp 触达区。

**动效和性能分开验收。** `u8-integrated-motion.mp4` 与 `u8-recorded-gestures.txt` 对应卡片往返及返回取消、根页、抽屉、日／周切换和滚轮拖时。独立 `.bench` 包用 30 个任务和 5 门双节课完成滚动、卡片往返、助理开合的玻璃／实色六项模拟器 dry-run（`u8-benchmark-emulator-dryrun.txt`）。本轮没有 API 31+ 物理设备；没有新旧版本同机同刷新率的 p50、p95 或 overrun 结论。HUB 本人登录、真实外部 BYOK、联盟 SDK 分发许可和支持设备转场仍分别未验；候选包不等于发布。

### v0.10.13 界面与导入

- **输入与设置。** 根页、对话、历史续聊共用 12dp 圆角的原生 Markdown 编辑器。操作槽靠底对齐，五行后滚动文本；跨页草稿的范围在壳外。设置卡只磨砂背景，作息与课程默认提醒显示实际摘要。标题后的说明可单独点击、返回或滚动收起；错误、权限和当前值仍然可见。
- **课表。** 文件入口只接本人导出的 HUB JSON；网页入口先选华中科技大学，再选内置提取或系统浏览器。新的内置会话先显示学校说明。新导入可命名，已有课表不改 ID，旧 UUID 显示日期范围。新校历默认 20 周，仍需确认首周周一。差异与取消/确认使用同一份本地提案；窄屏大字号同时缩短两个动作的文案，不缩小字体。
- **主静态图。** 背景在授权期间复制，在解码成功后才替换。API 28+ 使用 [ImageDecoder](https://developer.android.com/reference/android/graphics/ImageDecoder) 的主画面，经方向归正、sRGB 转换和 SDR 重编码后保存；不保留视频、GPS、增益图或外部 URI。API 26–27 走有界采样与 EXIF 回退；平台不能解码则保留旧图。聊天附件的严格格式边界不变。[Coil 的代码与许可](../app/src/main/assets/licenses/Coil-Apache-2.0.txt)随包分发。状态栏使用独立的不透明明暗保护层，不采样照片。
- **翻页与日末。** 周表时刻栏沿用网格背景。日／周标题与箭头共用 Pager 的选择；新请求取代旧动画，真实拖动落定才提交。回到本周沿当前课表来源时区计算并限制在学期内。队列扣手可直接拖动，松手提交，点按仍有菜单。滚轮只影响上下各至少 50 个物理像素的边缘带，触底下侧平直；只有时间模式的加号、托盘在日末向右让位，日末距助理仍为 16dp。
- **转场。** 本地 Nav3 与弹层内页沿同一边界进度揭开。只配对紧邻父页的可见控件或同一实体，失去锚点时原位淡化。预测返回取消回放同一路径。分页、IME、系统浏览器及选择器不套用容器转场。BiliPai 固定提交、移植文件和 GPL 许可见[随包声明](../app/src/main/assets/licenses/BiliPai-GPL-3.0.txt)；本轮不测帧率，厂商 ProXDR/Live 实拍不由模拟器代证。

### v0.10.14 输入与导航

- **输入框。** 复用 [BiliPai `AppCompactInputField`](../app/src/main/assets/licenses/BiliPai-GPL-3.0.txt) 普通样式的单行胶囊；输入多行时沿用单行半径，五行后滚动正文。历史在文字前，附件和发送在文字后相邻，各保留独立 48dp 点击区。根页、对话和历史续聊的软键盘都用回车换行。
- **聊天图片。** 从系统选择器读取平台能解码的主静态画面，包括旋转 HEIC、带增益图或 Motion 辅助数据的照片。附件只保留归正、重编码后的 SDR 像素；不发送原容器、EXIF/GPS、辅助图或视频，也不因为选图而联网。无法解码时不替换已有草稿图片。
- **切页。** 点远处的导航标签时，同一个 AndroidX Pager 仅让当前页与目标页相邻滑动；落定后按已保存的导航顺序继续手势翻页，不经过中间功能。容器自动展开和返回采用非线性运动，预测返回仍可随手指反向或取消；关闭动效时直接落位。

### v0.10.15 转场与助理帧测量

- **连续画面。** 普通单窗格导航只提升实际配对的控件或工具层，不同时提升整页。移动边界外保留来源页的内容和壁纸，边界内绘制真实目的页，只在与来源控件重叠的区域交接文字。打开、返回、反拖和取消沿同一条路径；失锚时在父页上淡化。模型密钥页仍受系统防录屏保护。
- **助理帧耗时。** `.bench` 在后台准备 30 项任务和 5 条课程，直接进入工作台，不显示准备页。键盘进出、连续四行编辑和离线面板开合分开测，玻璃与实色各五轮。用 [`FrameTimingMetric`](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-metrics)；设备仪器驱动阻塞时，用系统 [Perfetto FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) 按应用进程、同一帧的实际和期望完成时间计算超期。等待夹具、网络耗时和模拟器数据不计入真机结果。

### v0.10.16 无缝转场与助理性能

- **转场。** 沿用 [BiliPai 的共享容器](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/navigation3/SettingsSharedContainerTransition.kt)的来源／目的分工，只为两者重叠的控件范围做透明度合成。被覆盖的静止玻璃页在交叠期间复用[硬件图层](https://developer.android.com/develop/ui/compose/graphics/draw/modifiers#graphicslayer)，页内数据变化仍立即重绘。根页、队列和栈采用 [AndroidX Pager 按需创建](https://developer.android.com/develop/ui/compose/layouts/pager#lazy-creation)；返回工作台不强制构造其他根页，各页按自己的 key 恢复状态。非线性曲线、预测返回、取消和失锚行为不变。
- **助理。** 按 [Compose 阶段](https://developer.android.com/develop/ui/compose/performance/phases)把键盘净空留给实际可见的页面，保留草稿和今天页末的 16dp。输入框边光单独绘制，文字和光标不参与背景滤镜；半高抽屉不处理屏下大段不可见的玻璃，Material 的全高锚点和手势区不变。普通文字不用逐键建 Markdown 语法树，含有潜在标记的输入仍走原解析器。
- **对照方法。** 同一台手机、同一档系统刷新率与合成数据，分别预热玻璃／实色，每档五轮：首张任务卡往返、键盘弹起收回、聚焦后连续输入四行、离线消息面板打开关闭。只比较应用 [FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) 的帧，不计模型速度。`P95` 超期大于零的场景仍未达到 M6 目标。

### v0.10.17 卡片返回与消息面板

- **从详情返回原卡。** 打开可见的任务卡或栈帧卡时，[Nav3 Scene](https://developer.android.com/guide/navigation/navigation-3/scenes) 可以保留同一份来源列表；两页交叠时才复用其硬件图层。详情停稳后，列表不绘制，也不接受点击、键盘焦点或读屏操作。低内存、省电或关闭动效时沿用单窗格，不保活列表。返回按 Nav3 原进度与当前行的实测边界落位；行换位则跟随，行被删除或裁切则原地淡出，不播放截图。
- **对话抽屉。** 保留同一个 [Material 底部抽屉](https://developer.android.com/reference/kotlin/androidx/compose/material3/SheetState)。打开和关闭时，正文按目标可见高度排版一次，再跟随抽屉移动；半高与全高之间的拖动和输入法仍按实际可见高度布局。玻璃沿用原有的实时模糊和折射：有弹窗读取时才记录下层活动窗口，背景更新不重建消息列表，最后一个弹窗关闭即释放。不另建整窗模糊纹理。实色、高对比与隐私页不采样。空会话使用可滚动的原提示；非空会话保留历史消息、跳到最新与提案确认。
- **分段对照。** `AppearanceBenchmark` 将卡片打开、卡片返回、离线消息面板打开和关闭分成四个 `FrameTimingMetric` 场景；另一次动作、键盘准备和夹具造数不混入当前段。固定 30 个任务、5 门课，玻璃与实色分别五轮。窗口帧耗时不是模型首字延迟；模拟器只能用来定位工作量与回归，不能代替下方固定真机 P95 验收。

### v0.10.18 真机帧预算

- **卡片和设置。** 沿用 [BiliPai 的来源／目标容器](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/navigation3/SettingsSharedContainerTransition.kt)。详情和设置按最终大小布局一次；[把连续进度留在绘制阶段](https://developer.android.com/develop/ui/compose/performance/phases)。任务卡的顶栏、底栏与壁纸固定，正文随卡片回到当前实际行；设置随窗口收回本次点击的齿轮。普通返回走默认非线性，预测返回跟手、可反拖取消。**不允许整页交叉淡出。** 若原卡被删、被遮住或齿轮已换页，不借另一行或另一页的齿轮；同一不透明前页向父视口边缘退出，露出真正的父页。
- **切页和助理。** 点击跨页只呈现真实起点和终点；普通设备最多保留两个已经选过的邻页，不绘制隐藏内容，不替用户打开未访问页。日／周 Pager 由 AndroidX 按实际滚动方向预取；静止时间轴的刻度不逐个建图层。助理和导航仍折射底下的真实像素，只记录底部可见条带；无照片的纯色底面不依赖屏幕坐标。发布和测试变体同用 [R8](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization)；保留 Nav3 持久化所需的类名。
- **不重建后台页面。** Nav3 仍拥有根入口的生命周期与状态恢复。卡片和设置覆盖工作台时，底下是同一份实际工作台布局，不是截图；停稳后不绘制，也不接收输入。消息抽屉仍是 Material 的同一模态窗口。被盖住的根输入框不再拆掉重建：关闭输入连接，不暴露草稿画面或编辑语义；关闭抽屉后保留原草稿与选区。
- **复验。** `AppearanceBenchmark` 增加工作台齿轮 → 设置、设置 → 工作台、工作台 → 今天、今天 → 课表、课表 → 工作台的独立动作。设置必须显示实际的起床规则才算打开；导航同时确认选中标签和真实页面。超期按 [FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) 的实际完成时间减系统预计截止时间；`Buffer Stuffing` 是排队延迟，不等于丢了一帧。录屏和时间采样分开，录屏不拿来算帧率。
- **「几乎不掉帧」的口径。** 玻璃、实色各自逐项看两道门槛：P95 超期 ≤ 0 ms，且系统标为 `App Deadline Missed` 或 `Dropped Frame` 的帧少于 1%。不把长列表的滚动帧混进短转场来摊低比例。另列实际屏幕上两幅画面的呈现间隔；抽屉移动与 Android 移除模态窗口后工作台的最后一帧分开看。顶栏返回和屏幕边缘返回单独取样，不用返回键代证触摸手势。
- **PLR110 / Android 16 实测。** 系统 120 Hz 自适应、原生 1× 动效，预热后同一组 30 个任务、5 门课，13 个动作 × 2 档材质各五轮。P95 有 23/26 项赶上截止；两道门槛均过为玻璃 8/13、实色 10/13，**不是全场景达标**。返回键收回任务卡，两档共 213 帧无应用错期或丢弃；玻璃从 v0.10.17 的 P95 超期 +17.84 ms 降至 −3.75 ms。玻璃设置返回仍有一次 33.1 ms 的呈现间隔。关闭消息面板的两档错期／丢弃占 2.44% 和 6.17%；抽屉运动自身的最长呈现间隔均为 16.6 ms，最后的工作台帧也计入成绩。打开卡片／设置、玻璃工作台 → 今天仍未全部赶上预算。未改系统刷新率，也未用普通返回键的数据代表边缘手势。

### v0.10.19 关于页标识与背景图片入口

- **关于。** 尺寸参照 [BiliPai 设置 → 关于的 `MaterialAboutOverview`](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/settings/ui/MaterialAboutContent.kt#L43-L79)：卡内可用宽度不足 300 dp 用 72 dp，其他情况用 88 dp，徽章内留 12 dp。原 Fumo 的笔画不变，将 108 单位启动图标画布按脸取景为 60 单位；大字号或窄屏放不下时，名称、作者和版本移到徽章下方。启动器图标不变。
- **矢量动效。** 在 Blender 中给原眼形制作开合形态键；应用按同一组贝塞尔曲线绘制，嘴形与线宽不缩放。进入关于页只眨一次，约 0.8 秒后停在原脸；减少动态效果或系统关闭动画时直接显示原脸。[可编辑 Blender 原件](images/about-fumo.blend) · [独立可播放 SVG](images/about-fumo.svg)。
- **壁纸。** 「设置 → 外观 → 背景图片」直达「材质与动态」内的同一张背景图片卡。应用范围、图片来源、预览与调节在一张卡内，入口本身不启动照片选择器。两条路径共用草稿；取消不改已保存的壁纸，只有保存才生效。

### v0.10.20 设置展开与应用更新

- **课程默认提醒**用标准 Material 尺寸动效从行首向下展开，取消、保存后沿同一方向收回；减少动态效果时直接排到最终高度。提交期间编辑区留在原位，不出现可再次提交的副本。
- **应用头栏**与 [Now in Android 给顶栏传入透明底色的实现](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/app/src/main/kotlin/com/google/samples/apps/nowinandroid/ui/NiaApp.kt#L230-L245) 一样不另画底色。色彩、布局、材质与动态及模型服务显示本页的真实壁纸或主题底色；模型字段在头栏下方滚动，仍禁止截屏和采样密钥。系统时间、电量区域的纯色保护保持不变。
- **应用更新**借用 [BiliPai 入口检查](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/settings/AppUpdateAutoCheckGate.kt) 和[发布说明、进度及安装入口](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/app/src/main/java/com/android/purebilibili/feature/settings/update/AppUpdateDialogHost.kt)的行为，不启用第三方镜像。普通包在回到首页时默认每 24 小时最多查一次[本仓库 Releases](https://github.com/Nakanomk/StackLife/releases)，手动检查不受间隔限制。只接收发布工作流的普通预览 APK；同时核对版本和构建号、BUILD-INFO、SHA-256、包名及实装签名。无网络、GitHub 限流或校验失败不报「已是最新」。
- **自动安装单独授权。**「帮助与关于 → 版本与项目」可关闭自动检查，或另外开启自动更新。通过 [Android PackageInstaller](https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams#setRequireUserAction(int)) 仅更新自身；Android 12 及以上符合条件时申请免二次确认，不符合时交由系统授权和确认。不卸载、不降级、不在浏览器寻找替代 APK，不上传用户数据。

### v0.11.0 首次使用示例

- 引导末页沿用已有选择行和确认按钮。「加入入门示例」默认勾选，点「添加示例并完成」才按当前应用语言创建真实记录，并打开工作台队列。若工作台未选入底栏，以独立入口打开，不改启动页或所选导航。「稍后」、取消勾选或仅返回均不创建示例。
- 「摄影散步」的四张队列卡各有一篇可编辑的操作笔记。手动栈帧内另有两项可分别恢复的装备任务；图中「选路线」和「看光线」均指向「拍张照片」，可生成队列或栈帧。未置顶的「摄影散步日」以确认时本机日期加七个日历日为目标。不创建时段、课程或提醒。
- `CompleteOnboarding` 将功能选择、四类示例及首次完成标记放在同一个 `PlannerApi` 事务里；沿用普通创建命令，队列追加不覆盖。编辑、删除、重启和重看引导不会恢复原示例。Room v12 → v13 不改表结构，只标记旧库跳过首次创建；即使没有设置行、尚未完成旧引导或队列已清空，也不会把升级当新安装。

### v0.11.1 课表背景与关于子页

- 初始全局背景是用户提供的第 3 张「雾蓝格」，课表继承它，默认不画额外的日期、节次辅助线。开关同时控制示例预览与实际周视图，不改变课程位置或点击区域。升级只对未存的外观字段使用新默认；已保存的私图、纯色、页面覆盖和辅助线选择不被改写。
- 「设置 → 外观 → 背景图片」按原顺序提供可可棕格、玫瑰粉格、雾蓝格、枫叶橙格；四份用户原图随 APK 离线提供，不占用相册授权或私图引用。全局和单页共用现有裁切、保护罩与「保存外观」流程；高对比或减少透明度时仍使用实色阅读表面，保留选图。
- 关于的四个一级子页区分指南主题、测量与导出、运行版本与更新、项目许可与第三方条目；第五页按段落阅读许可，可一键复制未经改写的完整原文。分组与操作顺序参考 [BiliPai 设置偏好](https://github.com/jay3-yy/BiliPai/blob/5893c2c80739e3759ac64ae5f232cf03a94da7f8/design-system/src/main/java/com/android/purebilibili/core/ui/components/AppPreferenceComponents.kt)和 [Now in Android 设置分节](https://github.com/android/nowinandroid/blob/2982e63cb691ad49cd009aab43dc206fee6699c2/feature/settings/impl/src/main/kotlin/com/google/samples/apps/nowinandroid/feature/settings/impl/SettingsDialog.kt)，使用 StackLife 已有组件，不引入外部视觉资源。

### v0.11.2 壁纸、卡片与倒数日

**基线：** 0.11.1（37），默认雾蓝格，课表辅助线关闭。沿用[工程约束](../AGENTS.md)中的现有项目来源、数据边界、材质降级和真机帧预算。不新增依赖，不扩张模型权限。

1. **空队列。** [Fumo 和两行说明](../app/src/main/java/io/github/nakanomk/stacklife/workspace/WorkspaceScreen.kt)像[倒数日空列表](../app/src/main/java/io/github/nakanomk/stacklife/countdown/CountdownRoute.kt)一样直接排在页面上，保留原留白，不加色块或模糊层。
   **验收：** 从有一项的队列压栈至空，格纹在提示边界内外连续；换深色、浅色和主题纯色，脸与文字仍可读，「新增任务」仍可点。

2. **背景图片：单独调节模糊程度。** 借 [Muzei 效果页](https://github.com/muzei/muzei/blob/fcd0e8799c04343b8820e074d33a38b44d41a257/main/src/main/java/com/google/android/apps/muzei/settings/EffectsScreen.kt#L166-L211)将模糊与变暗分成两个滑杆的交互（[Apache-2.0](https://github.com/muzei/muzei/blob/fcd0e8799c04343b8820e074d33a38b44d41a257/LICENSE)，只借行为）。在现有[背景图片卡](../app/src/main/java/io/github/nakanomk/stacklife/appearance/WallpaperControls.kt#L128-L147)中按本项目惯例显示 0–100%，新旧设置默认为 0%。沿用 `WallpaperSpec` 的全局／单页继承、草稿与保存；内置图、私图都支持，纯色不显示滑杆。只滤壁纸像素，复用已解码图；0% 不启用滤镜，拖动不重解码、不逐帧存图。卡片玻璃开关不改变壁纸强度。
   **验收：** 同一裁切、同一罩色，在 0%／50%／100% 对照看格纹边缘逐步变软，课名与日期字形不变。全局调节后单页可覆盖、可恢复继承；取消不改旧值，保存后冷启仍一致。用私图在 API 26 也验静态壁纸；高对比／减少透明度沿用实色保护，退出后恢复所选效果。
   **实现与检验：** 首次需要模糊时，在后台从同一张已解码图生成三个有界层级，滑杆只混合已有层。滤波采用 [OpenCV 4.10 高斯金字塔的五点核](https://docs.opencv.org/4.10.0/d4/d1f/tutorial_pyramids.html)，未移植代码或引入其库。Android 8.0 私图实屏中，同一区域的红通道极差在 0%、50%、100% 分别为 107、65、4（8 位）；前景色始终为 `#FF0000`。

3. **倒数日：一镜到底返回当前那张卡。** [列表与详情](../app/src/main/java/io/github/nakanomk/stacklife/countdown/CountdownRoute.kt)以翻页落定的卡片 ID 选择返回目标，编辑和新建按可见按钮边界返回。沿用工作台的[真实来源与预测返回](../app/src/main/java/io/github/nakanomk/stacklife/transitions/RouteMotion.kt)（[BiliPai 共享容器来源与许可](../app/src/main/assets/licenses/BiliPai-GPL-3.0.txt)）。普通返回非线性，手势可反拖取消；不接联盟 SDK。
   **验收：** 打开 A，翻到 B，分别用顶栏和边缘手势返回到可见的 B；反拖取消仍停在 B。置顶换位跟随同一卡；源卡离屏或被删时沿父视口边缘不透明退出。全程可见真实父页与壁纸，不借邻卡、不闪黑帧、不用整页渐变。关闭动效直接落位。

4. **帮助与关于：蓝色身份卡使用玻璃。** 只改[含 Fumo、应用名和版本的 `AboutIdentity`](../app/src/main/java/io/github/nakanomk/stacklife/about/AboutIdentity.kt#L41-L65)。保留原主题主色、徽章和窄屏排版，复用设置表单的 [`CapsuleScene.FROST`](../app/src/main/java/io/github/nakanomk/stacklife/appearance/StackLifeSurface.kt#L218-L245)，不把许可阅读页一起变透明。
   **验收：** 同一张高反差壁纸换裁切，卡内色纹随真实背景变化，字和脸清晰；关玻璃恢复主题实色。在 320dp、200% 字号下能读全名称与版本。

5. **队列、栈、流程图：只模糊卡底。** 复用第 4 项验过的磨砂材质和[现有 Miuix 卡片层级与许可](../app/src/main/assets/licenses/Backdrop-Miuix-Apache-2.0.txt#L16-L19)。覆盖队列任务（含多选）、栈帧、图清单、[画布节点](../app/src/main/java/io/github/nakanomk/stacklife/graphs/GraphCanvas.kt#L124-L146)及[节点／依赖列表卡](../app/src/main/java/io/github/nakanomk/stacklife/graphs/GraphEditorRoute.kt#L214-L237)。列表共用壁纸层；画布只取节点下方的背景，不让节点采到自己、相邻文字或控件，不为每张卡录制整窗。
   **验收：** 同一格纹下逐种卡片对照玻璃开／关。文字、选中态和手柄清晰；任务拖排／多选、栈帧打开／恢复、画布平移／缩放／连线仍命中原对象。API 低于 33、关玻璃、低内存／省电或高对比等情况走现有实色路径。

6. **从某一节课或某一次事件创建倒数日。** 在[课次详情](../app/src/main/java/io/github/nakanomk/stacklife/courses/CourseHome.kt#L229-L266)和「今天」的[已排事件详情](../app/src/main/java/io/github/nakanomk/stacklife/today/SlotEditor.kt#L50-L63)提供「添加倒数日」。按[本次发生项](../app/src/main/java/io/github/nakanomk/stacklife/planner/AgendaModels.kt#L9-L14)预填标题和实际开始日期：课程沿用课次详情显示的时区，其他事件沿用日程显示的时区。复用[倒数日编辑器](../app/src/main/java/io/github/nakanomk/stacklife/countdown/CountdownEditor.kt#L118-L130)及其 [TimeTrace 来源（MIT）](../app/src/main/assets/licenses/TimeTrace-MIT.txt)。用户可以改标题和日期；点保存才经 `PlannerApi` 提交 `CountdownAdd`。保存后是独立记录，不复制备注、地点或提醒，不随源事件改期或删除，无需新建关系表。
   **验收：** 同名课程在 12 月 3 日和 10 日各有一节，从第二节打开应预填 10 日；每日事件只把 3 日那次移到 4 日，应预填 4 日。跨午夜事件用开始日。分别验证取消新增零条、连点保存只新增一条、重启仍可见；原课程、排程和提醒不变。

7. **压栈后点「补充原因」：在原反馈条内展开输入框。** [压栈反馈条](../app/src/main/java/io/github/nakanomk/stacklife/workspace/WorkspaceScreen.kt)沿用[课程默认提醒的单一编辑区和 Material 尺寸动效](../app/src/main/java/io/github/nakanomk/stacklife/reminders/ReminderRulesEditor.kt)：输入区从反馈条右侧展开，收回时仍沿同一底边。两行等高也有过渡。不新开弹窗，不延迟压栈事务，只有当前帧的输入框可聚焦。
   **验收：** 整队压栈和多选压栈都在回执后出现入口；点开、唤起／收回键盘、取消或保存时反馈条和新增按钮不跳位。取消保留已建帧，保存只补本次帧的原因，快速连点不二次压栈。减少动效时直接展开，仍能输入和保存。

**功能取证：** 模拟器按固定壁纸、窗口与字号核对卡底、字形和命中区域；API 37 另外验证了 320dp／200% 字号，以及倒数日来回翻页、反拖取消、删除和离屏后的去向。发生项测试重新打开业务库核对新增条数、发生日期和源记录。

**性能实现边界：** 同一列表的卡片只取一份 10dp 高斯底图，纹理宽高各取原来的 1/4，文字、图标、手柄仍按物理像素绘制。画布上的点阵沿用 KotlinFlow 的间距与缩放；卡片只读壁纸与点阵，不读节点。页面共用已裁切并完成对比度保护的壁纸；这份缓存不含日程、输入框或导航。图层录制与回放沿用 [Miuix Blur 0.9.5-beta02](../gradle/libs.versions.toml#L18) 的 `BackdropEffectScope.downscaleFactor` 坐标契约（[Apache-2.0](../app/src/main/assets/licenses/Backdrop-Miuix-Apache-2.0.txt)），更新由 Android 的 [GraphicsLayer](https://developer.android.com/reference/kotlin/androidx/compose/ui/graphics/layer/GraphicsLayer) 处理。

**真机放行条件：** 同一台 PLR110、同一刷新率设置、1× 动效，对照 0.11.1 与候选版。[独立 `.bench` 包](../macrobenchmark/src/main/java/io/github/nakanomk/stacklife/macrobenchmark/AppearanceBenchmark.kt#L27-L36)沿用 30 项任务、5 门课，为新增场景准备相同的两张倒数日卡和一张测试图，不碰用户数据。预热后玻璃／实色各五轮，分测卡片滚动与返回（含倒数日）、流程图拖动、补原因、打开／返回设置、今天 → 课表切换、日程助理消息面板开／合。沿用[既有门槛](#v01018-真机帧预算)：每项 `frameOverrunMs` P95 ≤ 0 ms，`App Deadline Missed` 或 `Dropped Frame` 占比 < 1%。未过的场景单列，不靠合并数据或改用渐变达标。

**0.11.2（38）真机结果：未达到公开预发布门槛。** PLR110，Android 16，1272×2800，560 dpi，120 Hz，系统字号和动效 1×。两版均用相同数据和编译模式；测试前后热状态均为 0。下表每格是 **P95 超出帧截止线的毫秒数；系统标记错过截止线或丢弃的帧数 / 应用总帧数**。负数表示提前完成。标记来自 Perfetto FrameTimeline，按窗口和操作分段；压栈原因在旧版无过渡，样本数相应较少。

| 操作 | 0.11.1 玻璃 | 0.11.2 玻璃 | 0.11.1 实色 | 0.11.2 实色 |
|---|---:|---:|---:|---:|
| 队列滚动 | −0.8；8/1795 | −1.3；10/1892 | −2.6；0/1809 | −4.0；0/1842 |
| 任务卡返回 | +14.4；13/191 | +11.7；10/194 | +10.2；9/191 | −2.4；1/200 |
| 倒数日翻页后返回 | +12.4；13/189 | +9.4；6/194 | −0.7；2/194 | −1.5；0/195 |
| 流程图平移 | +7.9；12/209 | +5.6；9/217 | −1.6；1/217 | −1.9；1/217 |
| 展开压栈原因 | −0.7；0/17 | −0.2；0/251 | −2.1；0/16 | −4.9；0/250 |
| 收回压栈原因 | −0.5；0/10 | −0.5；0/190 | −5.5；0/5 | −4.4；0/190 |
| 打开设置 | +5.5；10/195 | +6.1；14/192 | +0.1；5/206 | −0.3；5/207 |
| 设置返回 | +15.5；12/191 | +8.8；14/223 | +6.4；9/194 | −3.0；0/228 |
| 今天 → 课表 | +7.8；12/204 | +4.3；6/209 | −0.7；3/225 | −2.7；1/226 |
| 助理消息面板打开 | −2.6；0/350 | −1.9；5/350 | −3.8；2/345 | −7.4；4/345 |
| 助理消息面板关闭 | −3.1；4/155 | −3.5；3/155 | −8.6；4/155 | −4.5；5/155 |

玻璃档通过队列滚动和压栈原因开合（3/11）；实色档未过的是打开设置、消息面板打开和关闭（8/11 通过）。保留静态壁纸与卡底缓存，回退了额外缓存整页的试验：该试验把玻璃档打开设置的 P95 从 +6.1 ms 拉长到 +12.6 ms。另在 API 37 模拟器录制倒数日翻页、反拖取消与返回，119 帧中未出现全黑内容区；录屏不计入真机帧预算。

### 0.11.2 之后：包边界与交付门禁

**U0 静态审查基线：0.11.2（38），Room 13。** 下表的「通过」只指所列边界能在源码中对应，不代表重新运行过该测试。表中许可指所借实现，StackLife 自有适配沿用 GPL-3.0-or-later；[随包许可](../app/src/main/assets/licenses/)保留原文。

|生产包／入口|状态、持久化与外部输入|结论／最近的消费者用例|
|---|---|---|
|根包 `MainActivity`、`StackLifeApplication`|前者同时拥有 Nav3 栈、来源、日期、学期周与助理面板；后者装配 Room、文件、连接、提醒和更新。通知 Intent 先按发生键回查。|需修复：导航与日／周所有权分开集成；`SceneMotionTest`、`ReminderNavigationTest`。|
|`planner` → `storage/RoomPlannerApi`|批内别名和提案留在内存；Room 写事务复核 revision 后才应用。`tasks.frameId` 和帧快照的 `ownedTaskId` 各自有外键；不应通过恢复归档隐式级联删除。|需修复：`Applied` 仅带修订；工作台要用实际写集。`WorkspaceTest`、`PlannerMigrationTest`。|
|`workspace/WorkspaceScreen`、`Details`|读 `WorkspaceViewModel`；压栈成功 ID 来自预览 refs，设置首页和任务操作共用详情文件。手势／编辑器是输入。|需修复：事务回执、取空清理、撤回；`WorkspaceUiTest`。|
|`transitions/SceneMotion`、`RouteMotion`|Nav3 进度、可见行 ID 和窗口几何驱动卡片。`SceneMotion` 在返回中计算 `CardWindow`；不能把上一张卡当落点。既有 BiliPai GPL-3.0 适配与拟引入 Apache-2.0 驱动分开记。|需修复：固定 scene 与单一驱动；`SceneMotionTest`；沿用上表失败预算。|
|`today/TodayScreen`、`CalendarPager`|`CalendarSelection.select()` 同时发布和滚动；外部值回流亦调用 `select()`。`PlannerQuery.Day` 读取库，拖动坐标是瞬态输入。|需修复：对齐不应回发业务选择；`CalendarArrowTest`、`DayTimelineTest`。|
|`courses/CoursesRoute`、`HubSource`|学期、周和节次来自本地投影；`MainActivity.onTerm` 另清周。文件按字节限额读 UTF-8，脚本只在指定 HTTPS 总课表路径执行；WadwaitaUp MIT。|需修复：切学期和周原子化；`CourseTimelineGestureTest`、`HubProjectionTest`。本人在线登录证据不足。|
|`graphs/GoalOrdering`、`GraphEditorRoute`|以稳定 ID 构建 JGraphT 有向无环图，取目标前驱及自身；坐标只是画布输入。图模板、链接、边通过 Planner 持久化；KotlinFlow MIT、JGraphT LGPL-2.1。|通过：不从坐标推断生成顺序；`GoalOrderTest`、`GraphTransactionTest`。|
|`countdown/CountdownSeed`、`CountdownRoute`|发生项只提供标题和当地日期；保存独立记录和私图 ID，返回锚点跟随卡片 ID。TimeTrace MIT。|通过：来源不变成反向外键；`CountdownTransactionTest`、`CountdownUiTest`。|
|`notes/NoteDraft`、`markdown/PlannerMarkdown` 与 `markdown/kern`|未提交文本由私有草稿文件及原子索引持有；提交归属原任务／模板。读取缓存属页面；输入法的文档投影与显示分开。Kern、JetBrains Markdown Apache-2.0。|通过：草稿和渲染缓存不作备份的权威记录；`NoteDraftTest`、`MarkdownComposerImeTest`、`MarkdownLinkTest`。|
|`assistant/AssistantModel`、`AttachmentStore`、`ConnectionStore`|对话和变更记录在 Room；图片是私有文件，连接是 Keystore 加密文件；工具结果／模型响应和系统 picker 均是外部输入。OkHttp Apache-2.0；图片准备借 GPTMobile GPL-3.0。|需修复：停用时使请求失效、文件类型和跨存储恢复；`AssistantProposalTest`、`ConversationHistoryTest`、`ConnectionStoreTest`。真实 BYOK 证据不足。|
|`appearance/WallpaperHost`、`BackgroundStore` 与 `images/StaticPhoto`|壁纸与卡底取背后像素；有界解码、同卷发布后用 ID 引用，回收先读完整引用。BiliPai GPL-3.0、Miuix／Coil Apache-2.0、MaterialKolor core MIT。|通过：保留现有取样、文件所有权和实色降级；`WallpaperReplayTest`、`CardMaterialTest`、`BackgroundStoreTest`。|
|`about/HelpAboutScreen`、`DiagnosticExportModel`|版本、签名、许可和固定事件码在本机读取；SAF 只写用户选定文件，pending 快照不持久化。已有 BiliPai 关于页参考。|需修复：独立更新入口，保留原诊断／许可行为；`HelpAboutScreenTest`、`DiagnosticDeviceTest`。|
|`updates/AppUpdates`、`StackLifeReleases`|发布数据和安装会话回执是外部输入。设备偏好保存候选和会话；当前 `enterHome()` 依赖 24 小时，并可能把静默结果显示为弹窗。|需修复：首次前台检查、渠道、专页；保留资产／证书校验。`ReleaseAssetsTest`、`CachedReleaseTest`。|
|`reminders/AgendaReminders`、`ReminderReceiver`|Room 保存规则／回执，设备偏好记已装闹钟；广播和时间变化触发对账；通知输入回查发生键。|通过：合成 Gallery 不装闹钟，不备份 OS 权限或已投递回执；`ReminderDeliveryTest`、`ReminderNavigationTest`。|
|`onboarding/OnboardingScreen`、`i18n/AppLocales`|仅确认 `CompleteOnboarding` 携带 `starterDay` 才创建练习；语言使用 LocaleManager／旧系统私有偏好。引导借 Now in Android（Apache-2.0）。|通过：恢复已有日程不重新填示例；`StarterPlanTransactionTest`、`LanguageSettingsTest`。|

设置首页现位于 [`settings/SettingsScreen.kt`](../app/src/main/java/io/github/nakanomk/stacklife/settings/SettingsScreen.kt)。主导航和首次引导继续调用同一份作息设置；`workspace/Details.kt` 只负责工作台详情。移动后 `:app:compileDebugKotlin` 通过。

**隔离 Gallery（第 29 项）：** `.gallery` 包装配五个组件示例、五个动效示例及一个材质对照，直接使用生产组件。目录、源码入口和主题面板取自 [AndroidX Material3 Catalog `8414111`](https://github.com/androidx/androidx/tree/841411143e849ef66c3e8d49cc0dd70d62d7a3c0/compose/material3/material3/integration-tests/material3-catalog)，Apache-2.0。`.bench` 与 `.gallery` 只共享合成输入；Gallery 无网络权限、更新器、闹钟或正式库。API 37 模拟器（1080×2340、440 dpi、字号 1×）实测任务返回半程反拖取消仍停在原任务、课格打开对应详情、无连接历史仅有合成用户消息、深色及 320 dp 预览冷启动保留。preview／release 合并清单均无 Gallery 和夹具入口；真机预算仍以 `.bench` 单独验收。

**工作台跨页（第 8 项）：** 普通版与 Gallery 只在本次事务成功后移动卡片。压栈把实际选中的可见任务收拢到新帧；恢复把该帧展开到队列里实际移回的任务，顺序由恢复策略决定。窗口收窄、落点离屏或减少动效时直接显示真实结果。撤回和保留历史仍需手动操作。API 37 普通版的 8 个 `WorkspaceTransferTest` 用例覆盖两个方向的真实标题像素、部分恢复、SWAP、过期拒绝、重建和飞行途中收窄；Gallery 另用同两项录下压栈与恢复，稳定后回读到原 ID 和顺序。

**U1 普通版导航：** 普通版、Gallery 和基准包共用 [BiliPai `c7f835b` 的导航 fork](https://github.com/jay3-yy/BiliPai/tree/c7f835b34d8323358be57be298f86f29fecb53c8/miuix-navigation)（33 个 Kotlin 文件，Apache-2.0）和[固定 Scene 适配](https://github.com/jay3-yy/BiliPai/blob/c7f835b34d8323358be57be298f86f29fecb53c8/app/src/main/java/com/android/purebilibili/navigation3/BiliPaiAndroidXNavDisplay.kt)（GPL-3.0）。AndroidX 保管现有路由栈；普通开启、弹簧返回和反拖取消使用同一驱动。任务、栈帧、设置、编辑器与窗内子页按实际来源展开；来源被删除或移出视口时不借邻卡，不透明退出。原生弹窗接管自己窗口的返回。普通包带 Miuix squircle 0.9.5-beta02，不带 Gallery 入口或基准夹具。

修复开启完整动效时旋转会从任务详情退回队列的问题。导航栈现在由宿主持有；来源坐标和图层不跨重建保存。API 37 模拟器上，Gallery（200% 字号、RTL）和基准包打开第二项后，从 1080×2340 旋转到 2340×1080 均保留同一任务，按一次返回回到队列；Gallery 缩到 880×1950 后也保留原任务。`GalleryTaskReturnTest` 六项通过。

PLR110（Android 16、1272×2800、560 dpi、120 Hz、字号和动效 1×、热状态 0）用 `.bench` 的 30 任务／5 课次，按导航栏实际材质分组，预热后各测五轮。下表取系统 FrameTimeline；当时两档门槛均为 P95 ≤ 0 ms 且应用错期或丢帧 < 1%。

|任务卡返回|玻璃 P95 / 错期或丢帧|实色 P95 / 错期或丢帧|
|---|---:|---:|
|第一版隔离候选|+4.57 ms · 14/331|−3.38 ms · 0/340|
|保留活动父页、按真实容器裁去被遮挡区域|+6.33 ms · 12/332|−3.29 ms · 0/340|
|同一候选，手机空闲时复测|+5.79 ms · 12/333|−4.49 ms · 0/340|

以上两版隔离候选的玻璃均未达标。第二版首次五轮和空闲复测各有 12 个应用错期帧，全部出现在各轮前十个窗口帧。另在同机分别试过只缓存飞行源卡、改用平台圆角裁切、去掉相同壁纸的重复取样；三次单轮诊断各有 3 个应用错期帧，未进入五轮放行测试。本轮先交付功能，普通版切换后仅在模拟器取证，未重测真机帧预算。

去掉重复壁纸取样的单轮中，第一个错期帧从 `doFrame` 到 `DrawFrames` 为 10.30 ms，主线程实际运行 8.37 ms；同一轮另一个错期帧在 `postAndWait` 等待 16.38 ms。两帧的耗时位置不同。

闹钟响起时的未完成采样整轮排除。用户确认手机空闲后，07:33–07:34（设备时间）按原口径重新采集十份 FrameTimeline，期间未观察到闹钟音频事件，每次返回前都核对 `.bench` 在前台。上表最后一行只取这十份记录。

可用仓库的[离线复算工具](../macrobenchmark/frame_gate.py)复核同一场景。将空闲时预热后的两组独立 trace 放入 `$dir`，执行 `python3 macrobenchmark/frame_gate.py --trace-processor "$TP" --glass "$dir"/*-glass-[1-5].pftrace --solid "$dir"/*-solid-[1-5].pftrace`，`$TP` 指向 [Perfetto v59.1](https://github.com/google/perfetto/blob/1e9c61e9844affd7dccd3d42d9ea9f3a3d10cf6d/src/trace_processor/perfetto_sql/stdlib/android/frames/timeline.sql)（Apache-2.0）。只计算 `.bench` 主窗口的实际／预期配对帧。退出码 0 表示两档通过，1 表示样本有效但未达预算，2 表示输入无效；同一 trace 改名复用也会被拒绝。材质和是否有闹钟仍须在采集时核实。

基准工具参照 [Android 的 LoginBenchmark](https://github.com/android/performance-samples/blob/05c8130adfd2d7e35d4cd25033cb4f89b1008c1f/MacrobenchmarkSample/macrobenchmark/src/main/kotlin/com/example/macrobenchmark/benchmark/LoginBenchmark.kt#L54-L61) 和 [UI Automator 的可见边界](https://github.com/androidx/androidx/blob/841411143e849ef66c3e8d49cc0dd70d62d7a3c0/test/uiautomator/uiautomator/src/main/java/androidx/test/uiautomator/AccessibilityNodeInfoHelper.java)（均为 Apache-2.0）：在计时外启动被强停的 `.bench`，经原签名校验准备数据，重启读回材质；只点击节点在屏内的部分。PLR110 已能准备签名夹具。AndroidX `cardReturn` 在 API 37 模拟器以相同分辨率和密度跑通两档；PLR110 的单独流程检查超时，没有 JUnit 完成回执。这次超时不计入上表。

**已验证的独立单元：** 工作台提交回执携带真实移动 ID、策略和新帧；API 37 工作台、图及助理 21 项用例通过。第 13 项将手势预览与业务选择分开，旧学期的迟到回执不抢回当前选择；日周、通知、手动编辑 12 项设备用例通过。第 5、6、16 项使用普通版首次前台检查、独立更新专页及稳定／测试渠道；API 37 状态与关于返回 8 项通过。设置列表中从「帮助与关于」下一行进入更新、返回后仍在该行；未发布任何版本。

第 12 项：设置可关闭日程助理。关闭时卸下输入栏并清除未发草稿，取消未确认请求；已确认事务仍按实际回执记录。重开保留连接和历史，不恢复旧提案。API 37 模拟器上，真实本机 TLS 取消、未确认提案、已确认保存、附件晚到、历史副本、手动课表导入及设置冷启等 12 项通过；关闭后实屏只保留底部导航。

取空帧、移出队列、压栈和删除空历史均消费实际事务回执。撤回复核写集，冲突不覆盖后来操作；「保留历史」只复原被自动清理的快照。今天的待排浮窗让原列表补位，释放才提交排程；新偏好默认滚轮，旧的显式平面选择保留。任务图标写入任务、历史快照和图模板。0.11.2 之后首版指针以尖端对时，带波形和拖尾；0.11.3 改为质心对时，取消这两种装饰。

**归档（Room 17）：** [外观包](../app/src/main/assets/licenses/AppearanceTransfer-Notices.txt)和[分类备份](../app/src/main/assets/licenses/BackupRelations-Notices.txt)使用不同的严格类型。API 37 上，分类关系、目标 Keystore、文件发布、确认界面、迁移和直接调用者共 35 项通过；另验了两个真实会话的迟到回复不能写回、已确认提交先收回执再重新预览。用 Android Downloads 分别往返两种文件：完整合成备份恢复后显示本机修订 24；外观包只列「减少动效：开 → 关」，确认后回到设置。对话保存有序图片和文档，续聊不自动重发文件。协议用例走本机 TLS，未用真实外部账号。

**桌面组件（第 22 项部分交付）：** 今日概览和周课表用系统 `RemoteViews` 读取 `PlannerApi`。API 37 Launcher3 上，安排队列中的任务后，今日组件从空态更新为 09:00–09:30，点击定位到该时段；周组件切换第 1／2 周后显示各自课次。将周组件从四列拉到五列，实际宽度从 828 变为 1034 px，列表切为七日网格。六项设备用例覆盖多实例、不同时区的日期边界及同一次更新在不同尺寸下的显示与点击。

普通版导航切换后的本地 `preview` APK 在同一模拟器覆盖安装，已有桌面组件无需重加。从 Launcher3 点击周课表的合成课次，应用定位到第 1 周周三第 1–2 节（洛杉矶当地 11 月 24 日 16:00）；随后点今日组件的 09:00 任务，已打开的应用切到 11 月 25 日并显示该任务。两次系统入口携带不同的真实发生项键。

API 37 的实际 Launcher3 桌面上，两种组件重启后均保留，分别删除重加后取得新的系统 ID。两个今日实例可以分别停在第 1／2 页，两个周课表可以分别停在第 1／3 周；点击不同周的同名课打开各自的发生项。今日按设备本地日期在跨午夜或换时区后更新；周课表按上海周一午夜自动进入下一教学周，设备时区从周日切到周一不改校园周。Pixel Launcher 上用 TalkBack 17 单指触摸并双击，今日事件和周课次均读出标题和时间并打开原发生项，「下一周」也可读出并翻页。

[WakeUp 原作者 3.621 源码归档](https://archive.softwareheritage.org/browse/revision/a69fb7555e0917e0ba8a0dadbf3248364666b089/?origin_url=https://github.com/YZune/WakeupSchedule_Kotlin)保留了日／周组件和 [YZune 的 Apache-2.0 许可](https://github.com/xianfei/WakeupSchedule_BUPT/blob/a69fb7555e0917e0ba8a0dadbf3248364666b089/LICENSE)。旧版把应用自己的课目绘为位图，不取样桌面；StackLife 保留可点击的原生文字。[OPPO CardWidget](https://open.oppomobile.com/documentation/page/info?id=11733) 正式接入需要授权，已查公开接口和[官方示例](https://github.com/OPPO-OpenPlatform/cardwidgetsupport_android_demo/tree/47880a3f1d1451ece47d1a2247c55e7b6e59ac9b)没有给出 PLR110 主桌面的实时后景接口；三星 [MIT 示例](https://github.com/thatjoshguy67/blur-widget-demo/tree/c93b1a847e1cf4406afc2804ac2abda1a20ccc55)仅适用于相应启动器。两种组件仍用实色，未接入厂商 SDK。

[Android 37.2](https://developer.android.com/sdk/api_diff/37.2/changes/android.view.View) 新增的 `View.setBackdropRenderEffect` 由持有视图的一方调用；同版本 [`RemoteViews`](https://developer.android.com/sdk/api_diff/37.2/changes/android.widget.RemoteViews) 没有增加让组件请求宿主后景的方法。[AndroidX RemoteCompose 的图层模糊](https://github.com/androidx/androidx/blob/cb8e6388acf70f4bc3af425c928a3f0761fb6478/compose/remote/remote-player-core/src/main/java/androidx/compose/remote/player/core/platform/AndroidPaintContext.java#L396-L434)处理组件自身内容。PLR110 的 Android 16 原厂桌面仍缺可供普通签名 APK 使用和分发的材质接口。

**触感（第 28 项）：** PLR110 报原细纹理刻度 `ignored_unsupported`。改用[系统触感](../app/src/main/assets/licenses/GestureHaptics-Notices.txt)后，轻档导航／撞边的 TICK、标准档两种场景的 CONFIRM 均得到 `finished`；重复点当前页无新增记录。五项输入、边界和开关用例通过。用户在 `.bench` 上亲手切页、拉到队列顶部，先试标准档、再试轻档；两个场景均反馈「感觉第一档质感好」。结论限这台手机的主观偏好，未测物理振幅。

**普通版设置（第 7、17、18、24、27 项）：** 对话标题旁的说明显示当前服务地址与模型；栈帧标题旁可查看当前恢复方式、选择数量和取空后的保留规则。打开说明不联网、不执行恢复。早期课程提醒展开时标题向右移动；0.11.3 改为移至起始内边距并与规则对齐。普通版与 Gallery 复用同一标题组件。手动取色只改草稿。API 37 普通版通过系统照片选择器选入双色图，取色得到 `#279358`；取消后仍是原值 `#435D92`，显式保存后冷启动保留新色。

**普通版外观（第 11、19、23、25、26 项）：** 新装或重置背景采用 15% 模糊的雾蓝格，已保存的 0%、私图和单页覆盖不变。顶栏背景延伸到状态栏，文字和触控避开系统栏。关于与开源许可列表、公共服务商选项复用壁纸磨砂，密钥字段不参加取样。任务详情三个独立胶囊在 200% 字号横屏仍可点击且不遮住最后一项笔记。API 37 普通版验过这些界面与实色降级；早期 API 26 证据来自隔离设置包。

**交付边界：** 此次普通版导航、工作台及设置共 50 个定向设备用例分批验证，修复后相关用例通过；隔离 Gallery 的 6 个调用者用例通过。桌面组件继续使用实色；目标启动器的实时后景接口与新版固定真机帧预算仍未放行。`:app:assemblePreview` 已生成签名的本地优化 APK，保留 0.11.2（38）；打包清单无 Gallery 或测试夹具入口，未建新标签或发布到 Releases。

### 0.11.3 交互、配色与材质

亮色用亮纸色绘制壁纸和磨砂控件；深色将用户罩色和文字所需的最低保护取较高者，避免重复压暗。两档保留原图和文字对比保护。「跟随应用背景」从指定页面实际使用的内置壁纸或私图生成配色；没有单页覆盖就用全局背景。手动取色仍可只取一次。切换明暗草稿时，壁纸、正文、玻璃取样与系统栏图标跟随同一明暗模式；取消恢复已保存的主题。

「今天」的三角按填充面积质心对齐当前分钟。再点当前页签也会回到现在；手动浏览不随分钟刷新跳走，通知按所选发生项定位。事件视图的轴上显示任务所选图标。课条只在轮廓折射，正文和中间的节次线不向中心吸拢；玻璃高光宽 0.5 dp。周表的单层渐变磨砂伸过日期行 48 dp，不挤压课表或扩大日期触控区。课程默认提醒展开时标题移向起始内边距，与下方规则共线，展开内容淡入。

任务和栈帧的展开、返回采用本地 [BiliPai `3f71931` 的 Android 共享容器渲染分支](../app/src/main/assets/licenses/BiliPai-GPL-3.0.txt)：录制点中实体的即时图层、按宽度等比飞行，再交给已经排版的目的内容。来源丢失沿父视口边缘不透明退出，预测返回可反拖取消。整队压栈和恢复以事务回执的稳定 ID 确认全部任务，只为实际可见且测量完成的行绘制飞行，不要求长列表整队都在屏内。

**从本候选起的固定 120 Hz 帧预算：** 每个场景仍预热后分材质各测五轮。玻璃允许偶发轻微错期：超出截止线的 P95 ≤ 一个刷新周期（8.33 ms），P99 ≤ 两个周期（16.67 ms），应用错期或丢帧比例 < 5%。实色仍要求 P95 ≤ 0 ms 且比例 < 1%。[同一离线工具](../macrobenchmark/frame_gate.py)逐场景判定，不合并场景；历史表保留当时门槛下的结果。模拟器用于功能与画面，不用于固定真机预算。

用新判定重算上表手机空闲时的十份任务卡返回轨迹：玻璃 P95 +5.79 ms、P99 +14.13 ms、错期或丢帧 12/333；实色 P95 −4.49 ms、0/340。两组历史样本按新门槛通过；未据此标为 0.11.3 真机实测。

### 0.11.4 工作台回执

压栈、恢复、移出队列和删除空帧后，回执右上角的小叉只关闭提示；操作行末尾的 [Material Symbols Undo](https://github.com/google/material-design-icons/blob/10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7/symbols/web/undo/materialsymbolsoutlined/undo_24px.svg) 撤回这一次事务。「保留历史」和「补充原因」按回执类型紧靠撤回按钮。布局随阅读方向镜像，小叉和撤回各有 48 dp 触控区。关闭位置与 14 dp 图形来自 [BiliPai 更新提示及首页定位胶囊](../app/src/main/assets/licenses/BiliPai-GPL-3.0.txt)。

### 0.11.5 顶部玻璃、返回与外观修改

顶栏控件从其下方滚动的页面取样。周课表使用同一条日期栏的实测下沿收束磨砂，日期文字处仍有模糊，第一行节次保持清晰。新增任务的字段组沿用设置表单的壁纸磨砂，降低透明度时改用实色。返回过程中，来源控件携带自己的文字和表面，非共享区域保留来源页面的壁纸；取消预测返回留在当前内容。

「色彩」「布局」「材质与动态」的修改就地生效并保存；系统返回保留结果。「放弃修改」撤回本次在当前设置组内的更改，不还原其它组。导入外观包仍要确认差异。调整同一张图片的裁切、模糊和遮罩时保留可见图像。

「布局 → 显示导航文字」默认开启。关闭后，悬浮胶囊和贴底导航都只显示图标，保留完整读屏页名及触控区。英文底栏将 Workspace、Countdown 简写为 Space、CntDown；页面标题与中文名称不变。

助理的短记录从标题下方开始，空白留在消息之后；长对话保留新消息跟随和手动阅读位置。「今天」时间视图用导航箭头的颜色绘制从日始到其质心的轴段，事件轨道压在上面；关闭箭头、切换到其他日期或事件视图时保留普通底线。

### 0.11.6 返回材质、磨砂与时间轴

共享元素的背景随返回进度交接到实际落点；不同页面壁纸、父卡材质与预测返回取消分别验收。设置标题以屏幕为中心；窄屏或大字号下，放不进同一行的「放弃修改」另起一行。

「材质与动态」可把液态折射切换为磨砂。两种效果都只处理后景，保留实色降级。课表的周选择栏使用磨砂，倒数日新增及编辑沿用任务表单材质。

过去日期的时间视图及事件视图整根轴使用导航色，不显示当前时间标。未来日期保留普通底线。新建任务、空档事件和任务模板默认使用「任务」图标；旧记录、历史快照及明确选择的图标不变。

流程图画布与对话展开图沿用 [KotlinFlow 1.0.1 的 Bézier 路径和节点测量](../app/src/main/assets/licenses/KotlinFlow-MIT.txt)。箭头尖位于曲线上，并取该点的切线方向；临时直线连线的箭头沿拖动方向。已有依赖及节点坐标不变。

0.11.7 修正：节点卡片右侧的连线按钮恢复为「→」，可点选后继或拖到目标节点。

### v0.12.0 待排规则、整批操作与桌面时间线

- **待排与重复**：新建任务可以先保存，也可以核对差异后同时安排。待排时可设单点或时长、重复规则和默认提醒，不占时段、不触发通知。普通创建提供「不重复／每天」，高级设置支持按日、周、月、年指定间隔、截止日或次数。单独移动一次仍保留原发生键。
- **队列与栈帧**：队列可多选压栈、完成或删除。完成前会提示将结束多少个重复系列。帧内可恢复或删除所选任务，删除不改帧的历史清单。一次可撤回整批操作；确认前有任务变更归属时，整批不写入。修复手建栈帧添加第二项时可能崩溃的问题。
- **桌面小组件**：「设置 → 通用 → 桌面小组件」提供标准 Android 固定入口。概览可向前、向后翻页，周课表使用应用内课程色；时间线可跨日翻看进行中及接下来的事件。ColorOS 专有卡片未接入。
- **时间轴与返回**：新配置默认显示当前时间的箭头和标签，隐藏横线，已有的显式开关不变。从待排任务等入口返回时使用实际托盘或父卡材质。固定尺寸的玻璃镜片可复用，后方内容仍实时更新。本版最终控件未复测固定真机 120 Hz 帧预算。
- **导航与操作**：MD3 页面不再用独立深色条衬托标题或课表日期，减少透明度和高对比模式仍保留不透明保护。普通窗口下，纯图标贴底导航高 56 dp，触控高度至少 48 dp。液态玻璃下，引导、编辑页、图画布、诊断及聊天「新消息」的按钮各有独立玻璃表面。
- **助理与弹窗**：附件菜单只显示「图片」「文档」及各自图标。点名称打开系统选择器；点 ⓘ 查看该类附件的限制，返回仍可选择。外观分享和备份确认沿用应用弹窗，密钥风险仍直接显示。
- **日程助理（构建 45）。** 明示发送范围；在指定窗口内按队列或指定顺序排程。原输入步骤可局部修订，未排项可单独重试。沿用本仓抽屉、差异卡及本机审批；机制参考 [smolagents 计划暂停（Apache-2.0）](https://github.com/huggingface/smolagents/blob/9c2cdc725b9c78e2d7778d5b513cb44a70b33154/examples/plan_customization/plan_customization.py)、[Pydantic AI 延迟审批（MIT）](https://github.com/pydantic/pydantic-ai/blob/a36f5ad2ac9348e07ba5a6ee5dd8a5cd3060dba3/docs/deferred-tools.md)、[Temporal Cortex 忙段合并（MIT/Apache-2.0）](https://github.com/temporal-cortex/core/blob/1d93942fb47f877e07d3130353e4a05896c9c306/crates/truth-engine/src/freebusy.rs)及 [Goose 会话权限（Apache-2.0）](https://github.com/aaif-goose/goose/blob/022d2b0e9bec7a82f431db739789a68670d9f593/documentation/docs/guides/managing-tools/goose-permissions.md)。只借行为，不引入外部运行时。
- **升级与备份**：Room 17 升至 18，保留旧每日系列、例外和完成键。完整备份与聊天历史写入 v2，可读取 v1、v2；外观包仍为 v1。打开历史不会恢复旧提案的提交权限。

### 历史里程碑验收用例（M1–M6）

|阶段 / 用例|输入 → 可观察结果（校方登录、真实模型、联盟真机和性能有各自的验收条件）|
|---|---|
|M1 `WorkspaceTest`|压栈 `[A,B]` 后加入 X；仅取 B 得 `[B,X]`，再全部恢复得 `[A,B,X]`。空原因允许入栈；事后补原因只改回执对应的帧，原序和快照不变。独立验证队首、队尾、整帧切换和输入失效回滚；重复点、旋转、强停冷启均不重复或丢任务。|
|M2 `DayTimelineTest`|待排「报告提纲」30 分钟拖到 15:45 → 显示 15:45–16:15，仍是同一队列 ID，只有一个块。改到 16:00 → 原块移动；取消排程 → 块消失，队列保留。用 TalkBack 的「安排时间」走同一路。压栈再恢复已排任务，时段不变。|
|M3 `HustImportTest`、`CourseTimelineTest`|自造周数组：首周周一 2026-09-07，第 1、3、9 周周一「操作系统」`JC="5–6"`，地点依次 A、B、B；周 1 重复一条，再加 `JC="实践"`。11 月 2 日起用冬表；待修正项不得成第一节。明确排除后，9 月 7 日显示 A 14:30–16:05，9 月 21 日显示 B，11 月 2 日显示 B 14:00–15:35。相同文件导两次仍三次课程，第 2 周为空。将任务拖入冬令课程 15:00 被拒，旧时段未动；15:35 可紧接安排。在线另须本人在获准设备登录 HUB，选学期、核对一门真实课再确认；遮挡身份/地点，不自动保存响应。|
|M4 `GoalOrderTest`、`GraphTransactionTest`、`GraphEditorTest`|依 A/B/C/D/X 顺序创建，画 `A→B, A→C, B→D, C→D`，选 D：预览并生成 `[A,B,C,D]`，不含 X，A 只一次；原队列不变。拖动 C 不改变次序；加 `D→A` 被拒且图/帧不变；仅选孤立 X 生成一项。生成后改图不改历史帧。|
|M5 `AssistantProposalTest`|从今天页要求「查资料→写提纲→交报告，生成栈帧，只把查资料恢复并安排 16:00」。无冲突时先只有差异，库不动；确认后一个三节点两边图、一帧剩两项、一项回队、一个时段；点第二次无新增。取消、预览后手动移动队列、401、工具参数无效、未获跨页数据授权，均不能静默写入。用测试专用录制响应/HTTP 测试端点复现边界，再以自愿提供的真实 BYOK 服务运行一次；测试替身不进生产。|
|M6 `AppearanceTest` + 真机|切浅/深、品牌/动态色、胶囊/贴底并冷启，布局/点击/偏好一致。360dp 宽、字体 200%、TalkBack、手势返回取消、低端禁玻璃都不丢主操作。同一滚动内容录开/关玻璃，支持档应能看见背景边缘折射。启动器圆形/方圆、单色主题均不裁脸。一台 Kit 能力 `>0` 的真机验 OPEN/BACK、快速打断、返回落点消失；一台能力 0 的设备照常进退。记录协议值、机型、系统和录屏，不记录事件私密正文。|

**M6 性能门槛。** 仅在 M6 建测试专用 `:macrobenchmark`；`benchmark` 构建继承 release、可 profile、仅装测试机，不拆生产模块。在固定真机/刷新率、同一份 30 项队列与一日课表，用 `./gradlew :macrobenchmark:connectedBenchmarkAndroidTest` 分别测玻璃开/关下滚动、卡片往返、面板开合，各五轮，使用 [FrameTimingMetric](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-metrics)。API 31+ 测试机各可用档 `frameOverrunMs` P95 ≤ 0；不过只调/缩小有问题的光学表面再验，不以 debug 模拟器帧率宣称流畅。

宏基准使用独立 `.bench` 包，不读写普通包的日程。只在此变体启用 shell 可 profile 及受 `android.permission.DUMP` 保护的造数入口；通过正常事务写入 30 个任务及当天 5 门双节课。测量前检查实际胶囊状态，不把已降为实色的运行当作玻璃结果。固定设备与刷新率后查看输出 JSON 的 `sampledMetrics.frameOverrunMs` 和每轮 Perfetto trace。模拟器用 `-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.dryRunMode.enable=true` 只能检查交互链路，不用于 P95 判定。

**外部条件不互相代证。** HUB 在线登录、真实付费模型、联盟设备与 SDK 授权分别需要自己的证据。缺条件时仍保留原始文件导入、完整手动操作、普通 Compose 连续转场；只注明相应路径未验，不缩减路线图、不冒充通过。首个开发目标仍是离线可靠地中断和续做，不预设云同步、iOS 或开放 API。

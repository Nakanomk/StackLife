# StackLife

StackLife 是为 Android 手机设计的离线日程工具。用队列决定先做什么，被打断时把现场存进栈帧，回来后接着做。

[![Android 8.0 及以上](https://img.shields.io/badge/Android-8.0%2B-356345)](app/build.gradle.kts) [![GPL-3.0-or-later](https://img.shields.io/badge/license-GPL--3.0--or--later-blue)](LICENSE) [![Android CI](https://github.com/Nakanomk/StackLife/actions/workflows/android-ci.yml/badge.svg?branch=main)](https://github.com/Nakanomk/StackLife/actions/workflows/android-ci.yml)

## [下载 Android APK](https://github.com/Nakanomk/StackLife/releases/download/v0.12.3/StackLife-0.12.3-preview.apk)

**0.12.3 正式版** · [本版更新说明](https://github.com/Nakanomk/StackLife/releases/tag/v0.12.3) · [历史版本](https://github.com/Nakanomk/StackLife/releases) · [从源码构建](#从源码构建)

## 初次使用

从 **0.11.0** 起，新用户可以在首次引导末页点「添加示例并完成」。随后几个示例事件会被加入队列。

为新用户准备的四项练习围绕一次摄影散步展开：调整队列优先级，从「摄影包」栈帧取回装备，按流程图准备第一张照片，再把七天后的倒数日改成自己的出发日！

打开「工作台 → 队列」：点开带「练习」的任务卡，它们的**笔记**里有可以照着做的步骤，新用户可以以此来熟悉这个软件的操作。

## 界面

<table>
<tr>
<td align="center" width="33%"><a href="docs/images/today.webp"><img src="docs/images/today.webp" width="240" alt="今天时间轴上，整理阅读笔记排在 10:00，阅读一章仍在待排队列"></a><br>今天 · 时间轴</td>
<td align="center" width="33%"><a href="docs/images/workspace.webp"><img src="docs/images/workspace.webp" width="240" alt="工作台按优先顺序列出三项任务、时长和已安排的时段"></a><br>工作台 · 队列</td>
<td align="center" width="33%"><a href="docs/images/stack.webp"><img src="docs/images/stack.webp" width="240" alt="临时讨论栈帧中保留了整理资料和完善提纲两项工作"></a><br>工作台 · 栈</td>
</tr>
<tr>
<td align="center"><a href="docs/images/graph.webp"><img src="docs/images/graph.webp" width="240" alt="报告准备画布上，查阅资料、整理提纲、撰写初稿按依赖连线"></a><br>流程图</td>
<td align="center"><a href="docs/images/timetable.webp"><img src="docs/images/timetable.webp" width="240" alt="示例学期周表中，周一、周三和周五各有一门课"></a><br>课表</td>
<td align="center"><a href="docs/images/countdowns.webp"><img src="docs/images/countdowns.webp" width="240" alt="作品展示还有 14 天，开始阅读已累计 30 天，周末出行还有 7 天"></a><br>倒数日</td>
</tr>
</table>

## 基本功能

- **工作台**：队列按优先级排列，可多选压栈、完成或删除。栈帧按行列出任务，点开可看步骤和笔记。在「栈」中删帧时，可保留帧内任务和排程，按原顺序移至队尾；也可一并删除这些任务和排程。已移走的任务和仅被引用的事件不受影响。
- **今天**：待排任务可以拖到时间轴，已排任务也可以拖回待排。重复任务退回或重新安排时只改这一次。排程页能直接完成当前项，未保存的时段、提醒和笔记不会随完成提交。
- **课表**：**一个支持液态玻璃的课表实现**。支持手动录课，或从学校教务网页、导出的周表 JSON 导入。
- **流程图**：在规划一个长线、复杂、环节之间存在先后顺序并且有多个支路的任务时，**可以通过绘制流程图一键生成可以顺序执行的时间清单**。点击节点右侧的「→」选择后继，也可拖动连线。节点可以用模板或引用已有任务；选定目标后，预览它和前置步骤的顺序，再加入队列或另存栈帧。
- **倒数日**：置顶将来的日期，或从过去的日期累计天数。在课次或已排事件的详情点「添加倒数日」，可用这一次的名称和开始日期创建独立记录；改期或删除原日程不影响它。
- **桌面小组件**：「今日概览」可翻页，「本周课表」显示课程颜色，「时间线」可跨日浏览。「日程提示」显示正在进行或接下来的事项、绝对时间及更新时间。点事项可打开详情；在「设置 → 通用 → 桌面小组件」添加。
- **精力管理**：默认关闭。在设置里启用后，可给事项选耗力量级、修正完成登记并自评当天负荷。达到 7 个有效过去日后提供本机参考容量；预约不等于实耗，未完成不推断精力不足。「精力与学习记录」默认包含在备份中，可在导出前取消勾选。
- **笔记与助理**：笔记支持 Markdown 和图片。所有对话入口默认可按需查询全部日程数据，包括备注、步骤、课程详情和精力摘要；发送前可调整数据范围。点击发送才联网，修改日程须在本机核对并确认。

## 从源码构建

安装 JDK 21 和 [Android SDK](docs/guide.md#构建环境)，在仓库根目录运行：

```sh
./gradlew :app:assemblePreview
```

APK：`app/build/outputs/apk/preview/app-preview.apk`。

## 发布与校验

维护者推送带注释的版本标签后，打开 [Android release](https://github.com/Nakanomk/StackLife/actions/workflows/release.yml)，点 **Run workflow**，分支选 `main`，填入标签并选择 `stable`（正式发布）或 `beta`（预发布）。

下载同一版的 APK、`BUILD-INFO.json` 和 `SHA256SUMS`，在下载目录运行：

```sh
sha256sum -c SHA256SUMS
```

[数据与权限、验证范围及签名说明](docs/guide.md)

## 反馈、许可与致谢

在 [Issues](https://github.com/Nakanomk/StackLife/issues) 报告问题时，请附应用版本、Android 版本与复现步骤，隐去课表、账号和密钥。功能约定和验收依据见[产品路线图](docs/roadmap.md)。

StackLife 使用 [GPL-3.0-or-later](LICENSE)。每版对应的源码在该版 Release 的 **Source code** 中。

感谢 [BiliPai](https://github.com/jay3-yy/BiliPai) 提供浮动导航、壁纸和输入框的实现参考；课表提取与节次表移植自 WadwaitaUp，流程图使用 KotlinFlow 和 JGraphT。时间布局、提醒和倒数日分别借鉴 FullCalendar、Etar／Tasks.org 和 TimeTrace；字级与周表交互参考 Now in Android、WakeUp。各组件及移植文件的作者、出处与许可见[随包声明](app/src/main/assets/licenses/)。

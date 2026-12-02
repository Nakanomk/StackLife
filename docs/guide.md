# 数据、权限与发布说明

## 数据与权限

日程、备注、图片和对话历史保存在设备上。系统云备份与设备迁移已在 [Manifest](../app/src/main/AndroidManifest.xml) 和[数据提取规则](../app/src/main/res/xml/data_extraction_rules.xml) 中关闭。可在「设置 → 备份与恢复」手动导出；卸载前请先保存需要保留的数据。

手动规划不需要网络。HUB 在线登录会访问校方网站。日程助理使用你配置的外部模型；点发送时，输入框上方会显示本条消息的接收方和数据范围。默认可按需查询其他日期、队列和栈帧、图、课表、倒数日与普通设置，包括笔记、栈帧原因、课程名和地点。点范围提示或抽屉的「! → 调整数据范围」可收窄。不会附带整库、Cookie、原始课表或未选附件；API Key 在本机加密保存，仅通过鉴权头发送。

告诉助理工作时段、任务和顺序，本机会用真实占位寻找连续空档。方案列出安排和排不下的原因；继续发送可只改其中几步。不满意可放弃。每次应用针对当前版本的具体差异；关闭普通更改的额外确认，仍要手动应用。删除、重复排程、提醒或有冲突的批次始终再次确认。日程变更后须重新核对；浏览历史不会恢复应用权限。

通知权限用于显示日程提醒。未获精确闹钟权限时，提醒可能延迟。开机广播用于重排提醒；处理提醒时，唤醒锁短暂保持 CPU 运行。

### 手动备份

「设置 → 备份与恢复」通过 Android 文件选择器读写 ZIP。可选外观、今天、队列、栈、流程图、课表、倒数日、对话及附件、应用偏好、模型连接。**完整备份默认写入可读取的 API Key。** 仅存到可信位置；可取消「包含已配置的 API Key」，或取消整个连接分类。恢复后用目标设备的 Android Keystore 重新加密。未带密钥的连接只能保留目标设备上同一 HTTPS 来源的密钥。

打开文件后可重新选分类。先核对各类新增、更新、删除及关联影响，再点确认。已选空分类会清空对应数据；若破坏未选日程、任务归属或有效图链接，整批不写入。确认前数据已变化会重新显示差异。包上限为 128 MiB、255 个数据成员、每类 8,192 条记录。系统授权、闹钟实例、未发送草稿、未确认提案和安装会话不迁移；新设备上的桌面组件需要重新添加。

0.12.0 导出的完整备份为 v2，也能读取旧版 v1。只想分享主题时，使用外观设置的专用导入／导出。外观包仍为 v1，只含外观字段和引用的私有壁纸；完整备份不能在这个入口导入。

日程助理的「＋」可选「图片」或「文档」。点旁边的 ⓘ 可查看限制，不会打开选择器。「文档」支持 UTF-8 文本（TXT、MD、CSV、JSON）；PDF 仅发送到已确认支持该文件协议的服务和模型。选择文件不联网，续聊默认不重发历史附件。

## 应用内更新

「设置 → 检查更新」在「帮助与关于」下方。普通版每次冷启动到前台时，若开启自动检查，会静默检查一次本仓库的 GitHub Releases；打开更新页或切换渠道不联网。新安装默认「稳定版」，只接收正式发布；已有更新偏好的安装迁到「测试版」，继续接收正式和预发布。各渠道按发布时间选最新条目，不发送日程、对话或 API Key。

专页显示上次检查、候选版本及发布时间。自动安装默认关闭；开启后仍核对构建号、文件摘要、包名和已安装版本的签名。需要 Android 安装来源授权或系统确认时，回到专页点击对应动作。检查失败会显示原因。

## 验证范围

[发布工作流](../.github/workflows/release.yml) 在 API 37 模拟器上离线安装签名 APK，跳过首次引导，强停后重新打开「今天」。0.12.0 开发期间，PLR110 在 120 Hz 下的任务卡返回、助理收起和打开设置仍有场景超出帧预算；最后一轮控件调整后未复测。历史测量条件和结果见[路线图](roadmap.md#v01018-真机帧预算)。

桌面小组件使用标准 Android 接口。AOSP 启动器实测可固定三种组件；在 PLR110（ColorOS 16.1）测试时，桌面未弹出固定确认框。遇到这种情况，可从启动器的小组件列表查找 StackLife。本版不提供 ColorOS 专有卡片。

本人 HUB 在线登录、真实外部 BYOK 调用尚未验收。普通版使用 Compose 转场，不含联盟 SharedView Kit；SDK 分发授权和支持设备上的系统转场尚未核实。低于 API 33 时使用实色材质。

## 构建环境

使用 JDK 21，在 Android SDK 命令行工具中安装：

```sh
sdkmanager 'platform-tools' 'platforms;android-37.2' 'build-tools;37.0.0'
```

使用仓库的 Gradle wrapper，无需另装 Gradle。0.12.0 使用 Gradle 9.6.0、AGP 9.5.0，Java target 为 17；编译和应用版本见 [`app/build.gradle.kts`](../app/build.gradle.kts)。复现公开包时先检出对应标签，普通版不需要联盟 SDK。运行与 [Android CI](../.github/workflows/android-ci.yml) 相同的检查：

```sh
./gradlew --no-daemon --stacktrace :app:testDebugUnitTest :app:assemblePreview
```

开发用组件目录通过 `./gradlew :app:assembleGallery` 单独构建，APK 在 `app/build/outputs/apk/gallery/app-gallery.apk`。启动 **StackLife Gallery**，选组件、动效或材质，再点示例。顶栏调色板只改变 Gallery 的主题、字号、方向、预览宽度和降级设置；信息按钮显示来源和可操作的验收输入。示例在 `.gallery` 的内存库中，结束进程后重置；它没有联网、安装更新或安排闹钟的权限。不要用 Gallery 测正式包的帧预算。

## 签名与发布

版本标签采用 `vX.Y.Z`，须为带注释的标签，指向已推送到 `main` 的源码提交。`X.Y.Z` 对应 `versionName`；标签注释会用作 Release 说明。从 `main` 手动运行[发布工作流](https://github.com/Nakanomk/StackLife/actions/workflows/release.yml)，明确选择 `stable` 或 `beta`。两者使用同一包名、构建变体和签名；渠道只控制发布标记。工作流按标签构建，在独立任务中签名和测试；已存在的同名 Release 不会被覆盖。

本地 `preview` 用本机 debug 签名，CI 构建阶段用 runner 临时签名。可覆盖更新的 APK 从 [Releases](https://github.com/Nakanomk/StackLife/releases) 下载。正式版和测试版的文件名都以 `-preview.apk` 结尾，渠道以 Release 标记为准。`SHA256SUMS` 校验 APK 和 `BUILD-INFO.json` 的文件内容；`BUILD-INFO.json` 记录源码提交、标签和 Actions 运行链接。

用 Android build-tools 检查 APK 的签名，例如：

```sh
apksigner verify --verbose --print-certs StackLife-0.12.0-preview.apk
```

签名者应只有一个，证书 SHA-256 为 `6a51915f4e57205dfd4e5f1bee5bac6c14434e7bdaa2050c165975a512b758d9`。这是证书指纹，APK 文件的摘要随版本变化。

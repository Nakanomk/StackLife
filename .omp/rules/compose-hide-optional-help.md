---
name: compose-hide-optional-help
description: "界面默认不展示可省略的说明小字；确有帮助的内容放进 ⓘ。"
condition: "\\b(?:Text|BasicText|stringResource|uiText)\\s*\\(|\\b(?:supportingText|supportingContent|helperText|subtitle|summary|caption|description)\\s*="
question: "这段代码是否在默认界面上常驻展示了非必要的解释，例如在按钮下复述按钮用途、在卡片副标题里教用户做显而易见的操作？只判断可省略的说明；字段名、实际值、状态、报错、必要的授权或风险提示，以及点击 ⓘ 后才出现的帮助均不算。"
scope: ["tool:edit(app/src/main/**/*.kt)", "tool:write(app/src/main/**/*.kt)"]
---

先删掉说明，单看控件名称和当前状态：如果用户仍知道怎么做，就不要补小字，也不用加图标。确有用处但不影响当下决定的细节，放进就近的 **ⓘ**，点开才显示。错误、授权范围和不可逆后果在用户做决定的位置直接写清楚。
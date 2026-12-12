# 07 · Web UI 视觉设计：黑曜石仪表台

> 面向现有 `AgentLoop` 的 Web 适配层（JVM 内 HTTP + SSE），只定义页面与视觉，不改变 Agent 核心。
> 画布稿：[`pureharness-web-ui.vetd`](../pureharness-web-ui.vetd)；四个 frame 分别为工作台、审批、空状态、移动端。

## 1. 设计方向

**一句话：把 AgentLoop 的循环做成页面骨架。**

每一轮助手回复都挂在一条黄铜色的 **Loop 脊柱** 上：轮次、工具调用、结果、审批是脊柱上的节点；工具参数、耗时、token 是仪表读数。用户消息是桌面上唯一的「纸片」，其余界面是深石墨的机箱。

三个关键词：

- **仪器感**：信息按刻度排列，数值用等宽字，状态用信号色，不用彩色卡片堆层级。
- **低噪音**：一屏只有一处主色（黄铜），成功是低饱和玉绿，失败是陶土红；其余全部是石墨、骨白与灰。
- **可追溯**：工具调用不是临时 toast，而是留在对话历史里的证据；审批不是 modal，而是流程中必须经过的一道闸门。

这不是通用后台模板：没有白卡片铺灰底，没有 indigo 主色，没有「欢迎回来」的 hero，没有把每次工具调用塞进浮层。

## 2. 基础规范

### 2.1 色板

| Token | 色值 | 用途 |
|---|---|---|
| `--color-surface` | `#0C0D0F` | 页面底、对话底 |
| `--color-panel` | `#141619` | 左侧会话栏、右侧运行记录 |
| `--color-raised` | `#1B1E23` | 输入台、选中会话、下拉项 |
| `--color-line` | `#262A30` | 1px 分隔线、卡片边 |
| `--color-surface-foreground` | `#ECE8DF` | 正文、标题（暖骨白，不是纯白） |
| `--color-muted` | `#8B929B` | 次级说明、工具参数 |
| `--color-faint` | `#626A74` | 三级元数据（11px 下限） |
| `--color-primary` | `#C9A45A` | 黄铜信号：运行中、Loop 脊线、审批边 |
| `--color-primary-foreground` | `#17130B` | 黄铜底上的字 |
| `--color-success` | `#6FAF8E` | 工具成功、连接正常 |
| `--color-danger` | `#C96A5B` | 工具失败、运行错误 |
| `--color-bone` | `#E9E3D5` | 用户消息纸片 |
| `--color-bone-foreground` | `#191610` | 用户消息文字 |
| `--color-approval-surface` | `#191610` | 审批卡的深黄铜底 |

使用比例：页面 90% 以上是石墨与灰；黄铜只出现在「正在发生」与「需要你决定」的地方；用户消息是唯一大面积浅色块。**一个屏幕不同时出现两种以上的状态色。**

### 2.2 字体

```css
--font-display: "Bricolage Grotesque Variable", "PingFang SC", "Microsoft YaHei", sans-serif;
--font-sans: "IBM Plex Sans Variable", "PingFang SC", "Microsoft YaHei", sans-serif;
--font-mono: ui-monospace, "SF Mono", "JetBrains Mono", Menlo, Consolas, monospace;
```

- **展示字**：Bricolage Grotesque。用在页面标题、空状态 h1、运行记录里的大数字。中文回退到苹方，所以中文标题的「骨架」由字号与字重承担，不依赖花体。
- **正文**：IBM Plex Sans。14px / 1.75；对话正文最大宽度 680px。
- **遥测**：等宽字。工具名、参数、耗时、token、session id 全部 `tabular-nums`，数字列必须对齐。
- **字号阶梯**：11（元数据）/ 12.5（控件与列表）/ 14（正文）/ 17（工作区标题）/ 46（仅空状态 h1）。每张 frame 最多出现四级。

### 2.3 圆角、阴影、间距

| 项 | 规范 |
|---|---|
| 圆角 | 控件 6px；列表行/标签 8px；工具卡/消息/审批 10px；输入台 13px；状态点 999px。不做全胶囊按钮。 |
| 阴影 | 只有两个「浮起来」的对象：输入台 `0 24px 60px rgba(0,0,0,.5)`；用户纸片 `0 10px 30px rgba(0,0,0,.22)`。其余一律用 tone step 或 1px 线，**边框与阴影不同时出现**。 |
| 间距 | 4px 基准；8 / 12 / 16 / 24 / 32 / 48。主区左右 32px；对话分组间距 16px；同一组内部 8px。 |
| 布局尺寸 | 左栏 264px；右栏 300px；阅读列最大 760px，正文 680px；顶栏 64px；输入台约 112px。 |

## 3. 页面布局

### 3.1 桌面（≥1280px）

```
┌──────────────┬──────────────────────────────────┬──────────────────┐
│ 264          │ 顶栏 64                          │ 300              │
│ 会话台账      │ ┌────── 760 阅读列 ──────┐       │ 运行记录          │
│              │ │ 用户纸片 / 助手回合      │       │ 轮次 / token     │
│ 今天          │ │ Loop 脊柱 + 工具卡       │       │ 事件列表          │
│ 昨天          │ └────────────────────────┘       │                  │
│ 更早          │ ┌────── 760 输入台 ──────┐       │                  │
│ 模型 / 审批   │ └────────────────────────┘       │                  │
└──────────────┴──────────────────────────────────┴──────────────────┘
```

- **左栏是「会话台账」不是「导航菜单」**：按今天 / 昨天 / 更早分组，每行两行信息（标题 + 时间 · 消息数），当前会话只靠亮度与底色区分，不加彩色左边条。
- **中间是阅读列**：标题在顶栏左侧，对话在中间，输入台固定在底部。消息多时只滚消息区，顶栏与输入台不动。
- **右栏是可选仪表**：默认只在 ≥1280px 常驻；显示当前轮次、耗时、上下文估算、事件流。用户可折叠。

### 3.2 响应式

| 断点 | 行为 |
|---|---|
| ≥1280 | 三栏完整布局，右栏常驻。 |
| 960–1279 | 右栏收起为抽屉，顶栏的 panel 图标打开；阅读列仍 760px。 |
| 640–959 | 左栏变成抽屉，顶栏左侧出现菜单按钮；阅读列最大 720px，左右 24px。 |
| <640 | 单列。顶栏 56px；对话左右 16px；工具卡全宽；审批卡内联在消息流中、位于输入台上方；右栏改为底部上滑的「运行记录」sheet，由顶栏活动按钮打开。 |

移动端不画手机壳、不画状态栏（这是 Web 页面），只处理安全区 padding 与触摸尺寸：所有按钮 ≥ 32×32px，输入台发送键 28px 但在底栏留 12px 内边距。

### 3.3 滚动策略

- 消息区独立滚动，`scrollbar-width: thin`；滚动条只在 hover 时显色。
- 默认「贴底」：用户发送后自动滚到底部；流式增量时保持贴底。
- 用户手动向上滚动后停止自动贴底，右下出现「回到最新 ↓」小胶囊；点击后恢复。
- 会话切换时保留各自滚动位置（可选）；MVP 先统一回到底部。

## 4. 组件视觉

### 4.1 会话侧栏 `SessionSidebar`

- 品牌：`orbit` 图标（黄铜）+ `pureharness` 16px display；右上角设置。
- 新建会话：40px 高，`bg-raised` + 1px 线，左侧 `+` 黄铜，右侧 `⌘N` 11px 等宽。
- 搜索：32px 高，半透明底，无边框；快捷键 `/`。
- 会话组标题：11px `text-faint`，句首大写，不加 tracked uppercase。
- 行：12.5px 标题、11px 元数据；当前会话底色 `bg-raised`，右侧 6px 黄铜点。
- 底部：模型状态（绿点 + `deepseek-chat` + `API`）；审批档位行（盾牌 + 文案 + chevron）。

### 4.2 顶栏 `WorkspaceHeader`

- 高 64px，1px 下边线；标题 17px display，第二行 11px 等宽：`sessionId / 消息数 · tokens`。
- 右侧状态胶囊：11px 文本 + 6px 状态点；运行中/等待审批用黄铜呼吸点，就绪用玉绿。
- 「报文」按钮打开原始 JSON 抽屉；panel 图标折叠右栏。
- 顶栏不放假搜索、假铃铛、假头像。

### 4.3 用户消息 `UserMessage`

- 右对齐，最大 560px；骨白纸片 `#E9E3D5`，深墨字 `#191610`；10px 圆角。
- 内边距 12/16，13.5px / 1.75；消息下方右对齐 11px 等宽时间。
- 无头像、无「你」标签；纸片本身就是「我说的」。
- 纸片阴影只负责从石墨桌面上「抬起」，不是卡片装饰。

### 4.4 助手回合 `AssistantTurn`

- **没有气泡**。助手内容直接在石墨底上排版，像一份仪表打印件。
- 顶部标签行：小 orbit 图标 + `pureharness` 11px display；细分隔线；`第 N 轮 · HH:mm:ss` 11px mono。
- 思考区：默认折叠为一行 `思考 6.2s · 先找文件，再统计行数`，11px 灰；展开后左侧 1px 线、11.5px 斜体灰，最多显示 6 行后渐隐。
- Loop 脊柱：从标签下方开始，1px `--color-primary/25` 竖线；每个节点 7px 圆点，成功为玉绿、失败为陶土红、运行中为黄铜呼吸点。
- 最终回答：14px / 1.75，最大 680px；段落之间 12px；行内代码用 `bg-raised` + 11px mono + 黄铜字。
- 消息动作（复制 / 重试 / 从这里分支）在 hover 时出现，11px 灰；不占据默认视觉。

### 4.5 工具卡 `ToolCallCard`

工具卡是「仪表的读数」，永远挂在 Loop 脊柱上，不漂在对话外。

| 状态 | 外观 |
|---|---|
| **运行中** | 边框 `primary/35`；顶部 1px 扫描条 1.8s 循环；左侧 loader 旋转；右侧「运行中」黄铜 11px；展开区显示「正在读取第 40–120 行…」或流式输出预览。 |
| **成功** | 边框 `line`；右侧玉绿 `check` + 耗时（`18ms`，等宽 tabular）；卡片可折叠，展开后是 11px mono 结果，行高 18px，带行号/缩进。 |
| **失败** | 边框 `danger/30`；右侧陶土红 `x` + 「失败」；展开区原样显示 `ToolRegistry` 返回的字符串，例如「错误：目标是目录，不是文件。请改用 fs_glob 或 fs_grep。」不弹 toast。 |
| **等待审批** | 卡片本身让位给 `ApprovalGate`；节点保持黄铜呼吸。 |

- 工具名 11.5px mono，参数 11px mono `text-faint`，过长省略号截断，但 title 提供完整参数。
- 信号面板顶部用圆环显示上下文占比；下方提供“自动压缩”阈值下拉（运行时生效）。更细的六类拆解保留在 `ContextReport` / CLI `/context`，Web 面板暂不展示 treemap。
- 再下面是 MCP 服务器区：显示每个 server 的传输方式、OAuth / sampling / lazy 标记、连接状态、工具数 / 资源数 / 提示词数，以及前几个工具名。
- 工具图标按语义：`fs_glob` 文件夹搜索、`fs_grep` 搜索、`fs_read` 文件代码、`fs_write` 文件加号、`fs_edit` 文件编辑笔、`web_fetch` 地球、`run_command` 终端、`calculator` 计算器。
- 多个工具按调用顺序纵向排列；并行调用也按 `tool_call.id` 顺序展示，不合并成「3 个工具」抽象块。

### 4.6 审批闸门 `ApprovalGate`

**不用 modal。** 审批是流程中的一道闸门，应该留在对话上下文里。

- 外层：10px 圆角、`primary/35` 1px 边、`#191610` 深黄铜底；无阴影。
- 头部：`shield-alert` 黄铜图标 + 「需要你的批准」13px；下方 11px 灰「模型请求写入工作区文件」；右侧「高风险 · 写入」10px 黄铜 pill（浅黄铜底）。
- 主体：
  - 第一行：`tool` / `fs_write` / `docs/llm-stats.md` / 「新增文件」；
  - 第二块：带行号的 diff 预览，`+` 行玉绿，正文灰；最多 6 行，超出折叠「展开全部」；
  - 第三行：11px 灰说明「将写入 6 行文本。该操作会修改工作区，批准后无法从对话历史撤销。」
- 底部操作：左侧 11px 灰「拒绝后，模型会收到反馈并换方案」；右侧 `拒绝 Esc`（幽灵）、`本会话都允许`（线框）、`允许一次 ⌘↵`（黄铜实底）。
- 审批出现时：输入台降为 55% 不透明度并显示锁图标「Agent 已暂停 · 等待你处理上面的审批」；右栏变「等待批准」；对话其余部分不变暗，保留上下文。
- 移动端：同一张卡占满内容宽，按钮换行，主按钮仍为黄铜。

### 4.7 输入台 `Composer`

- 760px 宽，13px 圆角，`bg-raised`，只靠阴影浮起；底部工具栏 36px。
- 文本区 2 行起，自动增高至 6 行；`Enter` 发送，`Shift+Enter` 换行。
- 工具栏左：审批档位（盾牌 + 变更前确认）、模型状态（绿点 + `deepseek-chat`）；右：`⌘↵ 发送`、运行中显示停止方键。
- **运行中**：顶部 1px 黄铜扫描线；文本区仍可输入（用于排队）；发送键保留，停止键单独出现。
- **等待审批**：整个输入台 55% opacity，锁图标 + 文案，禁止提交。
- 底部 11px 灰：`Enter 发送 · Shift+Enter 换行` 与 `≈ 68 tokens`。

### 4.8 空状态 `EmptyState`

- 不用通用插画，直接用产品自己的 **Loop 示意图**：模型 → 工具 → 回填 → 继续，一条 1px 黄铜线，四个 18px 线性图标；下方 11px mono 注脚 `result → history → model，循环直到模型不再请求工具`。
- 标题 46px display「让循环可见。」；副文案 14px 灰，最多 520px。
- 「从这些开始」三条真实任务（不是 `Item 1/2/3`）：
  - 读一遍 AgentLoop.java，解释第 4 步为什么是支点
  - 统计 llm 包的 Java 类数与总行数
  - 找出 docs 里所有讲 SSE 的段落并做对比
- 每行右侧显示会调用的工具名（`fs_read` / `fs_glob · run_command` / `fs_grep`），让用户先理解 harness 的能力边界。
- 输入台在下方居中；右栏显示「还没有运行记录」的空仪表，而不是隐藏。

### 4.9 错误与系统事件

系统事件不弹 toast，也不伪装成助手消息，而是 Loop 脊柱上的「事件带」：

| 事件 | 视觉 |
|---|---|
| `LlmException` / 网络错误 | 陶土红边框的窄条，`triangle-alert` 图标，标题「本轮中断」，下方原始 message；右侧「重试」文字按钮。 |
| `onCompact` | 黄铜色窄条：「上下文压缩：10 条 → 7 条」，右侧「查看摘要」。 |
| `onCompactFailed` | 黄铜色窄条：「压缩失败，历史保持原样，下轮再试」，附原因。 |
| `onTruncate` | 陶土红窄条：「连续压缩失败，已强制截断：18 条 → 7 条」，明确中间对话已丢失。 |
| 工具错误 | 留在工具卡内（见 4.5），不升级成页面级错误。 |
| 会话保存失败 | 顶栏下方 1px 警告条：「会话保存失败：磁盘空间不足」，不阻断当前对话。 |

### 4.10 运行记录 `RunInspector`

- 300px，`bg-panel/50`，左边线；顶部 64px。
- 运行中：11px「实时 · 第 2 轮」+ 等宽 `00:04.2`；28px display「正在执行」；一句 11.5px 灰说明；token 进度条（12% 黄铜，底 `bg-raised`）；事件列表按时间倒序/正序？设计稿用正序，最新的在底部，运行中自动跟随；底部压缩阈值与 session id。
- 等待审批：标题变「等待批准」，说明「模型停在 fs_write 之前，批准后会继续同一条历史」；底部快捷键提示。
- 空闲：活动图标 + 「还没有运行记录」+ 一句说明，不显示假数据。

## 5. 动效与「炫酷」落点

原则：**动效只解释状态变化，不做入场表演。** 同一时刻最多两个动画同时存在。

| 场景 | 做法 | 时长 |
|---|---|---|
| 流式正文 | 文本按 30–60ms 批量追加，不逐字弹跳；段尾 2×16px 黄铜光标，`steps(1)` 1.1s 闪烁；新段落 160ms 淡入 4px。 | 160ms / 1.1s |
| 思考通道 | 灰斜体 + 黄铜呼吸点；正文开始后自动折叠为「思考 6.2s」，不占用正文空间。 | 2.4s 呼吸 |
| 工具运行 | 卡片顶部 1px 扫描条从 -100% 到 320%，1.8s 循环；loader 1s 线性旋转；耗时每 100ms 更新。 | 1.8s / 1s |
| 工具成功 | 黄铜扫描条消失，边框过渡到 `line`，对勾 scale 0.9→1；无彩带、无音效。 | 120ms |
| 审批出现 | 卡片从 8px 下方升起并淡入，黄铜边先亮后稳定；输入台同步降透明度。 | 180ms |
| 会话切换 | 消息区淡出/淡入 120ms + 4px 位移；侧栏选中行只变亮度。 | 120ms |
| 右栏开合 | 宽 300px ↔ 0，180ms ease-out；内容不淡入。 | 180ms |
| 回到最新 | 胶囊 120ms 出现；点击后平滑滚到底部。 | 120ms |

`@media (prefers-reduced-motion: reduce)`：把所有 `animation` 与 `transition` 设为 `0.01ms`，保留最终状态；流式仍按批量追加，只是无光标闪烁。

**不要做的**：
- 每个 token 的 spring 动画、彩色 glow、粒子、打字机音效；
- 消息逐条入场；
- 工具卡成功时的全屏彩带；
- 审批用模态遮罩抢走对话上下文；
- 背景大渐变、玻璃拟态堆满整个界面。这些会把「仪器」变成「演示屏」。

## 6. 与 SSE 适配层的对应关系

Web 适配层在 JVM 内把 `AgentLoop` 的回调转成 SSE 事件。UI 只消费事件，不推断状态：

| SSE 事件 | 来源 | UI 行为 |
|---|---|---|
| `run.start` | `AgentLoop.run()` 开始 | 新建一条助手回合，状态 `streaming`；右栏开始计时。 |
| `reasoning.delta` | `ChatModel.chatStream(... onReasoning)` | 追加到思考缓冲；显示「思考中」呼吸点。 |
| `message.delta` | `ChatModel.chatStream(... onDelta)` | 追加到正文；维护光标；触发贴底滚动。 |
| `round.start` | `LoopListener.onRound` | 添加「第 N 轮」标记；右栏轮次 +1。 |
| `tool.call` | `LoopListener.onToolCall` | 创建运行中的工具卡；记录开始时间。 |
| `tool.result` | `LoopListener.onToolResult` | 工具卡变为成功/失败；结果原文进展开区；右栏记耗时。 |
| `approval.request` | `Approver.approve` 的 Web 实现（阻塞在闸门上） | 在工具卡位置渲染 `ApprovalGate`；输入台锁定；右栏暂停。 |
| `approval.resolved` | `POST /approvals/{id}` | 闸门收起，工具卡继续运行/变为拒绝结果。 |
| `compact` | `LoopListener.onCompact` | 黄铜系统事件带「10 条 → 7 条」。 |
| `compact.failed` | `LoopListener.onCompactFailed` | 黄铜警告条 + 原因。 |
| `truncate` | `LoopListener.onTruncate` | 陶土红警告条，明确中间消息丢失。 |
| `run.end` | `AgentLoop.run` 返回 | 回合完成；带 `usage`（服务端真值）；右栏停止计时。 |
| `error` | `LlmException` / 适配层异常 | 当前回合错误条；保留已流出的内容。 |

审批是唯一需要反向通道的状态：`POST /api/runs/{runId}/approvals/{approvalId}`，body `{ decision: "allow" | "deny" | "always" }`；SSE 连接保持，服务端放行被阻塞的 `AgentLoop` 线程。

因为发送消息是 POST，**不要用浏览器原生 `EventSource`**（它只支持 GET）：用 `fetch` 拿到 `ReadableStream` 后自己按 SSE 分帧，或者使用 `@microsoft/fetch-event-source`。上面的 `readSse` 就是最小实现。

## 7. 关键代码示例

### 7.1 主题 token（`theme.css`）

```css
@import "@fontsource-variable/bricolage-grotesque";
@import "@fontsource-variable/ibm-plex-sans";

@theme {
  --color-surface: #0c0d0f;
  --color-panel: #141619;
  --color-surface-foreground: #ece8df;
  --color-muted: #8b929b;
  --color-faint: #626a74;
  --color-primary: #c9a45a;
  --color-primary-foreground: #17130b;
  --color-line: #262a30;
  --color-raised: #1b1e23;
  --color-success: #6faf8e;
  --color-danger: #c96a5b;
  --color-bone: #e9e3d5;
  --color-bone-foreground: #191610;

  --radius-card: 10px;
  --font-display: "Bricolage Grotesque Variable", "PingFang SC", "Microsoft YaHei", sans-serif;
  --font-sans: "IBM Plex Sans Variable", "PingFang SC", "Microsoft YaHei", sans-serif;
}
```

### 7.2 SSE 解析与状态 reducer（React + TypeScript）

```tsx
type ToolRun = {
  id: string;
  name: string;
  args: string;
  status: "running" | "success" | "error";
  result?: string;
  startedAt: number;
};

type Turn = {
  id: string;
  round: number;
  reasoning: string;
  content: string;
  tools: ToolRun[];
  status: "streaming" | "waiting-approval" | "done" | "error";
};

type AgentEvent =
  | { type: "run.start"; runId: string }
  | { type: "reasoning.delta"; text: string }
  | { type: "message.delta"; text: string }
  | { type: "round.start"; round: number }
  | { type: "tool.call"; id: string; name: string; arguments: string }
  | { type: "tool.result"; id: string; content: string; isError?: boolean }
  | { type: "approval.request"; id: string; tool: string; arguments: string }
  | { type: "approval.resolved"; id: string; decision: string }
  | { type: "compact"; before: number; after: number }
  | { type: "run.end"; usage?: { promptTokens: number; completionTokens: number; totalTokens: number } }
  | { type: "error"; message: string };

async function readSse(
  stream: ReadableStream<Uint8Array>,
  onEvent: (event: AgentEvent) => void,
) {
  const reader = stream.getReader();
  const decoder = new TextDecoder();
  let buffer = "";

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });

    let boundary = buffer.indexOf("\n\n");
    while (boundary >= 0) {
      const block = buffer.slice(0, boundary);
      buffer = buffer.slice(boundary + 2);

      const data = block
        .split("\n")
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.slice(5).trim())
        .join("\n");

      if (data) onEvent(JSON.parse(data) as AgentEvent);
      boundary = buffer.indexOf("\n\n");
    }
  }
}
```

状态更新保持纯函数，`useAgentStream` 只负责连接与分发：

```tsx
function reduceTurn(turn: Turn, event: AgentEvent): Turn {
  switch (event.type) {
    case "reasoning.delta":
      return { ...turn, reasoning: turn.reasoning + event.text };
    case "message.delta":
      return { ...turn, content: turn.content + event.text };
    case "round.start":
      return { ...turn, round: event.round };
    case "tool.call":
      return {
        ...turn,
        tools: [
          ...turn.tools,
          {
            id: event.id,
            name: event.name,
            args: event.arguments,
            status: "running",
            startedAt: performance.now(),
          },
        ],
      };
    case "tool.result":
      return {
        ...turn,
        tools: turn.tools.map((tool) =>
          tool.id === event.id
            ? {
                ...tool,
                status: event.isError ? "error" : "success",
                result: event.content,
              }
            : tool,
        ),
      };
    case "approval.request":
      return { ...turn, status: "waiting-approval" };
    case "approval.resolved":
      return { ...turn, status: "streaming" };
    case "run.end":
      return { ...turn, status: "done" };
    case "error":
      return { ...turn, status: "error" };
    default:
      return turn;
  }
}
```

### 7.3 工具卡的结构（节选）

```tsx
<div className={`relative overflow-hidden rounded-[10px] border bg-panel/75 ${
  status === "running" ? "border-primary/35"
  : status === "error" ? "border-danger/30"
  : "border-line"
}`}>
  {status === "running" && (
    <div className="absolute inset-x-0 top-0 h-px overflow-hidden bg-primary/15">
      <div className="h-px w-1/3 animate-scan bg-primary" />
    </div>
  )}

  <div className="flex h-10 items-center gap-2 px-3">
    <span className={`${iconFor(name)} size-3.5 text-muted`} />
    <span className="font-mono text-[11.5px] text-surface-foreground">{name}</span>
    <span className="min-w-0 truncate font-mono text-[11px] text-faint">{args}</span>
    <span className="ml-auto flex items-center gap-1.5">
      {status === "running" ? (
        <><span className="icon-[lucide--loader-circle] size-3 animate-spin text-primary" />
          <span className="text-[11px] text-primary">运行中</span></>
      ) : status === "error" ? (
        <><span className="icon-[lucide--x] size-3 text-danger" />
          <span className="text-[11px] text-danger">失败</span></>
      ) : (
        <><span className="icon-[lucide--check] size-3 text-success" />
          <span className="font-mono text-[11px] tabular-nums text-faint">{duration}</span></>
      )}
    </span>
  </div>

  {open && <div className="border-t border-line/60 bg-surface/45 px-3 py-2.5 font-mono text-[11px] leading-[18px] text-muted">{children}</div>}
</div>
```

完整实现见画布工程：[`components/ToolCard.tsx`](../pureharness-web-ui.vetd/components/ToolCard.tsx)。

## 8. 可直接实现的最小视觉版本

### 8.1 技术栈

- **Vite + React 19 + TypeScript**：启动快，和设计稿的 TSX 结构一一对应。
- **Tailwind CSS v4**：直接在 `theme.css` 里写 `@theme` token；设计稿的类名可以原样搬。
- **`react-markdown` + `remark-gfm`**：助手回答天然是 Markdown（表格、代码、列表）。
- **`useReducer` + `fetch` ReadableStream**：不引入 Redux/Zustand；一次运行一个 reducer，足够。
- **图标**：Lucide（通过 Iconify 或 `lucide-react`），线宽统一 1.5–2px。
- **代码高亮**：MVP 先不做；第二轮接 Shiki（见 §9）。

不建议一开始就上：组件库（MUI/Ant）、全局状态管理、WebSocket、服务端渲染。这个界面只有一条主流程，复杂度应该留在 Agent 侧。

### 8.2 MVP 页面与组件（按实现顺序）

1. `AppShell` + `SessionSidebar` + `WorkspaceHeader`：先把三栏骨架、颜色、字体钉死。
2. `useAgentStream`：接 `POST /api/sessions/{id}/messages` 与 SSE，先把 `message.delta` 跑通。
3. `MessageList` + `UserMessage` + `AssistantTurn`：纯文本对话可用。
4. `ToolCallCard` 三态：`tool.call` / `tool.result` 接入；这是这个产品的识别度所在，不能后补。
5. `ApprovalGate` + `POST /approvals/{id}`：审批闭环；没有它，写文件/跑命令不可用。
6. `EmptyState`、错误条、压缩/截断事件：状态完整性。
7. 响应式：<640 单列、640–959 抽屉、960–1279 右栏抽屉。
8. 最后再做动效与微交互，不要在骨架没稳之前堆动画。

**MVP 不做**：登录/多用户、设置页、主题切换、分支树、原始报文面板、代码高亮、虚拟滚动。先把「发一条消息 → 看到流式回答 → 看到工具运行 → 批准一次写文件」这条闭环做好。

### 8.3 目录结构建议

```text
web/
  src/
    main.tsx
    app/
      Workspace.tsx          # 唯一主路由：/
      providers.tsx
    components/
      AppShell.tsx
      SessionSidebar.tsx
      WorkspaceHeader.tsx
      MessageList.tsx
      UserMessage.tsx
      AssistantTurn.tsx
      ToolCallCard.tsx
      ApprovalGate.tsx
      Composer.tsx
      RunInspector.tsx
      EmptyState.tsx
      SystemEvent.tsx
    hooks/
      useAgentStream.ts
    lib/
      sse.ts
      types.ts
    styles/
      theme.css
```

`Workspace.tsx` 根据 `messages.length` 与 `activeRun` 渲染空状态或对话；审批只是 `activeRun.status === "waiting-approval"` 的一个分支，不单独做路由。这样刷新页面恢复会话时不会出现「审批页 URL」这种伪状态。

## 9. 后续迭代

| 方向 | 做法 | 优先级 |
|---|---|---|
| **主题切换** | 把 `theme.css` 的 token 复制成 `[data-theme="paper"]` 覆盖：暖纸底 + 墨绿 + Newsreader，对应画布提案「实验室台账」。切换只换变量，组件不动。 | 中 |
| **代码块高亮** | `react-markdown` 的 `code` 渲染器接 Shiki；主题用 `github-dark-dimmed` 改成石墨底，行号默认关闭，超过 20 行折叠。 | 高 |
| **多轮分支可视化** | 每个助手回合存 `parentId`，左侧用 2px 分支线在消息间分叉；点击「从这里分支」创建新 session（后端保存为新会话），不覆盖原历史。 | 中 |
| **原始报文 / Trace** | 顶栏「报文」打开右侧抽屉，按 SSE 事件时间轴展示 `request/response` 原始 JSON；复用当前 `.ph-scroll` 与 mono 样式。 | 中 |
| **子代理嵌套** | `SubAgentTool` 的子事件用缩进 16px 的二级 Loop 脊柱展示，颜色降为 `muted`，默认折叠，只显示「子代理 · 6 轮 · 2 个工具」。 | 低 |
| **命令面板** | `⌘K` 搜索会话、切换审批档位、打开 Trace；结果按最近使用排序，不用大而全的设置页。 | 低 |
| **长会话性能** | 消息超过 200 条时用 `@tanstack/react-virtual` 只渲染可视区；工具卡展开状态存在 `Map<toolCallId, boolean>`，不依赖 DOM。 | 低 |
| **无障碍** | 所有图标按钮加 `aria-label`；流式区域 `aria-live="polite"` 但只在 `run.end` 播报摘要；颜色对比度全部 ≥ 4.5:1（已按此标准选色）。 | 高 |

## 10. 视觉验收清单

- [ ] 第一眼能看到「当前进行到第几轮 / 有没有工具在跑 / 要不要我审批」。
- [ ] 一屏只有一处黄铜主色，成功/失败只在工具节点上出现。
- [ ] 工具调用永远在对话历史里，刷新后仍在；不依赖 toast。
- [ ] 审批卡在消息流中，输入台明确暂停；拒绝路径可用。
- [ ] 空状态不是「暂无数据」，而是 Loop 示意图 + 三个真实任务。
- [ ] 640px 以下没有横向滚动，工具参数可截断，审批按钮不换行溢出。
- [ ] 所有小于 11px 的文字都已消灭；所有图标都有语义，不是装饰。
- [ ] `prefers-reduced-motion` 下界面仍然可用且没有闪烁。

## 11. 浅色变体：月白光轨

浅色版独立落在画布 [`pureharness-web-ui-light.vetd`](../pureharness-web-ui-light.vetd)，与深色版共享同一套组件语义，只替换主题与三处图形：

| 项 | 深色「黑曜石」 | 浅色「月白光轨」 |
|---|---|---|
| 页面底 | `#0C0D0F` 石墨 | `#F3F2ED` 月白瓷面 + 32px 技术网格 |
| 主色 | `#C9A45A` 黄铜 | `#2557FF` 电光蓝 |
| 用户消息 | 骨白纸片 | 反向的墨黑纸片 `#17181A` + 暖白字 |
| 右侧面板 | 线性 token 进度条 + 事件列表 | 112px conic 环形上下文表 + 事件轨 |
| Loop 脊柱 | 1px 黄铜线 + 7px 节点 | 1px 蓝色光轨 + 沿轨下行的光脉冲 + 发光运行节点 |
| 空状态 | 横向四节点 Loop 示意 | 360px 轨道图：LOOP 核心 + 四节点绕轨 |
| 输入台 | 石墨面板 + 黄铜边 | 磨砂白玻璃 + 电光蓝边缘 + 蓝色投影 |

浅色版不是「把深色刷白」：它保留了一个大面积深色对象（用户消息），让页面有明确的明暗节奏；电光蓝只用于运行、审批与关键数据。CSS 变量与深色版完全同名，因此组件代码可以直接复用，只要外层加 `.theme-light` 或切换 `theme.css`。

浅色主题 token：

```css
@theme {
  --color-surface: #f3f2ed;
  --color-panel: #eae8e1;
  --color-surface-foreground: #141517;
  --color-muted: #5f6368;
  --color-faint: #666a6f;
  --color-primary: #2557ff;
  --color-primary-foreground: #ffffff;
  --color-line: #d8d4c9;
  --color-raised: #ffffff;
  --color-success: #0b7352;
  --color-danger: #b83a27;
  --color-bone: #17181a;
  --color-bone-foreground: #f7f5ee;
  --color-approval-surface: #eef2ff;
}
```


## 12. 工程落地状态

- **Web 适配层**：`src/main/java/cn/codez/pureharness/web/`
  - `WebMain`：启动入口，`mvn -q -Pweb compile exec:java`，默认端口 7860。
  - `WebServer`：JDK `HttpServer` 路由、静态资源、SSE、审批回传。
  - `SessionRuntime`：每个会话独立的 `AgentLoop` / `ToolRegistry` / 历史。
  - `WebApprover` + `RunContext`：把 `Approver.approve` 阻塞在 `CompletableFuture` 上，HTTP 审批接口再解锁。
  - `WebCheck`：Web 适配层自检，覆盖 config、会话创建、SSE 事件和审批回传。
- **品牌图标**：`web/public/favicon.svg`（钴蓝圆角方块 + 骨白 P 形 Loop + 信号点），同时输出 32px favicon、180px Apple Touch Icon、192/512 PWA 图标与 `site.webmanifest`；侧栏品牌位和助手标签使用同一矢量组件 `web/src/components/Logo.tsx`。
- **前端**：`web/`
  - Vite + React 19 + TypeScript；构建输出到 `src/main/resources/web`。
  - 组件：`Sidebar`、`Topbar`、`MessageList`、`ToolCard`、`ApprovalCard`、`Composer`、`SignalPanel`、`OrbitDiagram`。
  - 主题：同一套 CSS 变量通过 `data-theme="light|dark"` 切换；浅色「月白光轨」为默认，深色由同一组件树复用。
  - 主题与审批档位会持久化到浏览器 / 服务端。

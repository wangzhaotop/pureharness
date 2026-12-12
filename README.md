# pureharness

[![CI](https://github.com/wangzhaotop/pureharness/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/wangzhaotop/pureharness/actions/workflows/ci.yml)

手搓的 OpenAI 兼容 LLM 客户端 + 最小 Agent Harness。

**不引用任何 LLM 官方 SDK**，从 `java.net.http.HttpClient` 开始写，把"一次对话"拆到字节级别看清。

```
73 个类 · 12737 行主代码 · 6520 行自检 · 零 LLM 依赖
```

13 个内置工具：查时间、四则运算、读文件、找文件、搜内容、写文件、精确替换、抓网页、跑只读命令、派子代理调研、维护计划清单，以及 `skills_list` / `skill_view` / `skill_read` 三个技能加载器。
另外支持 **MCP**：工作区放一个 `mcp.json`，就能把外部系统的工具/资源/提示词接进来（stdio + Streamable HTTP）。
写文件、跑命令、抓网页要你点头、会话落盘、超阈值自动压缩上下文、报文全程可见。
还带一个完整的 **Web 工作台**：项目空间、会话管理、技能面板、MCP 管理、计划清单、token 用量统计。

---

## 如果你正在学 Agent，这个项目是给你写的

市面上讲 Agent 的文章大多停在"调个 API、写个 while 循环"。真上手你就会发现，卡住你的从来不是那个循环，而是这些没人细说的地方：

- 模型明明调了工具，下一轮却报 `tool_call_id` 找不到
- 流式返回的 `tool_calls` 是碎的，拼错了就变成两个半截调用
- 上下文突然被压掉一半，模型开始"失忆"
- 加了个新工具，模型就是不用，或者用错参数

这些坑**光看文档看不明白**，因为报文被 SDK 藏起来了。这个项目把 SDK 那层剥掉，让你直接看到字节。

**为什么它适合入门**

| | |
|---|---|
| **没有魔法** | 不用 Spring、不用 LangChain4j、不用任何 Agent 框架。`AgentLoop` 核心就是一个 `while` 循环，整个类 200 行，从头到尾读得完 |
| **没有依赖地狱** | 主代码零第三方依赖，一个 `mvn compile` 就跑起来。Mock 模式不联网、不花钱也能看完整链路 |
| **每一层都能单独跑** | 21 个自检类、840+ 条断言，每个都对着一个具体问题。想搞懂 SSE 就只跑 `ChatStreamCheck`，不用启动整个应用 |
| **错误都踩过一遍** | 代码注释里写的是"为什么这么写"，不是"这里做了什么"。比如为什么 `arguments` 是字符串套 JSON、为什么压缩要找安全切点 |
| **能看到真实报文** | 启动加 `--trace`（或会话里输入 `/trace on`），请求和响应原样打到 stderr，对照代码看，比读十篇博客管用 |
| **不是玩具** | 有审批沙箱、路径穿越防护、SSRF 拦截、会话持久化、上下文压缩。这些是"能真用"和"demo"的分界线 |

**建议的读法**（大约一个周末）

1. 先跑 `mvn -q exec:java`，用 Mock 模式跟它聊两句，看看工具是怎么被调起来的
2. 读 `Message.java`，理解"对话"在网络上到底长什么样
3. 读 `OpenAiChatModel.java`，看一个 HTTP 请求怎么组出来、怎么拆开
4. 读 `SseStream.java`，搞懂流式为什么难
5. 读 `AgentLoop.java`，就四步，但每一步都有坑
6. 读 `Workspace.java`，理解为什么"给模型文件权限"是件危险的事

读完这六个文件，你对 Agent 的理解会超过大部分只会调 SDK 的人。

**如果你想动手改**

- 加一个工具：实现 `Tool` 接口，注册到 `ToolRegistry`，五分钟的事
- 换个模型：改 `application.properties` 里的 `base-url`，任何 OpenAI 兼容服务都行
- 加个技能：在 `skills/` 下建个目录写 `SKILL.md`，不用改代码
- 接外部系统：写个 `mcp.json`，MCP server 的工具自动变成 Agent 的工具

---

## 为什么要手搓

用官方 SDK 时你写的是：

```java
client.chat().completions().create(params);
```

它在网络上真正发出的是：

```json
{
  "model": "deepseek-chat",
  "messages": [{"role": "user", "content": "你好"}],
  "tools": [{"type": "function", "function": {"name": "get_time", "...": "..."}}]
}
```

SDK 把这层藏起来了。而 Agent 出问题，十次有九次是**消息序列拼错了**——`tool_call_id` 对不上、assistant 消息没带 `tool_calls`、tool 消息顺序乱了。

看不见报文，就只能猜。

这个项目把每一层都摊开，让你看到：

- 一条 `assistant` 消息序列化后到底有几个字段
- `arguments` 为什么是"字符串里套 JSON"
- 流式的 `tool_calls` 怎么按 `index` 拼回来
- 模型回复为什么"就是下一条历史消息"

---

## 项目结构

```
pureharness/
├── src/main/java/cn/codez/pureharness/
│   ├── Main.java                命令行 REPL
│   ├── llm/                     ← 手写的 LLM 客户端
│   │   ├── Message.java         四种角色的消息 + 报文双向映射
│   │   ├── ToolCall.java        工具调用（id / name / arguments）
│   │   ├── ChatResponse.java    一次调用的结果
│   │   ├── Usage.java           token 用量
│   │   ├── ChatModel.java       模型抽象，harness 只认它
│   │   ├── OpenAiChatModel.java 组报文 → POST → 拆响应
│   │   ├── SseStream.java       SSE 惰性读取器
│   │   ├── LlmException.java    统一异常
│   │   ├── MockChatModel.java   不联网的假模型
│   │   ├── RetryingChatModel.java 重试装饰器
│   │   ├── ModelConfig.java     配置层
│   │   ├── ModelCatalog.java    从网关 /v1/models 读上下文窗口
│   │   ├── Trace.java           报文观察开关
│   │   └── Wire.java            报文 Map 取值工具
│   ├── web/                     ← Web 适配层（HttpServer + SSE + 审批回传）
│   │   ├── WebMain.java         入口：mvn -Pweb
│   │   ├── WebServer.java       路由 / SSE / 静态资源
│   │   ├── ProjectContext.java  一个项目的 Workspace + MCP + Skills + 记忆
│   │   ├── SessionRuntime.java  会话运行时（循环 + 工具 + 压缩）
│   │   └── WebPrompts.java      system 提示拼装
│   ├── core/                    ← Agent 骨架
│       ├── AgentLoop.java       ★ 那个循环
│       ├── Tool.java            工具接口
│       ├── ToolRegistry.java    注册表 + 执行
│       ├── Schema.java          JSON Schema 构造器
│       ├── LoopListener.java    循环观察钩子
│       ├── Workspace.java       文件沙箱（防路径穿越）
│       ├── Args.java            工具参数取值
│       ├── TokenEstimator.java  粗估 token 数
│       ├── Compactor.java       上下文压缩（摘要 + 安全切点 + 截断兜底）
│       ├── Session.java         一个会话
│       ├── SessionStore.java    会话落盘（~/.pureharness/sessions/）
│       ├── Approver.java        人工审批接口
│       ├── ApprovalMode.java    三档：确认 / 自主 / 完全
│       ├── Risk.java            工具风险等级
│       ├── ContextReport.java   上下文拆解（六类资产 / 缓存 / 轮次）
│       ├── Project.java         一个项目 = 根目录 + 名字
│       ├── ProjectStore.java    项目表（~/.pureharness/projects.json）
│       ├── ProjectMemory.java   项目规则（AGENTS.md / AGENTS.local.md）
│       ├── TodoItem.java        计划清单里的一条
│       ├── skills/              ← Skills：渐进式披露
│       │   ├── Skill.java       一个技能（L1 元数据 + L2 正文）
│       │   ├── SkillRegistry.java 扫描、manifest、按需读正文/附件
│       │   ├── SkillListTool.java   skills_list
│       │   ├── SkillViewTool.java   skill_view（L2）
│       │   └── SkillReadTool.java   skill_read（L3）
│       └── tools/
│           ├── GetTimeTool.java      查时间
│           ├── CalculatorTool.java   四则运算
│           ├── FsReadTool.java       读文件（带行号、分段）
│           ├── FsGlobTool.java       按模式找文件
│           ├── FsGrepTool.java       正则搜内容
│           ├── FsWriteTool.java      写文件
│           ├── FsEditTool.java       精确替换（唯一匹配才动手）
│           ├── WebFetchTool.java     抓网页转正文（防 SSRF，限大小）
│           ├── RunCommandTool.java   跑只读命令（白名单 + 不走 shell）
│           ├── TodoTool.java         维护计划清单（整体替换，幂等）
│           ├── RetryingTool.java     只读网络工具的重试装饰器
│           └── SubAgentTool.java     派子代理（独立上下文，只读，不可递归）
│   └── mcp/                     ← MCP：把外部系统接进来
│       ├── McpClient.java        JSON-RPC 2.0 + 握手 + 超时 + 分页
│       ├── StdioTransport.java   本地子进程（stdout 走协议，stderr 抽干）
│       ├── HttpTransport.java    Streamable HTTP（POST / SSE / Session）
│       ├── OAuthTokenProvider.java OAuth：client_credentials / PKCE / refresh
│       ├── McpTool.java          MCP 工具 → 普通 Tool
│       ├── McpMetaTool.java      resources / prompts / lazy 元工具
│       ├── ModelSamplingHandler.java sampling：server 反向调模型
│       └── McpManager.java       配置、连接、注册、刷新、状态
├── src/test/java/               21 个自检，全部零依赖、不联网
├── web/                         Vite + React 19 前端工作台
├── docs/                        九篇教程 + Web UI 设计 + 路线图
├── skills/                      示例技能包（code-review / report）
├── mcp.json.example             MCP 配置模板
└── .github/workflows/ci.yml     push 自动跑完 21 个自检
```

---

## 快速开始

**零配置运行**（Mock 模式，不联网也能看到完整工具链路）

```bash
mvn -q clean compile
mvn -q exec:java
```

**接真实模型**

```bash
cp application.properties.example application.properties
# 改里面的 base-url / api-key / model
mvn -q exec:java
```

或者用环境变量：

```bash
export PUREHARNESS_BASE_URL=https://api.deepseek.com/v1
export PUREHARNESS_API_KEY=sk-xxxx
export PUREHARNESS_MODEL=deepseek-chat
mvn -q exec:java
```

任何 OpenAI 兼容服务都能接：DeepSeek、智谱、Qwen、Ollama、本地网关。

**调压缩参数**

```bash
# 历史超过多少估算 token 就压缩；不填时按模型窗口的 80% 自动计算
export PUREHARNESS_COMPACT_THRESHOLD=8000
# 压缩时保留最近几条原文，默认 6
export PUREHARNESS_COMPACT_KEEP=4
```

阈值调低就能快速看到压缩效果（终端会打 `⚠ 上下文压缩：10 条 → 7 条`），
但也更容易撞上抖动——所以 `shouldCompact` 里有个防抖条件。

---

## Web 工作台

前端在 `web/`，构建产物由 Maven 打进 jar 的 `resources/web`；后端是 JDK 自带 `HttpServer` + SSE，不引入 Spring。

```bash
cd web
npm install
npm run build
cd ..
mvn -q -Pweb compile exec:java
# 打开 http://localhost:7860
```

端口可用 `PUREHARNESS_WEB_PORT=8080` 或 `-Dpureharness.web.port=8080` 改。
页面左下角可以切换深色 / 浅色；审批档位在输入台左侧点击选择。
输入台里的圆环显示上下文用量，点开可以调自动压缩阈值、立即压缩。
品牌图标（favicon / Apple Touch / PWA）在 `web/public/`，源文件是 `favicon.svg`。

右侧信号面板默认收起，点顶栏右上角的脉冲图标展开；它有两个 token 数字，**别搞混**：

| | 含义 | 来源 |
|---|---|---|
| 上下文估算 | 当前历史多大 | `TokenEstimator` 按字符硬估，误差 ±20% |
| 本次运行 | 这一轮真花了多少 | 服务端返回的 `usage`，精确 |

实测差得挺多——一次「现在几点了」：

```
上下文估算 220
本次运行   2879  （输入 2794 / 输出 85）
```

**差的那 2500 多 token 全是工具定义。** 十几个工具的 schema 每轮都随请求发一遍，
这才是 prompt 的大头。所以"精简工具描述"比"压缩历史"见效更快。

---

## MCP 接入

工作区放一个 `mcp.json`（模板见 `mcp.json.example`），启动时会自动连接：

```json
{
  "mcpServers": {
    "filesystem": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-filesystem", "/Users/you/Documents"],
      "risk": "medium"
    },
    "remote": {
      "url": "https://example.com/mcp",
      "headers": {"Authorization": "Bearer ${MCP_TOKEN}"}
    }
  }
}
```

- 有 `command` 走 **stdio**（本地子进程），有 `url` 走 **Streamable HTTP**
- MCP 工具自动桥接成 `mcp__<server>__<tool>`，和本地工具一样进 `ToolRegistry`
- Resources / Prompts 会额外暴露成 `list_resources` / `read_resource` / `list_prompts` / `get_prompt` 元工具
- **OAuth**：支持 `client_credentials`、`authorization_code + PKCE`、`refresh_token`，401 自动重试；token 缓存在 `~/.pureharness/mcp-oauth.json`（600）
- **sampling**：`"sampling": true` 时 server 可以反向请求模型；默认关闭
- **lazy 工具加载**：`"toolLoading": "lazy"` 只暴露 `list_tools / describe_tool / call_tool`，适合工具很多的大 server
- **子代理**：`extraTools(mcp::tools)` 把 MCP 工具注入子代理；只读模式不注入
- `risk` 默认 `medium`，确认模式下会走审批；`enabled: false` 可临时禁用
- `/mcp` 看 CLI 状态，Web 右侧信号面板底部看服务器 / 工具数量

详细协议与实现见 [08 · MCP 接入](docs/08-mcp.md)。

---

## Skills

工作区放 `skills/<name>/SKILL.md`（示例见 `skills/code-review/`），启动时只加载 L1 元数据：

- **L1**：`name + description + triggers` 进 system prompt，约 20-50 token/技能
- **L2**：`SKILL.md` 正文由模型调 `skill_view` 按需加载
- **L3**：`references/`、`scripts/` 由 `skill_read` 再按需读取

```yaml
---
name: code-review
description: 审查代码变更，按严重程度给出问题清单。用户说 review、评审时使用。
triggers: [review, 评审, 检查设计]
---
```

`skill_view` 只返回正文 + 附件清单；正文说“读 references/checklist.md”时，模型才调 `skill_read`。路径锁在技能目录内，不能读 `../../.ssh/id_rsa`。

**技能和 MCP 都分两层：全局 + 项目**

| 层 | 技能目录 | MCP 配置 | 作用域 |
|---|---|---|---|
| 全局 | `~/.pureharness/skills/` | `~/.pureharness/mcp.json` | 所有项目共享 |
| 项目 | `<project>/skills/` | `<project>/mcp.json` | 只在这个项目生效 |

先扫全局、再扫项目，**同名以项目为准**。所以一条通用技能写一次就够所有项目用；
某个项目想改规则，放个同名技能就能覆盖，不用改名。

CLI `/skills` 查看清单，详细原理见 [09 · Skills](docs/09-skills.md)。

---

## 项目空间

侧边栏是 Codex 式的项目树：项目分组、会话嵌在项目下面，最后还有一个「对话」区放不属于任何项目的会话。

```
项目                      3
▾ 📁 chatbi-agent        3
    拉取项目进度          4h
    熟悉项目并梳理待办     6d
▾ 📁 pureharness         2
    项目中工具调用多模式    17m
💬 对话                   ＋
    随便聊聊               刚刚
────────────────────────
＋ 添加项目            3 / 9
```

每个项目有自己的根目录，`Workspace` 拿它当沙箱边界，`skills/`、`mcp.json`、
`AGENTS.md` 都从它派生。切项目 = 换一套工作区，会话列表也跟着换。

项目表存在 `~/.pureharness/projects.json`，一个文件同时记 `activeProjectId` 和项目列表，
避免两个文件不同步。会话只在自己那个项目的列表里出现，`GET /api/sessions` 按项目过滤。

**项目规则 `AGENTS.md`**

项目根目录放 `AGENTS.md`（或 `AGENTS.local.md`，后者优先且应该进 `.gitignore`），
内容会追加到 system prompt。写"用什么包管理器""测试怎么跑""哪些目录别碰"这类每个会话都要用的规矩。

- 限 32KB，超了截断——它每轮都进 prompt，不截断会被一个大文件搞贵
- 每次发消息前重读，改完不用重启

**计划清单**

模型可以自己调 `todo` 工具维护任务清单，状态是 `pending / in_progress / done`。
右侧信号面板显示进度条和分组，跑任务时能直接看到走到哪一步了。

---

## 上下文拆解

`/context` 按五类资产 + 剩余空间拆当前请求的 token：

- 系统提示词（基础提示，摘要单列）
- 工具 schema
- 技能（L1 + `skill_view`/`skill_read` 加载的正文/附件）
- 工具结果
- 会话内容（user + assistant + tool_calls 参数）
- 剩余空间 = `contextWindow - used`

Web 右侧信号面板用圆环显示上下文占比，并可直接调整自动压缩阈值；完整的六类拆解仍可通过 `ContextReport` / CLI `/context` 查看。
窗口容量不填时自动从网关 `/v1/models` 的 `context_length` 读取，查不到才用
128000；也可以用 `pureharness.context-window` 显式指定。它和 `compact-threshold`
是两回事：前者是模型能力，后者是主动压缩的位置（默认取窗口的 80%）。

详细架构和时序图见 [10 · 上下文拆解](docs/10-context.md)。

---

## 命令

输入 `/` 开头当命令，不当成对话内容。会话自动落盘到 `~/.pureharness/sessions/`，重启接着聊。

| 命令 | 作用 |
|---|---|
| `/new` | 新建会话 |
| `/history` | 当前会话 id、消息条数、估算 token |
| `/compact` | 手动触发压缩（演示用） |
| `/sessions` | 列出所有会话 |
| `/use <id>` | 切换到指定会话 |
| `/mode` | 查看或切换审批档位（confirm / auto / full） |
| `/mcp` | 查看 MCP server / 工具状态 |
| `/skills` | 查看已加载的技能（L1 清单） |
| `/context` | 查看上下文 token 拆解 |
| `/trace on\|off` | 开关报文观察 |
| `/help` | 列出命令 |
| `exit` / `quit` | 退出 |

**看报文**

```bash
mvn -q exec:java -Dexec.args="--trace"
```

每次请求/响应都会打到 stderr，业务输出走 stdout，可以分开重定向。

---

## 跑起来什么样

```
你 > 现在几点了？顺便算一下 365*24*3600 等于多少
AI > The user asks for current time and a calculation. Both independent, call in parallel.
  ⚙ 调用 get_time {}
  ↩ 2026-12-10 23:54:17 星期四 (Asia/Shanghai)

  ⚙ 调用 calculator {"expression": "365*24*3600"}
  ↩ 31536000

现在是 2026年12月10日 23:54:17（星期四，Asia/Shanghai 时区）。
365 × 24 × 3600 = 31,536,000（也就是一年按 365 天计算的秒数）。
```

第一行灰色的是模型的**思考过程**（推理模型）。它自己判断出"两个任务独立，可以并行"，一次要了两个工具。

**让它读自己的源码：**

```
你 > 统计一下这个项目 llm 包有几个 java 类、总共多少行代码
AI > 我需要先找到所有 Java 文件，然后统计行数...
  ⚙ 调用 run_command {"command": "find src/main/java/cn/codez/pureharness/llm -name '*.java' -exec wc -l {} +"}
  ↩ 151 src/main/java/cn/codez/pureharness/llm/MockChatModel.java
    119 src/main/java/cn/codez/pureharness/llm/ModelConfig.java
    ...（省略）
  ⚙ 调用 calculator {"expression": "61+103+68+120+151+119+343+123+118+49+84+33+45"}
  ↩ 1417

`cn.codez.pureharness.llm` 包统计如下：

| 范围 | Java 类数 | 行数 |
|---|---|---|
| 主代码 | 13 | 1417 |
| 测试代码 | 5 | 639 |
| 合计 | 18 | 2056 |
```

它自己决定先 `find` 再 `wc` 再 `calculator` 求和——三个工具串起来，没人告诉它顺序。

---

## 核心：AgentLoop 只有四步

```java
for (int round = 1; round <= maxRounds; round++) {
    // 1. 调模型（每轮都要带 tools）
    ChatResponse response = model.chatStream(history, tools.schemas(), onDelta, onReasoning);

    // 2. 模型的回复就是下一条历史消息
    history.add(response.message());

    // 3. 不要工具 = 说完了
    if (!response.wantsTools()) return response.content();

    // 4. 要工具就逐个执行、逐个回填
    for (ToolCall call : response.toolCalls()) {
        history.add(Message.tool(call.id(), tools.execute(call.name(), call.arguments())));
    }
}
```

Anthropic 在《Building effective agents》里说：表现最好的 Agent 实现，没有一个用复杂框架，它们都是 **LLM 在循环里根据环境反馈调用工具**。

这就是那句话的代码。

---

## 手搓路线（六步）

| # | 写什么 | 写完你就能 |
|---|---|---|
| 1 | `Message` / `ToolCall` | 把一条对话翻译成报文，再翻译回来 |
| 2 | `ChatResponse` / `Usage` | 拆开模型的回复，包括 `choices[0]` 这个坑 |
| 3 | `ChatModel` / `OpenAiChatModel` | 真的发出一个 HTTP 请求 |
| 4 | `SseStream` / `chatStream` | 逐字打印，并把碎片的 `tool_calls` 拼回来 |
| 5 | `Tool` / `ToolRegistry` / `Workspace` | 让模型能操作真实世界，同时不把机器交出去 |
| 6 | `AgentLoop` | 它自己决定调什么工具，转多少轮 |

---

## 自检

全部零依赖、不联网、不花钱：

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
CP="target/classes:target/test-classes:$(cat target/cp.txt)"

java -cp "$CP" cn.codez.pureharness.llm.MessageCheck        # 报文往返
java -cp "$CP" cn.codez.pureharness.llm.ChatResponseCheck   # 响应解析
java -cp "$CP" cn.codez.pureharness.llm.ChatModelCheck      # HTTP 200/401
java -cp "$CP" cn.codez.pureharness.llm.ChatStreamCheck     # SSE / 分片 / 推理通道
java -cp "$CP" cn.codez.pureharness.llm.MockRetryCheck      # Mock / 重试 / 配置
java -cp "$CP" cn.codez.pureharness.core.AgentLoopCheck     # 循环 / 并行工具 / 死循环保护
java -cp "$CP" cn.codez.pureharness.core.ToolSchemaCheck    # 工具定义字节稳定性
java -cp "$CP" cn.codez.pureharness.core.ToolsCheck         # 沙箱越界 / 命令白名单 / shell 注入
java -cp "$CP" cn.codez.pureharness.core.WebFetchCheck      # HTML 转正文 / 重定向 / 截断 / SSRF
java -cp "$CP" cn.codez.pureharness.core.skills.SkillsCheck # Skills：渐进式披露 / 路径沙箱
java -cp "$CP" cn.codez.pureharness.core.ContextCheck       # 上下文拆解：六类资产 / 缓存 / 轮次
java -cp "$CP" cn.codez.pureharness.mcp.McpCheck            # MCP：stdio / HTTP / 资源 / 通知
java -cp "$CP" cn.codez.pureharness.core.CompactorCheck     # token 估算 / 安全切点 / 防抖 / 截断兜底
java -cp "$CP" cn.codez.pureharness.core.SessionCheck       # 会话落盘往返 / 排序 / 连续失败截断
java -cp "$CP" cn.codez.pureharness.core.SubAgentCheck      # 上下文隔离 / 写权限 / 不可递归
java -cp "$CP" cn.codez.pureharness.core.ApprovalCheck      # 审批 / 拒绝 / ALWAYS / 子代理 / 三档模式
java -cp "$CP" cn.codez.pureharness.core.ToolRetryCheck     # 工具级重试：超时 / 429 / 5xx / 不重试写操作
java -cp "$CP" cn.codez.pureharness.core.ProjectCheck       # 项目：建 / 切 / 持久化 / 会话隔离
java -cp "$CP" cn.codez.pureharness.core.Phase34Check       # 技能热加载 / MCP 重连 / 记忆 / TODO / 用量
java -cp "$CP" cn.codez.pureharness.core.skills.SharedConfigCheck # 全局 + 项目两层：共享 / 覆盖 / 隔离
java -cp "$CP" cn.codez.pureharness.web.WebCheck           # Web：配置 / 会话 / SSE / 审批回传 / 项目树
```

21 个自检，840+ 条断言。CI 里每次 push 都会跑一遍。

---

## 教程

`docs/` 下有十篇，从"一条消息长什么样"一路讲到"那个循环"、MCP、Skills 和上下文拆解：

| 篇 | 讲什么 |
|---|---|
| [01 消息](docs/01-message.md) | 四种 role、四种报文的完整对照、`arguments` 字符串套 JSON |
| [02 响应](docs/02-response.md) | `choices[0]` 那个坑、`finish_reason`、token 用量 |
| [03 HTTP](docs/03-http.md) | 组报文 → POST → 拆响应，以及两个异常处理细节 |
| [04 流式](docs/04-stream.md) | SSE 三规则、预读一条、`tool_calls` 分片聚合 |
| [05 工具](docs/05-tools.md) | 沙箱、白名单、为什么白名单挡不住 shell 注入 |
| [06 循环](docs/06-loop.md) | 那四步、压缩、以及压缩失败时该怎么办 |
| [07 Web UI](docs/07-web-ui-design.md) | 「黑曜石仪表台」视觉规范：布局、组件状态、动效与最小实现顺序 |
| [08 MCP](docs/08-mcp.md) | JSON-RPC、stdio / HTTP、工具桥接、资源与提示词、安全边界 |
| [09 Skills](docs/09-skills.md) | 渐进式披露：L1 元数据、L2 正文、L3 附件，以及路径沙箱 |
| [10 上下文拆解](docs/10-context.md) | 六类资产、按轮次/工具拆分、缓存命中与剩余容量 |

---

## 几个关键设计决定

**工具失败不抛异常，返回字符串**

```java
if (tool == null) {
    return "错误：不存在名为 " + name + " 的工具。可用工具：" + get_time + ", calculator";
}
```

这段字符串会作为 `role: "tool"` 消息回填给模型，模型看到之后会**自己改**——换个工具名、修参数、或者老实说做不到。

**如果你在这里抛异常，循环就断了，模型连纠正的机会都没有。**

**每轮都要重发 tools**

`tools` 是请求体顶层字段，不是 `messages` 里的一条。HTTP 无状态，服务端不记得上一轮给了什么。

省钱的正确方式不是"少发"，而是：精简 description、按场景收窄工具集、靠 prompt caching（固定前缀按 1/10 计费）。

**工具顺序必须稳定**

`ToolRegistry` 用 `LinkedHashMap`，`schemas()` 构建一次后缓存。因为缓存是**前缀精确匹配**——顺序一乱，缓存全废。

**流式一旦吐过字就不重试**

用户屏幕上已经有"北京今天"，重试会再从头说一遍。

**压缩只动 messages，不碰 tools**

`tools` 是请求体顶层字段，跟 `history` 是两个独立的东西。压缩改的是 `history`，
`tools` 每轮照发——它压根不在历史里，谈不上"重新加回去"。

**压缩会破缓存**

改写历史前缀 = 已缓存的部分全丢。所以阈值要设高（窗口的 70-75%），攒久一点压一次。

**切点不能落在 tool 消息上**

```
原始：... [assistant(tool_calls)] [tool] [assistant] [user]
                            ↑ 从这里切
结果：[system(摘要)] [tool] ...   ← 400！
```

`tool` 消息前面必须有对应的 `assistant(tool_calls)`。所以切点落在 `tool` 上时要往前回退：

```java
int cut = history.size() - keepRecent;
while (cut > 0 && "tool".equals(history.get(cut).role())) {
    cut--;
}
```

**摘要写进 system，不新开角色**

插一条 `user` 或 `assistant` 都可能和相邻消息连号，有的网关会拒。拼进 system 最安全——
它永远是第一条，语义上也对（本来就是背景信息）。

**压缩失败必须放弃，不能降级**

摘要本身是一次模型调用，会 429、会超时、会返回空。

第一版我写的是"失败就塞一句『摘要生成失败』进去"——**这是错的**。历史是没崩，
但中间那段消息被替换掉了，等于**把内容丢了还假装成功**。

正确做法：抛出 `CompactionException`，调用方保持原历史不动，下轮再试。

```java
try {
    List<Message> compacted = compactor.compact(history);
    history.clear();          // ← 先算出来，成功了才动
    history.addAll(compacted);
} catch (Compactor.CompactionException e) {
    listener.onCompactFailed(e.getMessage());   // history 一个字都没动
}
```

**顺序很重要**：先 `compact()` 再 `clear()`。反过来一旦失败，历史就全没了。

**危险工具要你点头**

沙箱、白名单、危险参数黑名单都是"事先设计"。但模型会犯错、会判断失误。真正可靠的那道闸是**执行前问一句**。

```
  ⚠ 模型想执行 run_command：
      command = ls
      [y] 批准  [n] 拒绝  [a] 本次会话都批准 run_command >
```

工具声明风险等级（`LOW` / `MEDIUM` / `HIGH`），三档模式决定哪些等级会打扰你：

```
档位              读  命令  写
变更前确认          放   问     问      ← 默认
自主模式            放   放     问
完全访问            放   放     放
```

用 `/mode confirm|auto|full` 切换。读文件不烦你——每次都问，最后你会条件反射按 y，
审批就形同虚设。

拒绝不抛异常，回一段话：

```
用户拒绝了 run_command 的执行。不要重试同样的操作——换个方案，或者直接告诉用户你需要什么。
```

那句"不要重试"是必须的，不写的话模型会原地重试。**拒绝也是环境反馈。**

`ALWAYS` 只记在内存里，进程结束就忘。别把"我信任它"持久化成配置文件。

**子代理同样过闸**——不挂审批器的话，"派个子代理去改代码"就成了绕过审批的后门。

**子代理：事前隔离，不是事后补救**

压缩解决的是"上下文已经脏了"，子代理解决的是"根本别让它脏"。

```
主 Agent（干净）
   └── 派生 子 Agent（独立 history，读 20 个文件）
          └── 只返回一句结论
```

主上下文里只多一条 `tool` 消息，带着结论和一行开销统计：

```
llm 包下共 13 个 .java 文件，最长的是 OpenAiChatModel（343 行）
（子代理用了 10 条消息，约 1262 token，这些细节不会进入你的上下文）
```

两条硬约束：**不能递归**（工具集里没有 `task` 自己）、**每次调用都是全新 history**。

写权限可配：默认给（子代理能重构、能改多个文件），`readOnly(true)` 可收紧。
它的每次工具调用都打在屏幕上，缩进两层，你全程看得见。

还有个副作用：`prompt` 必须自包含，因为子代理看不到主对话。这个要求写在工具描述里，
另外给了一个可选的 `context` 参数用来传背景。

**压缩要防抖**

压完还是超阈值 → 下一轮又压 → 每轮都破一次缓存，比不压还贵。
所以除了"超阈值"，还要检查**保留段本身没有快把阈值占满**：

```java
int tailTokens = estimate(history.subList(size - keepRecent, size));
return tailTokens < maxTokens * 0.7;
```

**文件操作关在沙箱里**

`Workspace.resolve()` 把路径 `normalize()` 之后检查它还在不在根目录下面：

```
/Users/me/project  +  ../../../etc/passwd
  → normalize → /Users/etc/passwd
  → startsWith(/Users/me/project) 为 false → 拒绝
```

不拦的话，模型一句 `../../.ssh/id_rsa` 就把你的私钥读走了。

**命令不走 shell**

`RunCommandTool` 把命令手动切成 token 数组，交给 `ProcessBuilder` 直接执行，中间没有 `/bin/sh`。

如果走 shell，`ls; rm -rf ~` 里第一个 token 是合法的 `ls`，白名单能过，然后 shell 会把后面那句也执行了。

**白名单挡不住 shell 注入——唯一可靠的办法是不给它 shell。**

代价是 `|` `>` `&&` 都不工作。想要管道，就多调几次工具。

**命令白名单只放只读**

`ls` `find` `wc` `grep` `git status` 放行，`rm` `mv` `curl` `git push` 一律拒绝。改文件有专门的 `fs_write`，不需要模型自己拼命令。

---

## License

MIT

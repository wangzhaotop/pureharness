# 08 · MCP：把外部系统接进来

MCP（Model Context Protocol）不是“统一模型接入层”——那是 OpenAI 的 `/chat/completions`。
MCP 统一的是另一层：**模型怎么发现和调用外部能力**。

一句话：**OpenAI API 是模型的 USB 口，MCP 是工具的 USB-C。**

## 为什么需要它

本地工具（`fs_read`、`fs_edit`）是 harness 自己的手，写死在 `ToolRegistry` 里没问题。
但外部系统不一样：

- GitHub、Jira、Postgres、公司内部服务各自有 SDK、认证和参数格式，每个 AI 应用都写一遍就是 M×N 份胶水
- 它们是 Python / Node / Go 写的，不能为了接一个工具把 Java 进程变成多语言大杂烩
- 跑无头浏览器的工具会吃内存、会崩，不该和 Agent 主进程同生共死

MCP 让外部系统自己实现一个 Server，任何 Host 都能接——M×N 变 M+N。

## 协议最小知识

```
模型 ──tool_call(name, args)──► Host(pureharness) ──MCP tools/call──► MCP Server ──► 外部系统
        OpenAI function calling         │
                                        ├─ 本地工具：直接执行
                                        └─ MCP 工具：JSON-RPC 转发
```

- **数据层**：JSON-RPC 2.0（request / response / notification）
- **传输层**：`stdio`（本地子进程，一行一个 JSON）或 `Streamable HTTP`（远程 POST + SSE）
- **生命周期**：`initialize` 协商版本与能力 → `notifications/initialized` → `tools/list` → `tools/call`
- **三大原语**：Tools（可执行函数）、Resources（可读数据）、Prompts（提示词模板）

MCP 工具的 `inputSchema` 本身就是 JSON Schema，可以直接作为 OpenAI function 的
`parameters`——这是它能无缝接进 `ToolRegistry` 的原因。

## pureharness 里的结构

```
src/main/java/cn/codez/pureharness/mcp/
├── McpClient.java        JSON-RPC 2.0：握手、请求超时、分页、通知
├── McpTransport.java     传输层接口
├── StdioTransport.java   本地子进程（stdout 走协议，stderr 抽干）
├── HttpTransport.java    Streamable HTTP：POST / SSE / Mcp-Session-Id / DELETE
├── McpTool.java          Tool 适配器：一个 MCP 工具 = 一个普通 Tool
├── McpMetaTool.java      resources / prompts / lazy 模式的元工具
├── McpNames.java         mcp__<server>__<tool> 命名空间
├── McpServerConfig.java  单个 server 的配置
├── OAuthConfig.java      OAuth 配置
├── OAuthTokenProvider.java  client_credentials / PKCE / refresh
├── McpSamplingHandler.java  sampling 回调接口
├── ModelSamplingHandler.java 用宿主 ChatModel 响应 sampling
└── McpManager.java       读配置、连接、注册、刷新、状态
```

核心设计：**`McpTool implements Tool`，`ToolRegistry` 和 `AgentLoop` 一行都不用改。**
模型看到的只是一个普通工具，完全不知道背后是 MCP。

## 配置

工作区放一个 `mcp.json`（可以直接抄 Claude Desktop 的 `mcpServers` 格式）：

```json
{
  "mcpServers": {
    "filesystem": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-filesystem", "/Users/you/Documents"],
      "env": {},
      "risk": "medium"
    },
    "remote": {
      "url": "https://example.com/mcp",
      "headers": {"Authorization": "Bearer ${MCP_TOKEN}"}
    },
    "remote-oauth": {
      "url": "https://mcp.example.com/mcp",
      "oauth": {
        "grant": "client_credentials",
        "tokenUrl": "https://auth.example.com/oauth/token",
        "clientId": "pureharness",
        "clientSecret": "${MCP_CLIENT_SECRET}",
        "scopes": ["mcp.read"]
      }
    }
  }
}
```

- 有 `url` 走 HTTP，有 `command` 走 stdio
- `env` / `headers` 支持 `${VAR}` 展开，密钥不用写死在文件里
- `risk` 可选 `low / medium / high`，默认 `medium`——MCP 工具默认要审批
- `enabled: false` 可以临时禁用
- `sampling: true` 允许 server 反向请求模型（默认关闭）
- `toolLoading: "lazy"` 工具太多时只暴露 `list_tools / describe_tool / call_tool`
- `oauth` 支持 `client_credentials` 和 `authorization_code`（PKCE + 本地回调）

仓库里的 `mcp.json.example` 是模板，包含 OAuth / sampling / lazy 的示例。

## 三个关键实现点

**1. 命名空间**

所有 MCP 工具都叫 `mcp__<server>__<tool>`。不同 server 都有 `search` 也不会撞，
日志里一眼能看出是外部工具。超过 OpenAI 的 64 字符上限就用短哈希兜底。

**2. 通知不能同步处理**

`notifications/tools/list_changed` 是在 stdio 读线程里回调的。如果处理器里直接
再发一个 `tools/list` 并同步等响应，读线程会等一个自己永远读不到的回包——死锁。
所以 `McpClient` 把通知处理器放到独立 daemon 线程里跑。

**3. 工具列表 = prompt 前缀**

MCP 工具的 name / description / schema 都会进每次请求的 `tools` 数组。
接几个 server、几百个工具会稀释注意力、砸掉 prompt cache。`McpManager` 支持
`tools/list_changed` 刷新，但长对话中途刷新会让缓存失效——生产环境应该在新会话
或手动重连时刷新，不要频繁热更新。

## OAuth

HTTP server 支持三种拿 token 的方式：

- **client_credentials**：机器对机器，直接 POST token 端点
- **authorization_code + PKCE**：起本地回调服务，浏览器授权后拿 code 换 token
- **refresh_token**：过期自动刷新

```json
"oauth": {
  "grant": "authorization_code",
  "authorizationUrl": "https://auth.example.com/oauth/authorize",
  "tokenUrl": "https://auth.example.com/oauth/token",
  "clientId": "pureharness",
  "scopes": ["mcp.read"],
  "redirectUri": "http://127.0.0.1:8765/callback"
}
```

`HttpTransport` 每次请求前向 `OAuthTokenProvider` 要 token；收到 401 会
`invalidate()` 后重试一次。token 默认缓存到 `~/.pureharness/mcp-oauth.json`
（权限 600），`cacheTokens: false` 可关闭。

**没做**：动态客户端注册（DCR）、protected-resource-metadata 自动发现、设备码流程。
需要这些的 server，先在配置里显式给好端点和 clientId。

CI 里的 `McpCheck` 自动测的是 `client_credentials`；`authorization_code` 需要真实浏览器
和本地回调端口，没进自动自检，改动这块时建议手动拿一个测试 server 走一遍。

## Sampling

MCP server 可以反过来请求 Host 跑一次模型：

```json
{"method":"sampling/createMessage","params":{
  "messages":[{"role":"user","content":{"type":"text","text":"总结一下"}}],
  "maxTokens":256
}}
```

`McpClient` 收到后交给 `ModelSamplingHandler`，把 MCP messages 转成
pureharness 的 `Message`，用宿主当前的 `ChatModel` 跑一次纯文本补全，再把
`{role:"assistant", content:{type:"text", ...}}` 回给 server。

**默认关闭**。必须在 server 配置里写 `"sampling": true`，否则返回
method not found。原因是 sampling 会让外部 server 花用户的 token，
而且可以把任意 prompt 塞进你的模型——只对可信 server 开。

## 按需加载（lazy tool loading）

工具多到几十上百个时，所有 schema 都塞进 `tools` 数组会撑爆上下文、砸掉
prompt cache。配置 `"toolLoading": "lazy"` 后，不再直接注册每个工具，只暴露三个：

- `mcp__<server>__list_tools`：名称 + 一句话描述
- `mcp__<server>__describe_tool`：按需拿完整 `inputSchema`
- `mcp__<server>__call_tool`：按名称和参数调用

模型先筛选、再看 schema、最后调用。这是“按需读取定义”，不是任意代码执行——
纯 Java 项目没有安全的 JS 沙箱，所以没做官方那种 code execution。

## 子代理

`SubAgentTool.extraTools(mcp::tools)` 会把 MCP 工具注入子代理的工具集。
只读模式不注入——MCP 工具的风险未知，不能绕过只读约束。

用 `Supplier` 而不是快照：子代理每次任务都重建工具集，`tools/list_changed`
刷新后下一次任务就能拿到新工具。

## Resources / Prompts

除了 Tools，MCP server 还可能暴露 Resources 和 Prompts。模型只会调工具，
所以 `McpManager` 给每个支持的 server 额外挂四个元工具：

- `mcp__<server>__list_resources` / `read_resource`
- `mcp__<server>__list_prompts` / `get_prompt`

这样不用给模型加新协议，`ToolRegistry` 仍然是唯一入口。

## 安全边界

- **MCP Server 是任意本地进程**：它拿的是你的用户权限，能读能写能联网。只接可信 server，绝不能让模型自己传 `command`
- **stdio 不走 shell**：`ProcessBuilder(command, args...)` 直接执行，不经过 `/bin/sh`
- **工具返回是不可信外部文本**：可能包含 prompt injection，把它当数据，不当指令
- **OAuth token 是密钥**：缓存文件权限 600，`status()` 不会回传 token / secret
- **sampling 会花你的 token**：默认关闭，只对可信 server 开

## 自检

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
CP="target/classes:target/test-classes:$(cat target/cp.txt)"
java -cp "$CP" cn.codez.pureharness.mcp.McpCheck
```

`McpCheck` 用本地假 server 覆盖 40 条断言：stdio 握手、tools/list 分页、
tools/call、resources/prompts、`tools/list_changed`、sampling 反向调用、
lazy 工具加载、子代理注入、Streamable HTTP + SSE、OAuth client_credentials、
配置缺失和坏 server 容错。不联网、不需要 API key。

## 还没做

- OAuth 的动态客户端注册（DCR）、设备码流程、protected-resource-metadata 自动发现
- 真正的 code execution 沙箱（本项目的 lazy 模式只做“按需读定义”）
- Desktop Extensions（.mcpb）安装分发

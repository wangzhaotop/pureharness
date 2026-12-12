# pureharness 教程：从一条消息到一个 Agent

这套文档配套 `src/main/java/cn/codez/pureharness` 的代码，九篇，顺序就是你自己动手写的顺序。每一篇都对应仓库里的一个自检类——读完就能跑，跑完就知道自己写对没写对。

前提：JDK 17、Maven。全部自检零依赖、不联网、不花钱。

| # | 篇目 | 一句话 |
|---|---|---|
| 1 | [01 · 一条消息长什么样](01-message.md) | 四种 role、四种报文的完整 JSON 对照，以及 `arguments` 为什么是"字符串里套 JSON" |
| 2 | [02 · 拆开模型的回复](02-response.md) | `choices` 为什么要取 `[0]`、`usage` 为什么决定你的上下文预算、`finish_reason` 的四种取值 |
| 3 | [03 · 第一次真的发出请求](03-http.md) | 组报文 → POST → 拆响应三步，baseUrl 拼接、2xx 家族判断、中断标记必须恢复 |
| 4 | [04 · SSE 流式](04-stream.md) | `data:` / 空行 / `[DONE]` 的格式，为什么迭代器要预读一条，`tool_calls` 分片怎么按 index 拼回来 |
| 5 | [05 · 让模型操作真实世界](05-tools.md) | `Tool` 四件套、Schema 构造器、工具失败为什么不能抛异常、沙箱与两道命令闸门 |
| 6 | [06 · 那个循环](06-loop.md) | `AgentLoop` 四步逐行讲，以及上下文压缩的五个必须踩对的点 |
| 7 | [08 · MCP 接入](08-mcp.md) | JSON-RPC、stdio / Streamable HTTP、工具桥接、资源与提示词 |
| 8 | [09 · Skills](09-skills.md) | 渐进式披露：L1 元数据、L2 正文、L3 附件 |
| 9 | [10 · 上下文拆解](10-context.md) | 六类资产、按轮次/工具拆分、缓存与剩余容量 |

另附：[07 · Web UI 视觉设计](07-web-ui-design.md) —— 面向 Web 适配层的「黑曜石仪表台」设计规范，含组件结构、状态、动效与最小实现顺序。

## 建议的读法

**第一次读**：按顺序。1、2 是纯内存的 Map 进出，3、4 开始碰网络，5、6 才出现 Agent。跳过前面直接看 6 会很痛苦——那个循环之所以只有四行，是因为前面五篇把复杂度都消化掉了。

**只想 debug 一个 400**：直接看 1 和 5。Agent 出问题，十次有九次是消息序列拼错了——`tool_call_id` 对不上、assistant 消息没带 `tool_calls`、tool 消息顺序乱了。

**想知道怎么省钱**：2 的 `Usage` 一节、5 的 prompt cache 一节、6 的压缩一节，三处连起来看。

## 跑自检

编译一次，之后每条命令只换类名：

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
```

然后：

```bash
CP="target/classes:target/test-classes:$(cat target/cp.txt)"

java -cp "$CP" cn.codez.pureharness.llm.MessageCheck        # 第 1 篇：报文往返
java -cp "$CP" cn.codez.pureharness.llm.ChatResponseCheck   # 第 2 篇：响应解析
java -cp "$CP" cn.codez.pureharness.llm.ChatModelCheck      # 第 3 篇：HTTP 200/401（本地假服务端）
java -cp "$CP" cn.codez.pureharness.llm.ChatStreamCheck     # 第 4 篇：SSE / 分片 / 推理通道（本地假服务端）
java -cp "$CP" cn.codez.pureharness.core.ToolsCheck         # 第 5 篇：沙箱越界 / 命令白名单 / shell 注入
java -cp "$CP" cn.codez.pureharness.core.AgentLoopCheck     # 第 6 篇：循环 / 并行工具 / 死循环保护
java -cp "$CP" cn.codez.pureharness.core.CompactorCheck     # 第 6 篇：token 估算 / 安全切点 / 防抖
```

另外六个不在九篇主线里，但值得跑：

```bash
java -cp "$CP" cn.codez.pureharness.llm.MockRetryCheck      # Mock 剧本 / 重试 / 配置优先级
java -cp "$CP" cn.codez.pureharness.core.ToolSchemaCheck    # 工具定义的字节稳定性（prompt cache 前提）
java -cp "$CP" cn.codez.pureharness.core.WebFetchCheck      # HTML 转正文 / 重定向 / 截断 / SSRF
java -cp "$CP" cn.codez.pureharness.core.skills.SkillsCheck # Skills：渐进式披露 / 路径沙箱
java -cp "$CP" cn.codez.pureharness.core.ContextCheck       # 上下文拆解：六类资产 / 缓存 / 轮次
java -cp "$CP" cn.codez.pureharness.mcp.McpCheck            # MCP：stdio / HTTP / 资源 / 通知
```

## 想看真报文

代码里有个全局开关：

```java
Trace.enable(true);
```

或者跑 CLI 时加参数：

```bash
mvn -q compile exec:java -Dexec.args="--trace"
```

每次请求/响应都会打到 **stderr**，业务输出走 stdout，两个流可以分开重定向：

```bash
mvn -q compile exec:java -Dexec.args="--trace" 2>wire.log
```

这是整个项目最值钱的功能。SDK 出问题时，你需要的不是更聪明的代码，而是"到底发出去/收回来了什么"。

## 和根目录 README 的分工

根目录的 `README.md` 讲**为什么**这么设计、有哪些关键决定，是速查表。这九篇讲**怎么一步步写出来**、每个坑不填会出什么症状，是教程。有重叠的地方（比如压缩、沙箱），README 给结论，这里给推导过程。

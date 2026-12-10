# pureharness

手搓的 OpenAI 兼容 LLM 客户端 + 最小 Agent Harness。

**不引用任何 LLM 官方 SDK**，从 `java.net.http.HttpClient` 开始写，把"一次对话"拆到字节级别看清。

```
21 个类 · 2121 行主代码 · 884 行自检 · 零 LLM 依赖
```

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
│   │   ├── Trace.java           报文观察开关
│   │   └── Wire.java            报文 Map 取值工具
│   └── core/                    ← Agent 骨架
│       ├── AgentLoop.java       ★ 那个循环
│       ├── Tool.java            工具接口
│       ├── ToolRegistry.java    注册表 + 执行
│       ├── Schema.java          JSON Schema 构造器
│       ├── LoopListener.java    循环观察钩子
│       └── tools/
│           ├── GetTimeTool.java
│           └── CalculatorTool.java
└── src/test/java/               7 个自检，全部零依赖、不联网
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
| 5 | `Tool` / `ToolRegistry` | 让模型能操作真实世界 |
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
```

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

**压缩会破缓存**

改写历史前缀 = 已缓存的部分全丢。所以要么攒久一点一次压，要么只压很老的部分。

---

## 和其他项目的关系

灵感来自 [ToyHarness](https://github.com/fuzhengwei/ToyHarness)——一套完整的 Agent 教学工程。

pureharness 的区别：

- **只做 OpenAI 协议**，不追求功能完整，追求每一步都读懂
- **报文可见**：`--trace` 把每一轮原始 JSON 打出来
- **JSON 用 Jackson**：协议层才是重点，词法分析不是
- **零 LLM 依赖**：pom 里只有 Jackson 一个第三方库

---

## License

MIT

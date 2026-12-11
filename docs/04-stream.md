# 04 · SSE 流式

非流式的问题是：你盯着空白屏幕等 8 秒，然后所有字一起出现。流式把 8 秒拆成 200 个 40 毫秒。

技术上它只是换了个 `Accept` 头，然后**不把响应体当字符串读，当流读**。麻烦的不是传输，是碎片——文字被切碎了要拼回来，工具调用被切碎了更要拼回来。

## 报文长什么样

SSE（Server-Sent Events）是一个长连接，服务端不断往下推文本行：

```
data: {"choices":[{"index":0,"delta":{"content":"能"}}]}

data: {"choices":[{"index":0,"delta":{"content":"穿"}}]}

data: {"choices":[{"index":0,"delta":{"content":"，26 度。"}}]}

data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

data: [DONE]
```

规则三条：**`data:` 后面是载荷**（冒号后有一个可选空格，实际服务端都会加）；**空行 = 一个事件结束**（载荷和空行成对出现）；**`data: [DONE]` 是结束标记**，它不是 JSON。

另外还有 `:` 开头的行（注释/心跳，用来保活连接），以及 `event:` / `id:` / `retry:` 这些标准 SSE 字段——OpenAI 协议一个都不用。

`SseStream` 的职责就是把噪音全过滤掉，只交 `data:` 后面的字符串：

```java
while ((line = reader.readLine()) != null) {
    if (line.isEmpty() || line.startsWith(":")) {
        continue;   // 空行 = 事件边界；冒号开头 = 注释/心跳
    }
    if (line.startsWith("data:")) {
        String data = line.substring("data:".length());
        if (data.startsWith(" ")) {
            data = data.substring(1);
        }
        next = data;
        return;
    }
    // event: / id: / retry: —— OpenAI 协议不用，跳过
}
finished = true;
```

**它故意不解析 JSON**：`[DONE]` 不是 JSON，丢给解析器会炸；而且上层需要原始文本才能打 trace。

用 `readLine()` 而不是自己 `read()` 拼缓冲区，是因为 TCP 是字节流，一次 `read` 可能只给你半行。`readLine` 会一直阻塞到遇见换行符，**半包不会把一行切成两半**。

## 为什么要预读一条

这是 `SseStream` 里唯一需要动脑子的地方。

`Iterable` + `Iterator` 的契约是：`hasNext()` 只能**看**，不能**消耗**。但流式读取的本质是"读一次就前进一格"。如果你在 `hasNext()` 里直接读，调用方每问一次"还有吗"，你就丢掉一条数据。

解法是**预读一格**，用一个字段暂存：

```java
private String next;        // 已经读到、但还没交出去的那条载荷
private boolean finished;

// 实例初始化块：构造时先预读一条，这样 hasNext() 才有东西可判断
{
    advance();
}

@Override
public boolean hasNext() {
    return !finished && next != null;
}

@Override
public String next() {
    if (!hasNext()) {
        throw new NoSuchElementException();
    }
    String current = next;
    next = null;
    advance();       // 交出去的同时，悄悄准备下一条
    return current;
}
```

三个状态：`next != null` 是手上有货；`next == null && !finished` 是正在等网络（`advance()` 会阻塞在这里）；`finished` 是流真的结束了。

**不预读会怎样**，两种写法都会坏：

1. 在 `hasNext()` 里 `advance()`：`for` 循环每次迭代调一次 `hasNext()` 和一次 `next()`，于是每条载荷被读两次、丢掉一半。症状是输出**只有隔一个字**，或者 tool_calls 分片少了一半导致 `arguments` 拼出半截 JSON。
2. `hasNext()` 永远返回 `true`，靠 `next()` 抛异常结束：循环收尾时会收到 `NoSuchElementException`，你得在业务代码里 catch 它——而它和"真的出错了"没法区分。

预读还有第二个好处：**惰性**。不调 `next()` 就不读网络，所以 `for` 循环是**边收边处理**。`ChatStreamCheck` 里那条 `check("是边收边给，不是最后一次性给", ...)` 就是在量这个：假服务端每推一条 `Thread.sleep(20)`，三个回调时间戳的最后减第一个必须 ≥30ms。如果客户端"先收完再回调"，三个时间戳几乎相同，断言就挂了。

## 拆流：一个 for 循环

```java
try (SseStream sse = postSse(body)) {
    for (String payload : sse) {
        Trace.chunk(payload);
        // [DONE] 不是 JSON，别丢给解析器
        if (payload.isEmpty() || "[DONE]".equals(payload)) {
            continue;
        }

        Map<String, Object> chunk;
        try {
            chunk = MAPPER.readValue(payload, MAP_TYPE);
        } catch (IOException ignored) {
            continue;   // 偶发的非 JSON 行（心跳等），跳过就好，别让整个流崩掉
        }
        ...
    }
}
```

`try-with-resources` 是必须的——不关的话底层连接和 reader 一直挂着，连接池很快耗尽。

那句 `catch (IOException ignored) { continue; }` 值得单独说：流里偶尔会混进非 JSON 的东西（某些网关会在开头推一行纯文本）。**一条垃圾行不该让整个流崩掉**，跳过就好。这里如果抛异常，用户会看到"回答到一半突然报错"，而实际上正文已经收全了。

## tool_calls 是碎片化的

纯文本的拼接很直白：`content` 累加就完了。工具调用不是。

协议规定：**`id` 和 `name` 只在第一片出现，后续片只带 `arguments` 的一段字符串**。真实的流长这样（`ChatStreamCheck` 的端点 2）：

```
data: {"choices":[{"index":0,"delta":{"role":"assistant","content":""}}]}

data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_abc","type":"function","function":{"name":"get_weather","arguments":""}}]}}]}

data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"city\""}}]}}]}

data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":":\"北京\"}"}}]}}]}

data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

data: [DONE]
```

三片 `arguments` 拼起来才是 `{"city":"北京"}`，而 `id` 和 `name` 只在第一片里有。

所以聚合器必须按 `index` 分桶，每个字段"有值才覆盖/追加"：

```java
int index = (int) Wire.num(delta, "index", calls.size());
ToolCallAccumulator accumulator = calls.computeIfAbsent(index, key -> new ToolCallAccumulator());

String id = Wire.str(delta, "id");
if (id != null && !id.isEmpty()) {
    accumulator.id = id;
}

Map<String, Object> function = Wire.asObj(delta.get("function"));
if (function != null) {
    String name = Wire.str(function, "name");
    if (name != null && !name.isEmpty()) {
        accumulator.name = name;
    }
    String arguments = Wire.str(function, "arguments");
    if (arguments != null) {
        accumulator.arguments.append(arguments);
    }
}
```

三个字段三种处理，别写混：

| 字段 | 出现位置 | 处理 |
|---|---|---|
| `id` | 第一片 | 有值就赋值 |
| `name` | 第一片 | 有值就赋值 |
| `arguments` | 每一片 | **追加** |

桶用 `TreeMap`（`Map<Integer, ToolCallAccumulator> calls = new TreeMap<>();`）。模型可以并行要多个工具，每个有自己的 `index`。`HashMap` 也能拼对内容，但顺序变成哈希序——回填 tool 消息的顺序和模型请求的顺序不一致，日志里的顺序还会随哈希值变化，你没法对比两次运行。

**不按 index 聚合会怎样**：三条碎片变成三个 tool_call。第一个有 id 和 name 但 `arguments` 是空串，后两个 `name` 是 null、`arguments` 是半截 JSON。然后：

- `arguments` 空串 → `ToolRegistry` 判 `isBlank()` → 传 `Map.of()` → 工具报"缺少必填参数"
- `name` 是 null → 回填 `"错误：不存在名为 null 的工具"`
- 半截 JSON → `"错误：参数不是合法 JSON —— {\"city\""`

三种错误都回填给模型，模型一脸茫然地重试。而真正的 bug 在你的聚合逻辑里，它永远修不好。

聚合完的收尾：

```java
List<ToolCall> toolCalls = new ArrayList<>();
for (ToolCallAccumulator accumulator : calls.values()) {
    toolCalls.add(accumulator.toToolCall());
}
Message message = new Message(Message.ASSISTANT, content.toString(), toolCalls, null);
return new ChatResponse(message, usage, finishReason);
```

返回的是一个**完整的 `ChatResponse`**，和 `chat()` 返回的类型一模一样。对上层来说流式和非流式没有区别，只是过程中多了一串回调。

## reasoning_content：独立通道

推理模型（DeepSeek-R1、GLM 思考模型、Qwen3）先推思考过程，再推正文，两个通道**不同名**：

```
data: {"choices":[{"index":0,"delta":{"reasoning_content":"先查"}}]}

data: {"choices":[{"index":0,"delta":{"reasoning_content":"一下天气"}}]}

data: {"choices":[{"index":0,"delta":{"content":"26 度"}}]}

data: [DONE]
```

两个回调，绝不能混：

```java
String reasoningDelta = Wire.str(delta, "reasoning_content");
if (reasoningDelta != null && !reasoningDelta.isEmpty()) {
    reasoning.append(reasoningDelta);
    onReasoningDelta.accept(reasoningDelta);
}

String text = Wire.str(delta, "content");
if (text != null && !text.isEmpty()) {
    content.append(text);
    onDelta.accept(text);
}
```

**混流会怎样**：把 `reasoning_content` 也丢进 `onDelta`，用户屏幕上先出现一大段"思考"，然后正文接着出现，两者粘在一起。更糟的是这个拼接结果会被存进历史——下一轮你把这个"思考 + 正文"的混合物当成 assistant 说过的话发回去，上下文就被污染了。

**丢弃会怎样**：思考可能持续几十秒，屏幕一个字都不动，用户以为卡死。而且部分网关在思考阶段**只发 reasoning_content**，正文全程为空——丢弃它就等于丢弃整个回复，表现为"空回复"。

`ChatStreamCheck` 的 ③ 验分流：

```
reasoning = 先查一下天气
content   = 26 度
```

`content` 里没有"先查一下天气"，这就是分流正确的样子。

## 两个容易漏的收尾

**`finish_reason` 只在最后一片有效**：

```java
String fr = Wire.str(choice, "finish_reason");
if (fr != null) {
    finishReason = fr;   // 只有最后一个有效块才带，中途都是 null
}
```

不能直接赋值——中途那些 null 会把已经拿到的值覆盖掉。

**`usage` 要显式要**：

```java
body.put("stream", true);
body.put("stream_options", Map.of("include_usage", true));
```

不加 `stream_options` 的话流式拿不到 token 数。加了之后，流末尾会多一个 `choices` 为空、只有 `usage` 的块：

```
data: {"choices":[],"usage":{"prompt_tokens":20,"completion_tokens":8,"total_tokens":28}}
```

所以解析时要**先看 usage，再看 choices**：

```java
Map<String, Object> chunkUsage = Wire.asObj(chunk.get("usage"));
if (chunkUsage != null) {
    usage = Usage.fromWire(chunkUsage);
}

List<Object> choices = Wire.asList(chunk.get("choices"));
if (choices == null || choices.isEmpty()) {
    continue;      // 收尾块没有 choices，不是错误
}
```

顺序反了（先判 choices 为空就 continue）的话，`usage` 永远停在 `ZERO`。症状是"流式模式下的 token 统计一直是 0"，而你在 `Usage` 那个类里怎么找都找不到 bug。`ChatStreamCheck` 断言了这一点：

```java
check("usage 从收尾块拿到", response.usage().totalTokens() == 28);
```

## 跑一下

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -cp "target/classes:target/test-classes:$(cat target/cp.txt)" cn.codez.pureharness.llm.ChatStreamCheck
```

三个端点：纯文本流、工具调用流（`arguments` 分三片）、推理通道。会看到 `+1 [能]` 这样逐字打印的过程，最后 `结果：N 通过, 0 失败`。

想亲眼看 SSE 的原始字节，在 `main` 里加一句 `Trace.enable(true)` 再跑一次：`Trace.chunk(payload)` 会把每一条 `data:` 载荷原样打到 stderr——就是本篇开头那些行。

下一篇：让模型真的能动手。

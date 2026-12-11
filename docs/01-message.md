# 01 · 一条消息长什么样

在写任何 HTTP 代码之前，先把"一条对话"这个东西定死。

OpenAI 的 `chat/completions` 是**无状态**的：服务端不记得你上一次说了什么，它每次只看到你这次 POST 上去的整个 `messages` 数组。所以整个协议里，唯一的状态载体就是这一串消息。你拼错了，模型就理解错；你少一个字段，网关直接 400。

好消息是：**消息只有四种形状，没有第五种。**

| role | 谁说的 | 关键字段 |
|---|---|---|
| `system` | 你（开发者） | `content` |
| `user` | 用户 | `content` |
| `assistant` | 模型 | `content`，可能带 `tool_calls` |
| `tool` | 你的代码（工具执行结果） | `content` + `tool_call_id` |

`src/main/java/cn/codez/pureharness/llm/Message.java` 就是这四种形状的 Java 表示：

```java
public record Message(String role, String content, List<ToolCall> toolCalls, String toolCallId) {
```

四个字段，四种 role。`toolCalls` 只有 `assistant` 会用，`toolCallId` 只有 `tool` 会用——另外两种永远是 null/空。看着有点浪费，但这四个字段正好覆盖协议里所有出现的键，没有一个多余的抽象。

## 紧凑构造器：先把 null 干掉

```java
public Message {
    content = content == null ? "" : content;
    toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
}
```

这两行省掉了后面几十个判空。`content` 归一化成空串而不是保持 null，是因为 `toWire()` 里要无条件 `put("content", content)`——真塞个 null 进去，Jackson 序列化成 `"content": null`，有的网关会当成缺字段。

`List.copyOf` 顺手做了两件事：防御性拷贝（调用方之后改原 list 影响不到消息），以及拒绝 null 元素。

## 四个工厂方法

```java
Message.system("你是一个助手")
Message.user("北京今天能穿短袖吗？")
Message.assistant("能，26 度。")
Message.assistantToolCalls(List.of(new ToolCall("call_abc123", "get_weather", "{\"city\":\"北京\"}")))
Message.tool("call_abc123", "26 度，晴")
```

（严格说是五个工厂方法，`assistant` 和 `assistantToolCalls` 各管一种形状。）

注意 `assistantToolCalls` 内部写的是 `new Message(ASSISTANT, "", calls, null)`——**空串，不是 null**。这就是第一个坑，下面细说。

## 四种报文的完整对照

这是 `MessageCheck` 打印的四条。它打印的是 `toWire()` 返回的 `LinkedHashMap`，所以终端里看到的是 Java 的 Map 形态：

```
{role=tool, tool_call_id=call_abc123, content=26 度，晴}
```

JSON 形态长这样（`LinkedHashMap` 的 put 顺序就是 JSON 的字段顺序，Jackson 原样输出）：

**① user**

```json
{
  "role": "user",
  "content": "北京今天能穿短袖吗？"
}
```

**② assistant，纯文本**

```json
{
  "role": "assistant",
  "content": "能，26 度。"
}
```

**③ assistant，带 tool_calls**

```json
{
  "role": "assistant",
  "content": "",
  "tool_calls": [
    {
      "id": "call_abc123",
      "type": "function",
      "function": {
        "name": "get_weather",
        "arguments": "{\"city\":\"北京\"}"
      }
    },
    {
      "id": "call_def456",
      "type": "function",
      "function": {
        "name": "get_time",
        "arguments": "{\"city\":\"北京\"}"
      }
    }
  ]
}
```

一条 assistant 消息可以带**多个** tool_calls——模型一次决定并行调两个工具，这是正常行为，不是特例。

**④ tool，回填结果**

```json
{
  "role": "tool",
  "tool_call_id": "call_abc123",
  "content": "26 度，晴"
}
```

对照着看这四条，你会发现 `toWire()` 的分支结构一目了然：

```java
public Map<String, Object> toWire() {
    Map<String, Object> wire = new LinkedHashMap<>();
    wire.put("role", role);

    if (ASSISTANT.equals(role) && hasToolCalls()) {
        wire.put("content", content);        // 坑 2
        wire.put("tool_calls", calls);
        return wire;
    }
    if (TOOL.equals(role)) {
        wire.put("tool_call_id", toolCallId); // 坑 3
        wire.put("content", content);
        return wire;
    }
    wire.put("content", content);
    return wire;
}
```

## 坑 1：arguments 是"字符串里套 JSON"

看 ③ 里这一行：

```json
"arguments": "{\"city\":\"北京\"}"
```

不是 `"arguments": {"city": "北京"}`，而是**一个字符串，字符串的内容是 JSON 文本**。

这是协议里最反直觉的一处。`ToolCall` 里也是老实按字符串存的：

```java
public record ToolCall(String id, String name, String arguments) {
```

为什么协议要这么设计？因为 `arguments` 是模型**一个 token 一个 token 生成**出来的。让它直接吐一个合法的嵌套 JSON 对象，模型必须在生成过程中时刻保证括号闭合、引号配对——这很难，中间错一个字符整个响应就废了。让它吐字符串，最坏情况只是这个字符串里的 JSON 不合法，你还能原样打日志、原样回填给模型让它自己修。

**不这么写会怎样**：如果你在 `toWire()` 里"顺手"把 arguments 反序列化成对象再放进去，请求能发出去，但两类后果立刻出现——

1. 严格校验的网关会报 `arguments must be a string`；
2. 更要命的是**回放历史**的时候。`history.add(response.message())` 把模型的回复原样存进历史，下一轮再序列化发出去。如果中间被反序列化成对象、再序列化，多一层转换就可能和原始字节不一致（空格、数字格式、键顺序），而服务端的 prompt cache 是**前缀精确匹配**——字节一变，缓存全废，你按全价付费。

所以 `ToolCall` 从头到尾不解析 `arguments`。解析发生在唯一需要它的地方：`ToolRegistry.execute()`，而且是 `try/catch` 包着的：

```java
try {
    arguments = (argumentsJson == null || argumentsJson.isBlank())
            ? Map.of()
            : MAPPER.readValue(argumentsJson, MAP_TYPE);
} catch (Exception e) {
    return "错误：参数不是合法 JSON —— " + argumentsJson;
}
```

解析失败不抛异常，返回一段文字。这段文字会作为 tool 消息回填，模型看到会自己改。（第 5 篇细说。）

## 坑 2：带 tool_calls 时 content 必须是空串

```java
public static Message assistantToolCalls(List<ToolCall> calls) {
    return new Message(ASSISTANT, "", calls, null);   // 注意这个 ""
}
```

**不能省，也不能写 null。**

省掉 `content` 字段（比如在 `toWire()` 里 `if (content.isEmpty()) skip`），症状是：请求发出去，网关返回 400，报错信息里通常提 `content` 是 required。而如果是写 null，序列化成 `"content": null`，有的网关接受，有的当成缺字段——于是你的代码在 A 家跑得好好的，换到 B 家就 400，你还以为是 key 的问题。

这就是为什么紧凑构造器把 null 归一化成 `""`：让"我忘了填"和"我故意填空"在报文层面长得一样，都变成合法报文。

顺带一个语义上的理由：`content` 为空表示"这一轮模型没有说话，它要动手"。这是真实含义，不是占位符。

## 坑 3：tool 消息靠 id 关联，不靠文本

```java
wire.put("tool_call_id", toolCallId);
```

模型发出 `tool_calls: [{id: "call_abc123", ...}, {id: "call_def456", ...}]` 之后，你的代码执行完两个工具，必须回**两条** tool 消息，每条带着对应的 id：

```json
{"role": "tool", "tool_call_id": "call_abc123", "content": "26 度，晴"}
{"role": "tool", "tool_call_id": "call_def456", "content": "2026-12-10 23:54:17 星期四"}
```

**不这么写会怎样**：如果你只回一条、或者把两个结果拼成一句话回一条，模型那边会认为还有一个工具调用没拿到结果。表现是它卡住、重复请求同一个工具、或者干脆忽略工具结果凭空编答案。而如果 id 写错了，网关直接拒绝，报错大意是 `tool` 消息必须回应前面带 `tool_calls` 的 assistant 消息。

这就是为什么 `Message.tool(toolCallId, content)` 的第一个参数是 id 而不是工具名——**关联靠 id，不靠名字**。同一个工具被并行调两次时，名字完全一样，只有 id 能区分。

## 报文 → 领域：fromWire

反方向的 `Message.fromWire` 短得多，因为它要处理的就是"拿到什么算什么"：

```java
List<Object> rawCalls = Wire.asList(wire.get("tool_calls"));
if (rawCalls != null) {
    calls = new ArrayList<>();
    for (Object raw : rawCalls) {
        ToolCall call = ToolCall.fromWire(Wire.asObj(raw));
        if (call != null) {
            calls.add(call);
        }
    }
}
```

`Wire` 那几个静态方法是纯粹的防御：不是 Map 就返回 null，不是 String 就返回 null，不是 Number 就返回 fallback。整个 SDK 里所有"从报文取值"的地方都走它们，所以上层代码看不到一次 `instanceof`。

`ToolCall.toWire()` 里还有一行值得记住：

```java
wire.put("type", "function");   // 必填，少了直接 400
```

`type` 这个字段在请求里是必须的。回放历史时如果你手搓了一个 ToolCall 却漏了它，报文结构就不完整了。

## 往返一致

`MessageCheck` 最后一项验证的是幂等性：

```java
Message origin = Message.assistantToolCalls(List.of(
        new ToolCall("call_abc123", "get_weather", "{\"city\":\"北京\"}")));
Message back = Message.fromWire(origin.toWire());
System.out.println("⑤ 往返一致：" + origin.toWire().equals(back.toWire()));
```

打印 `true`。这个性质比看起来重要：AgentLoop 每一轮都在做 `历史 → 报文 → 历史` 的往返，只要有一次往返不保真，历史就会在几轮之后悄悄漂移，最后你看到一个和模型实际说过的话不一样的"历史"，然后花一整天 debug 一个不存在的幻觉。

## 跑一下

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -cp "target/classes:target/test-classes:$(cat target/cp.txt)" cn.codez.pureharness.llm.MessageCheck
```

会看到四种报文依次打印，最后一行是 `⑤ 往返一致：true`。

想看得更清楚，把它改成 JSON：在 `MessageCheck.print()` 里换成 `new ObjectMapper().writeValueAsString(message.toWire())`，字段顺序和本篇的 JSON 块完全一致——因为它们本来就是同一个 `LinkedHashMap`。

下一篇：模型回话了，怎么把它拆开。

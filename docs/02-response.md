# 02 · 拆开模型的回复

上一篇把"发什么"定死了。这一篇看"回来的是什么"。

`ChatResponse` 只有三个字段：

```java
public record ChatResponse(Message message, Usage usage, String finishReason) {
```

一个消息、一份用量、一个结束原因。看着简单，但每一个都有坑，而且坑的位置和你想的不一样。

## choices 是数组，必须取 [0]

响应不是"一条消息"，是**一组候选**：

```json
{
  "id": "chatcmpl-abc",
  "model": "deepseek-chat",
  "choices": [{
    "index": 0,
    "message": {
      "role": "assistant",
      "content": "",
      "tool_calls": [{
        "id": "call_abc123",
        "type": "function",
        "function": {"name": "get_weather", "arguments": "{\"city\":\"北京\"}"}
      }]
    },
    "finish_reason": "tool_calls"
  }],
  "usage": {"prompt_tokens": 182, "completion_tokens": 24, "total_tokens": 206}
}
```

这是 `ChatResponseCheck` 里的 `TOOL_CALL_WIRE`，一段真实形态的响应。

为什么是数组？因为请求里有个 `n` 参数，`n=3` 就给你三条不同的候选。绝大多数客户端永远用 `n=1`，于是 `choices` 永远只有一个元素——但**协议结构不变**，还是数组。

所以：

```java
List<Object> choices = Wire.asList(root.get("choices"));
if (choices == null || choices.isEmpty()) {
    throw new IllegalArgumentException("响应里没有 choices：" + root);
}
Map<String, Object> choice = Wire.asObj(choices.get(0));
```

**不取 [0] 会怎样**：你会把整个 `choices` 列表当成一条消息去取 `message` 字段，取到 null，然后在某个更远的地方炸出一个 `NullPointerException`，堆栈指向和真正的原因毫无关系的一行。

取 [0] 之前那句判空不是防御性编程的洁癖，是必须的——见下一节。

## 网关出错时，HTTP 可能是 200

`ChatResponseCheck` 里第三段报文：

```json
{"choices": [], "error": {"message": "quota exceeded"}}
```

`choices` 是空数组，同时带一个 `error` 字段。这种响应**HTTP 状态码往往是 200**。

如果你直接 `choices.get(0)`，得到的是 `IndexOutOfBoundsException: Index 0 out of bounds for length 0`——这句话对排查毫无帮助，你完全不知道是配额用完了。

所以这里抛的是带原文的异常：

```java
throw new IllegalArgumentException("响应里没有 choices：" + root);
```

报错长这样：

```
java.lang.IllegalArgumentException: 响应里没有 choices：{choices=[], error={message=quota exceeded}}
```

一句话就定位了。这也是整个项目的一个小原则：**异常信息里带上原始报文**，因为"到底收回了什么"是这类问题唯一有用的线索。

## message 的形状和请求里的 assistant 消息一模一样

这是整个设计里最舒服的一点，也是 AgentLoop 能那么短的原因：

```java
// message 的形状跟请求里的 assistant 消息完全一样，直接复用第一步的 fromWire。
Message message = Message.fromWire(Wire.asObj(choice.get("message")));
```

不是"差不多"，是**完全一样**。`{"role":"assistant","content":"","tool_calls":[...]}` 这个结构，既是响应的 `choices[0].message`，也是你下一轮请求里 `messages` 数组的一条。

于是"模型回复"和"历史消息"之间**不需要任何转换**：

```java
history.add(response.message());
```

一行。没有 mapper，没有 DTO，没有 `toHistoryMessage()`。第 6 篇会反复回到这一行——它是整个 Agent 的支点。

`ChatResponseCheck` 的 ③ 就是把这件事打出来：

```java
System.out.println("   " + response.message().toWire());
```

打印出来的 Map 可以直接塞回请求的 `messages` 数组，一个字段都不用改。

`ChatResponse` 还给了几个语法糖，都只是 `message` 的转发：

```java
public String content()      { return message.content(); }
public List<ToolCall> toolCalls() { return message.toolCalls(); }
public boolean wantsTools()  { return message.hasToolCalls(); }
```

`wantsTools()` 是 AgentLoop 的分叉点：真 → 继续循环执行工具，假 → 收工返回。它判断的是**有没有 tool_calls**，不是 `finish_reason`。这个选择有讲究：`finish_reason` 偶尔会是 null（部分网关、部分流式收尾块），但 tool_calls 是实实在在的数据，有就是有。

## Usage：三个数字，决定你的上下文预算

```json
"usage": {"prompt_tokens": 182, "completion_tokens": 24, "total_tokens": 206}
```

```java
public record Usage(long promptTokens, long completionTokens, long totalTokens) {
    public static final Usage ZERO = new Usage(0, 0, 0);
```

- `prompt_tokens`：你发过去的（system + 全部历史 + tools 定义）有多少 token
- `completion_tokens`：模型生成的有多少
- `total_tokens`：两者之和

**为什么要在意这三个数**：Agent 是循环的，每一轮都把**整段历史**重新发一遍。`prompt_tokens` 不是常量，它随轮次线性增长——第 1 轮 200，第 5 轮 3000，第 20 轮可能就撞窗口上限了。而计费是按 prompt_tokens 算的，所以一个转 20 轮的 Agent，账单大头在"重复发送历史"上，不在生成上。

这就是第 6 篇要压缩历史的原因，也是 `Compactor` 存在的唯一理由。`Usage` 这个类本身不参与任何逻辑，它是给"上下文工程"提供依据的仪表盘。

**注意 `ZERO`**：不是所有网关都返回 `usage`。`ChatResponseCheck` 的 `TEXT_WIRE` 就没有：

```json
{
  "choices": [{
    "index": 0,
    "message": {"role": "assistant", "content": "能，26 度。"},
    "finish_reason": "stop"
  }]
}
```

`Usage.fromWire(null)` 返回 `ZERO`，而不是抛异常。因为缺 usage 不影响业务——你照样能拿到回答，只是少了统计。这里如果把 null 当错误抛，你的程序会在一个完全正常的响应上崩掉。

## finish_reason：四种取值

```java
/**
 * stop           正常说完
 * tool_calls     模型要调工具，AgentLoop 继续循环
 * length         被 max_tokens 截断，回复不完整
 * content_filter 被安全策略拦了
 */
```

四个值，对应四件完全不同的事：

| 值 | 含义 | 你该做什么 |
|---|---|---|
| `stop` | 说完了 | 正常返回 |
| `tool_calls` | 要动手 | 执行工具，回填，再问 |
| `length` | 被 `max_tokens` 截断 | 回复是**残的**，要么调大上限，要么接着要 |
| `content_filter` | 被安全策略拦 | 内容不可用，别当成正常回答展示 |

`ChatResponse` 只给 `length` 做了判断：

```java
public boolean truncated() {
    return "length".equals(finishReason);
}
```

**不判 `length` 会怎样**：用户问"帮我写个 500 行的配置"，你拿到半截 JSON 当完整答案返回。下游解析失败，你以为是模型笨，其实是 `max_tokens` 设小了。这个症状特别隐蔽，因为 `content` 看着是正常的、能读的，只是突然断在半句话上。

`ChatResponseCheck` 的 ① 会把这几个值都打出来：

```
finishReason = tool_calls
content      = []
wantsTools   = true
truncated    = false
toolCalls    = [ToolCall[id=call_abc123, name=get_weather, arguments={"city":"北京"}]]
usage        = Usage[promptTokens=182, completionTokens=24, totalTokens=206]
```

注意 `content = []` —— 方括号里是空的，说明是空串不是 null。这就是第 1 篇那个坑在读取侧的体现：`toWire()` 写空串，`fromWire()` 读回来还是空串，`content()` 永远不会给你 null 让你去判。

`record` 的 `toString()` 是自动生成的，格式就是 `Usage[promptTokens=182, ...]`，所以 `System.out.println(response.usage())` 直接可读，不用写格式化代码。

## 完整代码

```java
public static ChatResponse fromWire(Map<String, Object> root) {
    if (root == null) {
        throw new IllegalArgumentException("响应体是 null");
    }

    List<Object> choices = Wire.asList(root.get("choices"));
    if (choices == null || choices.isEmpty()) {
        throw new IllegalArgumentException("响应里没有 choices：" + root);
    }

    Map<String, Object> choice = Wire.asObj(choices.get(0));
    Message message = Message.fromWire(Wire.asObj(choice.get("message")));

    return new ChatResponse(
            message,
            Usage.fromWire(Wire.asObj(root.get("usage"))),
            Wire.str(choice, "finish_reason"));
}
```

十几行，没有一行是多余的。值得注意的是它**完全不知道 HTTP 的存在**——它只接收一个 `Map`。这让它可以在没有网络的情况下被测试（`ChatResponseCheck` 就是这么做的：把报文写成 Java 文本块，直接喂进来）。

## 跑一下

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -cp "target/classes:target/test-classes:$(cat target/cp.txt)" cn.codez.pureharness.llm.ChatResponseCheck
```

四个小节：工具调用响应、没有 usage 的纯文本响应、回复直接接进历史、空 choices 抛异常。最后打印 `全部通过`。

想验证"少判空会怎样"：把 `fromWire` 里那句 `choices.isEmpty()` 的判断删掉再跑 ④，你会看到 `IndexOutOfBoundsException` 而不是可读的错误——顺便体会一下为什么这个自检要单独测这一条。

下一篇：真的把请求发出去。

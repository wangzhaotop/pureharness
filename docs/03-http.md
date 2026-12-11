# 03 · 第一次真的发出请求

前两篇都是纯内存的 Map 进出。这一篇开始碰网络。

`OpenAiChatModel` 是整个 SDK 里**唯一**碰网络的地方，而它的核心只有三步：

```
组报文（Message → Map）  →  HttpClient POST 一个 JSON 字符串  →  拆回来（JSON → ChatResponse）
```

官方 SDK 干的就是这三步，外面再包一层 builder、一层重试、一层遥测。你把这三步写出来，剩下的都是装饰。

## 第一步：组报文

```java
private Map<String, Object> buildBody(List<Message> messages, List<Map<String, Object>> tools) {
    if (messages == null || messages.isEmpty()) {
        throw new IllegalArgumentException("messages 不能为空");
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", model);
    List<Object> wireMessages = new ArrayList<>();
    for (Message message : messages) {
        wireMessages.add(message.toWire());
    }
    body.put("messages", wireMessages);
    if (tools != null && !tools.isEmpty()) {
        body.put("tools", tools);
    }
    return body;
}
```

两个细节：

**`LinkedHashMap`**。请求体的字段顺序在 JSON 层面无意义，但对 prompt cache 有意义——服务端做前缀匹配时，字段顺序变了，前缀就变了。固定顺序是免费的好处，别用 `HashMap`。

**`tools` 为空时不 put**。不是 `put("tools", List.of())`，是压根不加这个键。空数组和缺字段在某些网关上行为不同，而缺字段是最安全的（"我没给你工具"）。

`ChatModelCheck` 里的 ② 就是抓真实请求体来验这件事：

```json
{"model":"fake-model","messages":[{"role":"system","content":"你是一个助手"},{"role":"user","content":"北京今天能穿短袖吗？"}]}
```

（`ChatModelCheck` 是 `writeValueAsString` 打的，所以是一行紧凑 JSON，没有换行。原文就是这么长。）

自检里对应的两条断言：

```java
check("带了两条消息", sentMessages != null && sentMessages.size() == 2);
check("没有工具时不带 tools 字段", !sent.containsKey("tools"));
```

## 第二步：baseUrl + endpoint 拼接

这里有两行不起眼但能省你半天时间的代码。

**构造函数里去掉结尾斜杠**：

```java
this.baseUrl = baseUrl.strip().replaceAll("/+$", "");   // 去掉结尾斜杠，免得拼出 //
```

**endpoint 补上前导斜杠**：

```java
private static String normalizeEndpoint(String endpoint) {
    if (endpoint == null || endpoint.isBlank()) {
        return DEFAULT_ENDPOINT;      // "/chat/completions"
    }
    String value = endpoint.strip();
    return value.startsWith("/") ? value : "/" + value;
}
```

然后拼接就是无脑的字符串相加：

```java
.uri(URI.create(baseUrl + endpoint))
```

**不这么写会怎样**：用户配 `https://api.deepseek.com/v1/`（结尾带斜杠，这是最自然的写法），你拼出 `https://api.deepseek.com/v1//chat/completions`。

- 有的网关容忍，正常返回——于是这个 bug 在你这儿永远不出现；
- 有的网关返回 404，你以为是路径写错了，去翻文档；
- 有的网关（以及大多数反向代理）返回 301/302 重定向，而 `HttpClient` **默认不跟随重定向**，你拿到一个 301，body 是空的 HTML。

第三种最难查，因为状态码看起来"不是 404，说明路径是对的"。

`replaceAll("/+$", "")` 里的 `+` 也别去掉：`https://host/v1//` 这种手抖写法同样得治。

还有一个隐含约定：**baseUrl 里通常已经带了版本号**。`https://api.deepseek.com/v1` + `/chat/completions`。所以 `DEFAULT_ENDPOINT` 里不含 `v1`。构造函数允许你换掉整个 endpoint（`ChatModelCheck` 就用这个能力把请求打到 `/unauthorized` 上）。

## 第三步：发出去

```java
private HttpRequest.Builder requestBuilder(String accept) {
    HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + endpoint))
            .timeout(timeout)                                   // 默认 120s
            .header("Content-Type", "application/json")
            .header("Accept", accept);
    // 免鉴权的本地网关不带头
    if (!apiKey.isBlank()) {
        builder.header("Authorization", "Bearer " + apiKey);
    }
    return builder;
}
```

**`Authorization` 是条件加的**。本地网关（Ollama、自己写的代理）不需要 key，你给它一个 `Bearer ` （空 key）反而可能被拒。`ChatModelCheck` 验证的是有 key 的情况：

```java
check("Authorization 头正确", "Bearer sk-test-123".equals(capturedAuth.get()));
```

两个超时，别搞混：

```java
this.http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))   // 连上要多久
        .build();
```

- `connectTimeout`：TCP 握手阶段，15 秒。连不上就是连不上，等 120 秒没意义。
- `request.timeout`：整个请求（含等模型生成），默认 120 秒。推理模型吐几百字可能要几十秒，这个值给小了会中途掐断。

## 为什么是 statusCode()/100 != 2，不是 == 200

```java
if (response.statusCode() / 100 != 2) {
    Trace.response(response.body());   // 出错时更要看原文
    throw new LlmException(response.statusCode(), response.body());
}
```

`/100 == 2` 覆盖了 200、201、202、204、206…… 也就是"整个 2xx 家族"。

**只判 `== 200` 会怎样**：某些网关/代理在成功时返回 `201` 或者 `202`（尤其是有中间层做了异步化的情况）。你的代码会把一个**完全成功的响应**当成失败，抛异常。症状是"明明能看到报文里内容是对的，程序却说失败了"，而且日志里那一行 `← {"choices":[...]}` 会让你怀疑人生。

反过来，只判 `== 200` 也挡不住"200 但 body 是错误"——那件事由第二篇的 `choices` 判空兜住。两道防线各管一段：**HTTP 层看状态码家族，业务层看 choices**。

错误路径特意先打 trace 再抛：

```java
Trace.response(response.body());
```

因为排查 400 的时候，服务端那句 `{"error":{"message":"..."}}` 比任何堆栈都有用。`LlmException.getMessage()` 也把 body 拼进去了（超长截到 500 字符）：

```java
String body = responseBody.length() > 500 ? responseBody.substring(0, 500) + "…" : responseBody;
return base + " → " + body;
```

`ChatModelCheck` 的 ③ 就是验这个：

```java
OpenAiChatModel bad = new OpenAiChatModel(base, "sk-wrong", "fake-model", "/unauthorized");
try {
    bad.chat(messages);
} catch (LlmException e) {
    check("statusCode = 401", e.statusCode() == 401);
    check("异常消息带服务端原文", e.getMessage().contains("Invalid API key"));
}
```

`LlmException` 把状态码单独存起来，是为了让上层能区分：

```java
public boolean isNetworkError() { return statusCode < 0; }
public boolean isRateLimited()  { return statusCode == 429; }
```

`statusCode < 0` 表示**压根没拿到 HTTP 响应**（连不上、超时、被中断）。这个区分是重试逻辑的基础：网络错误值得重试，401 重试一百次还是 401。（重试本身在 `RetryingChatModel` 里，不在这一篇的范围内，但你应该知道 `LlmException` 就是为了它设计的。）

## InterruptedException：必须恢复中断标记

这是整个类里唯一一处"少写一行就出隐藏 bug"的地方：

```java
HttpResponse<String> response;
try {
    response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
} catch (IOException e) {
    throw new LlmException(-1, null, "网络错误：" + e.getMessage(), e);
} catch (InterruptedException e) {
    Thread.currentThread().interrupt();                      // ← 这一行
    throw new LlmException(-1, null, "请求被中断", e);
}
```

`Thread.sleep()`、`wait()`、以及 `HttpClient.send()` 这类阻塞调用在被打断时，**会先把线程的中断标记清掉**，再抛 `InterruptedException`。这是 Java 的既定行为。

所以你在 catch 里如果不重新 `interrupt()`，中断这个事实就**彻底消失了**——你只是把它转成了一个普通的运行时异常，而线程的中断标记是 false。

**不恢复会怎样**：

1. 外层任何 `while (!Thread.currentThread().isInterrupted())` 的循环永远退不出去。
2. 线程池 `shutdownNow()` 之后 `awaitTermination` 会一直等到超时——因为池里的线程"看起来"没被中断。
3. `RetryingChatModel` 里那个指数退避的循环会继续重试。注意 `LlmException(-1, ...)` 的 `statusCode` 是 -1，`isNetworkError()` 返回 true，**它会被判定成可重试**。用户已经点了取消，你还在那儿 500ms、1s、2s 地重试。`RetryingChatModel.sleep()` 里也做了同样的恢复（`catch (InterruptedException e) { Thread.currentThread().interrupt(); throw ... }`），两处配合起来，取消才能真正生效。

规则很简单：**catch 到 `InterruptedException`，要么往上抛，要么 `Thread.currentThread().interrupt()` 后往上抛。永远不要吞掉。**

## 流式那一版只差三处

`postSse` 和 `postJson` 是同一套骨架，区别只有：

```java
HttpRequest request = requestBuilder("text/event-stream")     // Accept 不同
        .POST(...)
        .build();
response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());  // 拿到未结束的字节流
```

以及错误路径要先读掉 body 再抛（`InputStream` 得关）：

```java
if (response.statusCode() / 100 != 2) {
    String errorBody;
    try (InputStream in = response.body()) {
        errorBody = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
        errorBody = null;
    }
    throw new LlmException(response.statusCode(), errorBody);
}
return new SseStream(response.body());
```

`BodyHandlers.ofInputStream()` 是关键：它不等响应结束，立刻把还没读完的字节流交给你。这是"边收边处理"的物理基础。下一篇细说。

## 用假服务端先把客户端搓对

`ChatModelCheck` 里最重要的一课不是那几条断言，而是这个套路：

```java
HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
server.createContext("/chat/completions", exchange -> {
    capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
    send(exchange, 200, REPLY_WIRE);
});
```

`com.sun.net.httpserver.HttpServer` 是 JDK 自带的，零依赖，端口给 0 让系统分配。它同时做两件事：**返回一个已知正确的响应**，以及**把你发出去的报文抓下来**。

后者才是重点。如果直接连真模型，一个 400 你没法区分是"我报文拼错了"、"key 不对"还是"模型名不存在"。有了假服务端，`capturedBody` 就是你自己代码的输出，一眼能看出来。

假服务端返回的固定响应：

```json
{
  "id": "chatcmpl-local",
  "model": "fake-model",
  "choices": [{
    "index": 0,
    "message": {"role": "assistant", "content": "能穿，26 度。"},
    "finish_reason": "stop"
  }],
  "usage": {"prompt_tokens": 28, "completion_tokens": 7, "total_tokens": 35}
}
```

## 跑一下

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -cp "target/classes:target/test-classes:$(cat target/cp.txt)" cn.codez.pureharness.llm.ChatModelCheck
```

不联网、不花钱。会看到假服务端地址、解析出的回复、**你实际发出去的请求体**、以及 401 的错误路径。最后一行 `结果：N 通过, 0 失败`。

想看到更多，就打开报文观察开关：

```java
Trace.enable(true);
```

之后每次请求/响应都会打到 **stderr**（业务输出走 stdout，两个流可以分开重定向），格式是 `→ POST <url>` 加格式化后的 JSON。

顺带说一句，`ChatModelCheck` 和 `ChatStreamCheck` 是仅有的两个会自己起 HTTP 服务端的自检，跑完之后端口就释放了，不会留下任何东西。

下一篇：把那个长连接拆成一条一条。

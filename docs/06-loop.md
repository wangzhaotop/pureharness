# 06 · 那个循环

Anthropic 在《Building effective agents》里说得很直白：表现最好的 Agent 实现，没有一个用复杂框架。它们都是 **LLM 在循环里根据环境反馈调用工具**。`AgentLoop` 就是那句话的代码，压缩一下只有四行：调模型 → 模型要工具就执行 → 结果塞回历史 → 再调模型。剩下的全是边界处理。

## 完整代码

```java
public String run(String userInput) {
    history.add(Message.user(userInput));

    for (int round = 1; round <= maxRounds; round++) {
        listener.onRound(round, history.size());

        // ===== 0. 历史太长就先压 =====
        // 注意压缩只动 messages，tools 是另一个参数，不受影响
        // （try/catch 加"连续失败就硬截断"，约 20 行，下一节逐行讲）
        /* ……省略…… */

        // ===== 1. 调模型 =====
        // 每轮都传 tools.schemas()——工具清单是请求的一部分，不是会话状态。
        ChatResponse response = model.chatStream(history, tools.schemas(), onDelta, onReasoning);

        // ===== 2. 模型的回复就是下一条历史消息 =====
        // 这一行是整个 Agent 的支点。想通它，后面全顺。
        history.add(response.message());

        // ===== 3. 不调工具 = 说完了，收工 =====
        if (!response.wantsTools()) {
            return response.content();
        }

        // ===== 4. 要调工具：逐个执行，逐个回填 =====
        // 一条 assistant 消息可能带多个 tool_calls（并行调用），
        // 那就要回多条 tool 消息，id 一一对应。
        for (ToolCall call : response.toolCalls()) {
            listener.onToolCall(call);
            String result = tools.execute(call.name(), call.arguments());
            listener.onToolResult(call, result);
            history.add(Message.tool(call.id(), result));
        }

        // 循环回到第 1 步：带着工具结果再问一次模型
    }

    // 转满还没停：要么模型钻牛角尖，要么工具一直返回错误让它反复试
    return "（已达最大轮次 " + maxRounds + "，任务没完成。可能是模型卡在某个工具上了）";
}
```

（第 0 步用注释占位，源码里是内联的 try/catch。）**用户那句话在循环外面**：只进历史一次，后面每轮都是在它后面追加——历史是累积的，不是每轮重建。

**第 1 步传的是整段 `history`**，不是"最近一轮"。这是 Agent 昂贵的原因，也是它能"记得"的原因。

**`chatStream` 而不是 `chat`**：一次工具链可能转五六轮、几十秒，全黑屏不可接受。`onDelta` 和 `onReasoning` 是两个独立回调，一个正文一个思考（第 4 篇说过为什么不能混）。**返回值就是第 3 步那个 `content()`**，过程中已经通过 `onDelta` 流式输出过了——上层可以只用返回值，也可以只用回调，不冲突。

## 支点：模型的回复就是下一条历史消息

```java
history.add(response.message());
```

没有转换、没有拷贝、没有 mapper。因为 `choices[0].message` 和 `messages` 数组里的一条**形状完全一样**（第 2 篇讲过）。

想通这一行，你会发现整个循环只做一件事：**维护一个不断变长的 `messages` 数组**。模型读它、说一句、被追加进去；工具结果也被追加进去。下一轮再读。

`AgentLoopCheck` 的 ① 打印出来的历史：

```
[0] user
[1] assistant tool_calls=[ToolCall[id=call_1, name=get_time, arguments={}]]
[2] tool id=call_1
[3] assistant
```

第一轮只带 `[0]`，模型回复变成 `[1]`；工具结果变成 `[2]`；第二轮带 `[0][1][2]`，模型回复变成 `[3]`；`[3]` 没有 tool_calls，循环结束。

第二轮实际发出去的请求体：

```json
{
  "model": "deepseek-chat",
  "messages": [
    {"role": "user", "content": "现在几点了？"},
    {
      "role": "assistant",
      "content": "",
      "tool_calls": [
        {"id": "call_1", "type": "function", "function": {"name": "get_time", "arguments": "{}"}}
      ]
    },
    {"role": "tool", "tool_call_id": "call_1", "content": "2026-12-10 23:54:17 星期四 (Asia/Shanghai)"}
  ],
  "tools": [ /* 和第一轮一模一样 */ ]
}
```

这个数组完全是你的代码一行一行 `add` 出来的。所以第 1 篇要把报文抠那么细：**里面任何一条拼错，模型就会误解或网关就会 400**。

## 每轮都要重发 tools

`tools` 是**请求体的顶层字段**，不是 `messages` 里的一条。HTTP 无状态，服务端不记得你上一轮给过什么。

别想着"第一轮给了，后面省掉"——省掉之后模型在第三轮会突然不知道该调什么，开始胡说，而你看历史怎么都看不出问题（历史是对的，缺的是另一个字段）。

这也解释了 `ToolRegistry.schemas()` 为什么要缓存并保证顺序稳定：既然每轮都发，就得保证每轮发出去的字节**完全一样**，否则 prompt cache 每轮失效。省钱靠的不是"少发"，而是精简 description、按场景收窄工具集、靠 caching。

## maxRounds 为什么是必需品

```java
this.maxRounds = maxRounds <= 0 ? 8 : maxRounds;
```

`AgentLoopCheck` 的 ⑤ 现场演示：Mock 排了 10 条"要工具"的剧本，`maxRounds = 3`。

```java
check("达到上限后停下", limitedAnswer.contains("最大轮次"));
check("历史条数受控（1 user + 3×(assistant+tool) = 7）", limited.history().size() == 7);
```

背后是三个真实故障：

**① 没有上限 = 死循环。** 模型可能永远要工具：参数一直错、工具一直返回同一个错误、或者它就在钻牛角尖。没有上限，程序转到天荒地老，账单一直涨，用户只能强杀进程。

**② 上限也是成本上限。** 每转一轮就是一次完整调用，而 prompt_tokens 随历史线性增长。8 轮的 Agent 可能比 8 次独立对话贵得多。上限让你能回答"最坏情况多少钱"。

**③ 转满之后必须说实话。** 那句返回值不是凑数的。如果这里返回最后一次的 `content()`（很可能是空串，因为模型正忙着要工具），用户会以为任务成功了。

`Main` 里用 10 轮，`AgentLoop` 默认 8 轮——没有理论依据，就是经验值。复杂代码任务 5 到 8 轮，纯对话 1 轮就够。

## 工具并行：一条回复，多条回填

一条 assistant 消息可以带多个 tool_calls，这时必须回**同样多条** tool 消息，id 一一对应。`AgentLoopCheck` 的 ②：

```
[0] user
[1] assistant tool_calls=[c1 get_time, c2 calculator]
[2] tool id=c1 → 2026-12-10 ...
[3] tool id=c2 → 31536000
[4] assistant
```

**合并成一条会怎样**：模型认为还有一个工具调用没拿到结果，于是重试同一个工具，或者忽略已有结果凭空回答。如果你把两个结果拼成一句话塞进一条，`tool_call_id` 该填哪个？填哪个都是错的。

注意这里虽然叫"并行"，代码是**顺序执行**的（一个 for 循环）。模型侧并行（它一次决定了两个），执行侧串行完全够用——工具调用通常几十毫秒。真要并行，`CompletableFuture` 包一层就行，但 `history` 的追加顺序必须按 toolCalls 的原始顺序，否则 id 顺序和请求对不上。

## 压缩：五个必须踩对的点

历史会一直涨，`prompt_tokens` 每轮变大，最终撞上窗口上限，然后你收到 400（大意 `maximum context length exceeded`）。那时候再补救已经晚了——你连"砍一半历史"都做不到，因为砍完可能破坏 tool 消息的配对。所以要在**还没撞上之前**主动压。

### 一、只动 messages，不动 tools

压缩改的是 `history`。`tools` 是另一个参数，压根不在历史里，谈不上"压缩时丢了要加回来"。这点经常被搞混：有人看到"上下文太长"，第一反应是"少发点工具"。但工具定义通常只有一两千 token，历史动辄几万——**真正的成本在历史里**。而且工具清单一变就破 prompt cache，反而更贵。

### 二、切点不能落在 tool 消息上

```java
/** 算安全切点：cut 之前（不含）是要压/要丢的中间段，cut 起是保留段。 */
private int safeCut(List<Message> history) {
    int cut = history.size() - keepRecent;
    while (cut > 0 && Message.TOOL.equals(history.get(cut).role())) {
        cut--;
    }
    return cut;
}
```

如果 `cut` 正好落在一条 tool 消息上，压缩后的历史第一条业务消息就是 `tool`，而它前面没有对应的 `assistant(tool_calls)`，发出去直接 400：`messages with role 'tool' must be a response to a preceding message with 'tool_calls'`。所以要**往前回退**。`CompactorCheck` 的 ④ 是这个 bug 的现场复现：`keepRecent=4`、7 条历史，`cut = 7 - 4 = 3` 正好是一条 tool。

```
原始： [0]system [1]user [2]assistant(tool_calls) [3]tool [4]assistant [5]user [6]assistant
                          ↑ cut=3 落在这里 → 400
回退后：cut=2 → 保留 [2][3][4][5][6]，tool 紧跟着它的调用方
```

断言查的就是这个：

```java
check("切点回退到了 assistant", result.get(1).hasToolCalls());
check("tool 消息紧跟在它的调用方后面", Message.TOOL.equals(result.get(2).role()));
```

`safeCut` 被 `compact()` 和 `truncate()` **共用**——两处各写一遍，迟早有一处忘了回退，而忘了回退的后果是整段历史再也发不出去。

### 三、摘要进 system，不新开角色

```java
String merged = (base.isBlank() ? "" : base.strip() + "\n\n")
        + "---\n【更早对话的摘要】\n"
        + summary;
return Message.system(merged);
```

为什么不插一条 `user("前面聊了这些：...")`？因为**会连号**。如果原历史第一条是 `user`，你在前面插一条 `user`，就出现连续两条同角色消息。大多数网关容忍，有些会拒；更麻烦的是模型可能把这两条当成一个人说的两句话。`system` 永远在第一条，塞进去最安全，语义上也对——摘要本来就是背景信息。

### 四、失败要回滚，但回滚到底了要认输

注意这三行的**顺序**：

```java
List<Message> compacted = compactor.compact(history);   // 先算
history.clear();                                        // 成功了才清
history.addAll(compacted);
```

`compact()` 返回一份**新的** List，不动传入的那个。反过来（先 `clear()` 再 `compact()`）一旦抛异常，历史已经空了：用户的问题、模型的回答、所有工具结果全没了，而且异常被 catch 住，你没有任何报错线索。

那"降级"行不行？比如失败就塞一句 `Message.assistant("（摘要生成失败）")`？**这是错的**：历史没崩，但中间那段**被替换掉了**，等于把内容丢了还假装成功。模型看到"摘要生成失败"，以为前面真的没什么内容，于是从头问你已经在做的事。这种 bug 特别难查，因为日志里一切正常。

正确做法：抛 `CompactionException`，调用方一个字都不动，下轮再试。

但"下轮再试"不能无限试。如果网关持续限流，历史会一直涨到超过窗口，下一轮直接 `context length exceeded`——**到那一步连压缩请求都发不出去，会话彻底废掉**。所以代码里数了连续失败次数：

```java
private int compactFailures;
private static final int MAX_COMPACT_FAILURES = 3;
```

连续失败 3 次之后认输：不调模型了，直接硬截断。

```java
} catch (Compactor.CompactionException e) {
    compactFailures++;
    listener.onCompactFailed(e.getMessage());

    if (compactFailures >= MAX_COMPACT_FAILURES) {
        List<Message> truncated = compactor.truncate(history);
        history.clear();
        history.addAll(truncated);
        compactFailures = 0;   // 归零：截断后历史已降下来，重新计数
        listener.onTruncate(truncBefore, history.size());
    }
}
```

`truncate()` 不联网、不调模型，就是把中间段丢掉，在 system 里留一条说明：`【更早的对话已因超出上下文被丢弃】共丢弃 12 条消息`。

三个细节：**成功后 `compactFailures = 0`**（在 try 里），偶发抖动不累积；**截断后也归零**，否则之后每轮都截一次，把保留段一点点吃光；**`onTruncate` 和 `onCompact` 是两个回调**，前者是"降级"，中间那段真的没了，用户该知道。

`CompactorCheck` 的 ⑤ ⑥ 分别验两层：

```java
check("原历史一条都没少", longHistory.size() == beforeSize);        // 单次失败：回滚
check("收到了压缩失败通知", !failures.isEmpty());                    // AgentLoop 层：报出去
check("tool 消息还在（没被清掉）", agent.history().stream()
        .anyMatch(m -> Message.TOOL.equals(m.role())));
```

### 五、防抖

```java
public boolean shouldCompact(List<Message> history) {
    if (history == null || history.size() <= keepRecent + 2) {
        return false;   // 太短了，压完也没什么可留的
    }
    if (TokenEstimator.estimate(history) <= maxTokens) {
        return false;
    }
    int tailTokens = TokenEstimator.estimate(
            history.subList(history.size() - keepRecent, history.size()));
    return tailTokens < maxTokens * 0.7;
}
```

第三个条件才是重点：**保留段本身不能快把阈值占满**。否则会抖动——压完还是超阈值 → 下一轮又压 → 每轮破一次 prompt cache → 比不压还贵。而且每次压缩都是一次额外的模型调用，你会看到终端疯狂打印 `⚠ 上下文压缩`。

`CompactorCheck` 的 ② 造了一个"尾巴很肥"的历史：每条消息是 40 遍 `"很长的问题 "`，约 215 token，保留段 4 条加起来八百多。阈值 300，`860 < 300 * 0.7 = 210` 不成立 → 不压。这段历史再长也不压——压完还是一样的形状，纯亏。

估算本身是粗估（中文 1 字 1 token，英文/代码 4 字符 1 token，每条消息 +4），误差 ±20%。Java 里没有 tiktoken，自己实现 BPE 又太重，而"阈值 32K 还是 30K"这种判断不需要精确。`CompactorCheck` 的 ① 验的就是量级：`"你好世界"` → 4，`"hello world"` → 3，`"public class Foo { }"` → 5。

## 跑一下

循环本身：

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -cp "target/classes:target/test-classes:$(cat target/cp.txt)" cn.codez.pureharness.core.AgentLoopCheck
```

五节：一次工具调用（4 条历史）、并行两个工具（5 条）、工具不存在、参数不是 JSON、死循环保护（`maxRounds=3` 之后历史 7 条）。每节都把历史逐条打印出来——那是 Agent 真正在做的事。

压缩：

```bash
java -cp "target/classes:target/test-classes:$(cat target/cp.txt)" cn.codez.pureharness.core.CompactorCheck
```

六节：token 估算、该不该压（含防抖）、压缩后的结构、**切点落在 tool 上必须回退**、摘要失败抛异常且不动原历史、AgentLoop 层压缩失败后历史保持原样。

两个自检都不联网——`MockChatModel` 排队剧本，摘要调用也走 Mock。想接真模型看完整效果，把阈值调低，几轮就能看到压缩：

```bash
PUREHARNESS_COMPACT_THRESHOLD=2000 PUREHARNESS_COMPACT_KEEP=4 mvn -q compile exec:java
```

终端会打 `⚠ 上下文压缩：N 条 → M 条`。加上 `-Dexec.args="--trace"` 还能看到每轮报文——那时你会发现 `messages` 真的变短了，而 `tools` 一个字节都没变。

# 10 · 上下文拆解：把 token 账算清楚

压缩是“窗口快满了怎么办”；拆解是“钱到底花在哪”。
`/context` 做的是后者：把下一次请求的 token 按资产类别拆开。

## 架构图

```text
┌─────────────────────┐          ┌──────────────────────────────┐
│ CLI                 │          │ Web                          │
│ /context            │          │ GET /api/sessions/{id}/context│
└──────────┬──────────┘          └──────────────┬───────────────┘
           │                                    │
           └───────────────┬────────────────────┘
                           ▼
                  ┌──────────────────┐
                  │ ContextReport    │
                  │ .of(...)         │
                  └────────┬─────────┘
                           │
      ┌────────────┬───────┼────────────┬──────────────┐
      ▼            ▼       ▼            ▼              ▼
  history      toolSchemas skillSection lastUsage   ModelConfig
  (messages)   (JSON)      (L1 text)    (cached)    (window/threshold)
      │            │            │           │              │
      ▼            ▼            ▼           ▼              ▼
  user/asst/tool  tools[]    skills     cache hit     used/remaining
      │
      ▼
  ┌──────────────────────────────────────────────┐
  │ system / tools / skills / toolResults /      │
  │ conversation + rounds + tools + cache        │
  └──────────────────────────────────────────────┘
```

## 时序图

```text
CLI/Web        Main/WebServer      SessionRuntime       ContextReport        TokenEstimator
  │                  │                    │                   │                   │
  │ /context         │                    │                   │                   │
  │─────────────────►│                    │                   │                   │
  │                  │ contextReport()    │                   │                   │
  │                  │───────────────────►│                   │                   │
  │                  │                    │ of(history,        │                   │
  │                  │                    │    toolSchemas,    │                   │
  │                  │                    │    skillSection,   │                   │
  │                  │                    │    lastUsage,      │                   │
  │                  │                    │    window,         │                   │
  │                  │                    │    threshold)      │                   │
  │                  │                    │──────────────────►│                   │
  │                  │                    │                   │ estimate(text)     │
  │                  │                    │                   │──────────────────►│
  │                  │                    │                   │◄──────────────────│
  │                  │                    │                   │                   │
  │                  │                    │                   │ 1. 拆 system      │
  │                  │                    │                   │    - 摘要标记      │
  │                  │                    │                   │    - 技能 L1       │
  │                  │                    │                   │ 2. 拆 tool schema  │
  │                  │                    │                   │ 3. 建 tool_call_id │
  │                  │                    │                   │    → tool name     │
  │                  │                    │                   │ 4. 按 role/轮次    │
  │                  │                    │                   │    归桶            │
  │                  │                    │                   │ 5. 算剩余/缓存     │
  │                  │                    │                   │                   │
  │                  │                    │◄──────────────────│                   │
  │                  │◄───────────────────│                   │                   │
  │                  │                    │                   │                   │
  │◄─────────────────│                    │                   │                   │
  │  CLI: render()   │                    │                   │                   │
  │  Web: toMap()    │                    │                   │                   │
```

## 五类资产 + 剩余空间

| 类别 | 数据来源 | 归类规则 |
|---|---|---|
| 系统提示词 | 第一条 system | 去掉技能 L1、压缩摘要后的基础提示 |
| 工具 | `ToolRegistry.schemas()` | 每个 function schema 单独序列化后估 |
| 技能 | L1 + `skill_*` 工具返回 | `skill_view` / `skill_read` 的返回归这里 |
| 工具结果 | 其它 `role=tool` | 按 `tool_call_id` 映射回工具名 |
| 会话内容 | user + assistant | assistant 的 `tool_calls.arguments` 也算这里 |
| 剩余空间 | `contextWindow - used` | 补集，不算进已用 |

## 三个关键边界

**1. 工具 schema 不在 messages 里**

它是请求的独立字段。只统计 history 会漏掉这块固定成本。

**2. 摘要在 system 里**

`Compactor` 把摘要拼进第一条 system，并用 `【更早对话的摘要】` 标记。
拆解先按标记切出摘要，再按 `可用技能（先看描述` 切出 L1。

**3. 技能正文归“技能”，不归“工具结果”**

`skill_view` 的返回虽然是 tool result，但它是提示词资源。按工具名重分类，
否则“技能”这一类永远是 0。

## 缓存与窗口

- `contextWindow` 是模型窗口容量：优先读 `pureharness.context-window`，
  没配就从网关 `/v1/models` 的 `context_length` 自动探测，查不到才用 128000
- `compactThreshold` 是主动压缩阈值：优先读 `pureharness.compact-threshold`，
  没配就按窗口的 80% 计算（1M 模型约 839K 才压缩）
- 两者必须分开显示：30K / 1M 很健康，但压缩阈值如果还是 32K 就会白白洗掉上下文

缓存字段按厂商变体解析：

```text
OpenAI:        prompt_tokens_details.cached_tokens
DeepSeek:      prompt_cache_hit_tokens
Anthropic 风格: cache_read_input_tokens
```

命中率 = `cachedTokens / promptTokens`。网关没上报就显示“未上报”，不猜。

## 自检

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
CP="target/classes:target/test-classes:$(cat target/cp.txt)"
java -cp "$CP" cn.codez.pureharness.core.ContextCheck
```

`ContextCheck` 覆盖 30 条断言：

- 五类相加 = used（不重不漏）
- system 拆分摘要 / 技能 L1
- 工具 schema 独立
- `skill_view` 结果归“技能”
- 按轮次 / 按工具
- 缓存命中率与多厂商字段
- 空历史、没有 system 的容错

## 一句话

> **拆解不是压缩，是把每个 token 不重不漏地归到一个桶里；压缩只是看到桶之后的一种动作。**

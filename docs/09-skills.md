# 09 · Skills：把提示词当资源按需加载

MCP 接的是**外部动作**（查 GitHub、读数据库、发消息）。
Skills 接的是**流程和知识**（怎么 review、怎么写周报、内部规范）。

它俩不冲突：技能正文里可以直接写“用 `mcp__github__search` 查 PR”。

## 核心：渐进式披露

一个技能包最小就是一个目录 + 一个 `SKILL.md`：

```text
skills/
└── code-review/
    ├── SKILL.md
    └── references/
        └── checklist.md
```

`SKILL.md`：

```markdown
---
name: code-review
description: 审查代码变更，按严重程度给出问题清单。用户说 review、评审时使用。
triggers: [review, 评审, 检查设计]
---

# 代码评审

1. 先看 git diff，按文件分组
2. 需要更细的检查项时，读 references/checklist.md
3. 输出按 严重 / 警告 / 建议 三档
```

三层加载：

| 层 | 内容 | 什么时候进上下文 | 成本 |
|---|---|---|---|
| **L1** | `name + description + triggers` | 会话开始时进 system prompt | 20-50 token/技能 |
| **L2** | `SKILL.md` 正文 | 模型调 `skill_view` 时 | 几百～几千 token |
| **L3** | `references/`、`scripts/` | 模型调 `skill_read` 时 | 按文件大小 |

不相关的技能正文永远不占窗口。

## pureharness 里的结构

```text
src/main/java/cn/codez/pureharness/core/skills/
├── Skill.java           name / description / triggers / body / dir
├── SkillRegistry.java   扫描目录、解析 frontmatter、manifest、读正文/附件
├── SkillListTool.java   skills_list
├── SkillViewTool.java   skill_view（L2）
└── SkillReadTool.java   skill_read（L3）
```

`SkillRegistry.manifest()` 只吐 L1：

```java
for (Skill skill : skills) {
    out.append("- ").append(skill.name()).append(": ")
       .append(clip(skill.description(), 160));
}
```

注意它**永远不碰 `skill.body()`**。正文只有 `SkillViewTool` 调 `registry.require(name)` 后才返回。

## 会话开始时注入 L1

CLI 在 `Main.ensureSystem`，Web 在 `SessionRuntime.ensureSystem`：

```java
String system = basePrompt + skills.promptSection();
```

`promptSection()` 长这样：

```text
可用技能（先看描述；需要时用 skill_view 加载完整说明）：
- code-review: 审查代码变更，按严重程度给出问题清单。（触发：review/评审/检查设计）
- report: 生成结构化周报。（触发：周报/报告）
```

两个细节：

- **老会话恢复时也要替换第一条 system**，否则磁盘上的旧会话看不到新技能
- manifest 只包含元数据，所以 system 前缀稳定，prompt cache 不会被正文污染

## 工具只是加载器

`skill_view` 不是“执行技能”，它只把正文作为 tool result 回填：

```java
public String execute(Map<String, Object> args) {
    Skill skill = registry.require(Args.require(args, "name"));
    return skill.body() + "\n\n可用附件：\n" + registry.files(skill);
}
```

模型看到 L1 清单 → 判断相关 → 调 `skill_view` → 读正文 → 按正文继续调别的工具。
正文里说“读 `references/checklist.md`”，模型才会调 `skill_read`。

这三个工具的风险都是 `LOW`，不打扰审批。

## 为什么不用触发词自动注入正文

toyharness 的做法是 `Skills.match(input)`，命中触发词就把正文直接塞进上下文。
能跑，但：

- 触发词误命中，白烧 token
- 一轮只能命中一个技能，复杂任务会漏
- 模型没有“我要不要读”的决定权

所以 pureharness 只把 `triggers` 写进 L1 清单当提示，**加载由模型决定**。
`SkillRegistry.match()` 还留着，但主流程不用它。

## 路径沙箱

`skill_read` 和 `Workspace` 用同一套逻辑：

```java
Path base = skill.dir().toAbsolutePath().normalize();
Path file = base.resolve(relativePath).normalize();
if (!file.startsWith(base)) {
    throw new IllegalArgumentException("路径超出技能目录：" + relativePath);
}
```

否则模型一句 `../../.ssh/id_rsa` 就把技能加载器变成任意文件读取。

另外还限制：

- 单文件最多 300KB
- 扁平 `skills/*.md` 没有附件目录，不能 `skill_read`
- 只允许读技能目录内的普通文件

## 接进三个地方

- **CLI**：`Main` 加载 `workspace/skills`，注册三个工具，`/skills` 看 L1 清单
- **Web**：`WebServer` 加载一次，每个 `SessionRuntime` 注册工具；`/api/config` 返回技能名
- **子代理**：`SubAgentTool.extraTools` 把 MCP 工具和技能工具一起注入；只读模式不注入

子代理每次任务重建工具集，所以技能清单和 MCP 的 `tools/list_changed` 都能在下次任务生效。

## 自检

```bash
mvn -q clean test-compile
mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
CP="target/classes:target/test-classes:$(cat target/cp.txt)"
java -cp "$CP" cn.codez.pureharness.core.skills.SkillsCheck
```

`SkillsCheck` 覆盖 28 条断言：

- L1 manifest 含名称/描述/触发词，**不含正文**
- `skill_view` 返回正文和附件清单，不返回附件内容
- `skill_read` 能读 `references/checklist.md`
- `../../secret.md` 被路径沙箱拦住
- 扁平技能不能读附件
- 缺技能 / 缺附件 / 空目录 / 缺目录的容错
- `skills_list` / `skill_view` / `skill_read` 三个工具都注册

## 还没做

- 技能热加载（改 `SKILL.md` 后要重启）
- `skill_run` 执行 `scripts/`（需要审批 + 沙箱，第一版只读）
- Web 技能面板（当前 `/api/config` 已返回技能名，UI 还没展示）
- 从远程仓库安装技能包
- 技能版本与依赖管理

## 一句话

> **L1 常驻、L2 按需、L3 再按需；工具只是加载器，真正执行的是模型。**

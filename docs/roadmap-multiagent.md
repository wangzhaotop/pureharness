# 多 Agent 协作开发路线

> 目标：把 pureharness 从“手搓 Agent 实验台”推进成日常工作流可用的本地 Agent Harness。
> 原则：先补体验，再做项目隔离，最后加自动化和可视化。

## 实现进度（2026-12-12）

- [x] Wave 1：工具重试、设置面板、会话重命名/置顶/导出
- [x] Phase 2：项目 / 工作空间
- [x] Phase 3：AGENTS.md + Skills 面板 + MCP 管理面板
- [x] Phase 4：Plan / TODO 视图 + 成本面板
- [ ] Phase 5：打磨

## 当前已完成（Wave 1）

- **工具级重试**：`RetryingTool` 只包装 `web_fetch` 等只读网络工具，网络超时/429/5xx 自动重试 3 次（300ms/600ms 退避），写操作永不自动重试。自检 `ToolRetryCheck` 31/31。
- **设置面板**：Sidebar 齿轮打开，展示模型、工作区、上下文窗口、压缩阈值；可切换审批档位、压缩阈值、主题。前端 TypeScript 通过。
- **会话管理**：支持重命名、置顶/取消置顶、导出 Markdown/JSON；保持原有删除与切换。`SessionCheck` 51/51、`WebCheck` 51/51。

## 协作原则

1. **每个 Wave 先定 API 契约**：先由 Product Manager/架构 agent 写接口和验收标准，再并行开发。
2. **文件所有权隔离**：同一时间一个 agent 只拥有一组文件，禁止跨范围改动；共享文件（`App.tsx`、`Sidebar.tsx`、`WebServer.java`）只由一个集成 agent 负责合并。
3. **并行粒度**：后端 / 前端 / 测试三条线并行；核心协议和 UI 集成最后收口。
4. **每个 Wave 的验收**：`mvn test-compile` + 全部 `*Check` + `npm run build` + 浏览器 smoke test（新建/切换/删除/设置/核心新功能）。

## Phase 2：项目与工作空间（最高优先级）

**目标**：像 Codex 的根项目一样，支持多个项目；每个项目有自己的根目录、会话、AGENTS.md、技能和 MCP 配置。

**核心设计**

- 新增 `Project`：`id / name / rootPath / createdAt / lastOpenedAt`。
- 新增 `ProjectStore`：默认存 `~/.pureharness/projects.json`；首次启动把当前工作区注册为默认项目。
- 会话归属项目：`Session` 增加 `projectId`；旧会话自动归入默认项目（迁移时保留原文件）。
- `Workspace` 按项目创建；`SessionRuntime`、工具注册表、MCP/Skills 都以项目根目录为边界。
- API 草案：
  - `GET /api/projects`
  - `POST /api/projects` `{name, rootPath}`（服务端创建目录）
  - `POST /api/projects/{id}/open`
  - `GET /api/projects/{id}/sessions`
  - `POST /api/projects/{id}/sessions`
- UI：
  - Sidebar 顶部项目切换器（当前项目 + 最近项目 + 新建项目）
  - 新建项目弹窗：名称 + 根目录路径
  - 切换项目后刷新会话列表、工作区、技能/MCP 状态

**Agent 分工**

- Product Manager：项目模型、迁移策略、API 契约、验收标准
- Backend Developer：Project/ProjectStore、Session.projectId、Workspace 切换、WebServer 路由
- Frontend Developer：Sidebar 项目切换器、新建项目弹窗、切换后的全局状态刷新
- Evaluator：多项目隔离、旧会话兼容、路径越界和切换并发测试

**验收**：两个项目相同文件名互不影响；切项目不串会话；旧会话出现在默认项目；项目根目录之外的读写仍被 Workspace 拦截。

## Phase 3：记忆、技能、MCP（可并行）

### 3A 项目级记忆 AGENTS.md

- 项目根目录读取 `AGENTS.md`（可选 `AGENTS.local.md`），启动/切换项目时注入 system prompt。
- 设置面板显示记忆文件路径和最后修改时间。
- 支持热加载：文件变更后下次请求生效（或手动刷新）。

### 3B 技能面板 + 热加载

**分层（2026-12-12 定稿）**：技能和 MCP 都是「全局 + 项目」两层，不是每个项目各管各的。

| 层 | 技能目录 | MCP 配置 | 作用域 |
|---|---|---|---|
| 全局 | `~/.pureharness/skills/` | `~/.pureharness/mcp.json` | 所有项目共享 |
| 项目 | `<project>/skills/` | `<project>/mcp.json` | 只在这个项目生效 |

- 加载顺序：先全局、后项目，**同名以项目为准**（项目可以覆盖通用规则，不必改名）。
- `SkillRegistry.loadAll(List<Path>)` / `McpManager.loadAll(List<Path>, …)` 是底层实现；
  `ProjectContext` 把全局根和项目根一起传进去。
- `SkillRegistry.scopeOf(skill)` 记录来源（`global` / `project`），
  `McpManager.status()` 的每个 server 带 `scope` 和 `source`。
- 面板按层显示目录，每条技能 / server 上带「全局 / 项目」标记，
  用户一眼能看出改哪个文件。
- `POST /api/skills/reload` 会刷**所有**已缓存项目的技能（全局层共享，只刷当前项目会让别的项目继续用旧清单）。
- 自检 `WebCheck` ⑦b 覆盖：全局技能在当前项目可见、项目同名覆盖全局、换项目后全局技能仍可见。


- `SkillRegistry` 增加 `reload()`，扫描项目 `skills/` 目录。
- API：`GET /api/skills`、`POST /api/skills/reload`。
- UI：设置面板或独立 Skills 面板展示名称、描述、触发词、路径、加载状态。
- 验收：改 `SKILL.md` 后不重启即可在列表和 system prompt 中生效。

### 3C MCP 管理面板

- 复用 `GET /api/mcp` 状态，增加 `POST /api/mcp/reload` / reconnect。
- UI：服务器列表、传输方式、工具数、资源数、连接错误、重连按钮。
- 后续再补 DCR、设备码流程（docs/08 标注未完成的部分）。

## Phase 4：Plan/TODO 与成本面板

### 4A Plan / TODO 视图

- 新增 `todo_write`/`todo_read` 工具（或 harness 状态），Agent 可维护步骤列表。
- SSE 增加 `plan.updated` 事件；右侧/底部面板显示当前步骤、已完成/待办。
- 长任务可显示“计划 → 执行 → 完成”状态。

### 4B 成本面板

- 从 `Usage` 与 `ContextReport` 汇总：prompt / completion / cached / total tokens。
- 按会话、模型、日期聚合；显示缓存命中率和估算费用（可选价格表）。
- UI：设置面板新增“用量”标签页或独立面板。

## Phase 5：打磨

- 会话搜索增强（标题 + 内容 + 项目范围）
- 导出全部会话、备份/恢复 `~/.pureharness`
- 键盘快捷键与命令面板
- 统一 404/500 错误页和 toast
- 文档同步：README、docs/07 UI、docs/08 MCP、docs/09 Skills

## 推荐执行顺序

1. Phase 2 项目/工作空间（先做，影响后续所有路径和存储）
2. Phase 3 三块并行（AGENTS.md / Skills / MCP 文件范围分开）
3. Phase 4 Plan/TODO + 成本面板
4. Phase 5 打磨与文档

> 每个 Phase 开始前先冻结 API 契约；每个 Phase 结束后由 Evaluator 跑全量自检和浏览器 smoke test，再进入下一 Phase。

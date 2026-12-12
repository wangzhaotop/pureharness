# pureharness Web

Vite + React 19 + TypeScript 前端。生产构建直接输出到 `../src/main/resources/web`，由 Java 的 `WebServer` 托管。

```bash
npm install
npm run dev       # http://localhost:5173，/api 代理到 7860
npm run build     # 输出到 src/main/resources/web
```

开发时另开一个终端跑后端：

```bash
cd ..
mvn -q -Pweb compile exec:java
```

主题由 `document.documentElement.dataset.theme` 控制（`light` / `dark`），所有组件共用同一套 CSS 变量。

主要组件：

- `Sidebar`：会话台账、模型状态、主题切换
- `Topbar`：会话标题、运行状态、波形、token
- `MessageList`：用户纸片 / 助手回合 / Loop 脊柱
- `ToolCard`：工具运行中、成功、失败三态
- `ApprovalCard`：审批闸门、diff、快捷键
- `Composer`：输入、审批档位、发送 / 停止
- `SignalPanel`：环形上下文表、事件轨
- `OrbitDiagram`：空状态 Loop 轨道
- `Logo`：品牌标记；`public/favicon.svg` 是同一图形的 favicon 源，`public/icon-*.png` 是 PWA 尺寸

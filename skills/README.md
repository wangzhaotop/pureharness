# Skills

这个目录放技能包。启动时只加载 `name` / `description` / `triggers`（L1），
正文和附件由模型通过 `skill_view` / `skill_read` 按需加载。

标准形态：

```text
skills/
└── code-review/
    ├── SKILL.md          # frontmatter + 指令正文
    └── references/
        └── checklist.md
```

`SKILL.md` 头部：

```yaml
---
name: code-review
description: 审查代码变更，按严重程度给出问题清单。
triggers: [review, 评审, 检查设计]
---
```

也可以放扁平的 `skills/report.md`，但没有附件目录。

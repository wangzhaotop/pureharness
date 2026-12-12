export type SessionItem = {
	id: string;
	title: string;
	meta: string;
	active?: boolean;
};

export type SessionGroup = {
	label: string;
	items: SessionItem[];
};

export const sessionGroups: SessionGroup[] = [
	{
		label: "今天",
		items: [
			{
				id: "20261211-213045",
				title: "统计 llm 包代码量",
				meta: "22:14 · 10 条",
				active: true,
			},
			{
				id: "20261211-210612",
				title: "AgentLoop 第 4 步",
				meta: "21:06 · 18 条",
			},
		],
	},
	{
		label: "昨天",
		items: [
			{
				id: "20261210-234112",
				title: "给 FsWriteTool 加审批",
				meta: "23:41 · 26 条",
			},
			{
				id: "20261210-201208",
				title: "SSE 分片聚合逻辑",
				meta: "20:12 · 12 条",
			},
		],
	},
	{
		label: "更早",
		items: [
			{
				id: "20261209-164530",
				title: "压缩阈值调到 8k",
				meta: "16:45 · 31 条",
			},
			{
				id: "20261208-103814",
				title: "子代理的上下文隔离",
				meta: "10:38 · 9 条",
			},
		],
	},
];

export type RunEvent = {
	time: string;
	kind: "round" | "tool" | "answer" | "approval";
	text: string;
	state?: "done" | "live" | "wait";
};

export const runEvents: RunEvent[] = [
	{ time: "22:14:06", kind: "round", text: "第 1 轮开始 · 10 条历史", state: "done" },
	{ time: "22:14:06", kind: "tool", text: "fs_read 失败 · 目标是目录", state: "done" },
	{ time: "22:14:07", kind: "tool", text: "run_command 完成 · 214ms", state: "done" },
	{ time: "22:14:10", kind: "answer", text: "回答完成 · 1,284 tokens", state: "done" },
	{ time: "22:15:21", kind: "round", text: "第 2 轮开始 · 14 条历史", state: "done" },
	{ time: "22:15:22", kind: "tool", text: "fs_grep 完成 · 41ms", state: "done" },
	{ time: "22:15:22", kind: "tool", text: "fs_read 运行中 · 已用 4.2s", state: "live" },
];

export const approvalEvents: RunEvent[] = [
	{ time: "22:16:02", kind: "round", text: "第 2 轮开始 · 16 条历史", state: "done" },
	{ time: "22:16:03", kind: "tool", text: "fs_glob 完成 · 22ms", state: "done" },
	{ time: "22:16:05", kind: "approval", text: "fs_write 等待批准 · 00:12", state: "wait" },
];

export const sessionTitles = [
	"统计 llm 包代码量",
	"AgentLoop 第 4 步",
	"给 FsWriteTool 加审批",
	"SSE 分片聚合逻辑",
	"压缩阈值调到 8k",
	"子代理的上下文隔离",
];

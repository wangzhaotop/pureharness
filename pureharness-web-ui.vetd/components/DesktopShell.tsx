import type { ReactNode } from "react";
import { RunInspector } from "./RunInspector";
import { SessionSidebar } from "./SessionSidebar";

export function DesktopShell({
	children,
	inspector = "running",
}: {
	children: ReactNode;
	inspector?: "running" | "approval" | "idle";
}) {
	return (
		<div className="relative flex h-full w-full overflow-hidden bg-surface text-surface-foreground">
			<div className="ph-grain pointer-events-none absolute inset-0 opacity-[0.035]" />
			<SessionSidebar />
			<main className="relative flex min-w-0 flex-1 flex-col">{children}</main>
			<RunInspector mode={inspector} />
		</div>
	);
}

export function WorkspaceHeader({
	title,
	sessionId,
	meta,
	state = "running",
	status,
}: {
	title: string;
	sessionId: string;
	meta: string;
	state?: "running" | "approval" | "idle";
	status: string;
}) {
	const dot =
		state === "running"
			? "bg-primary animate-breathe"
			: state === "approval"
				? "bg-primary animate-breathe"
				: "bg-success";
	return (
		<header className="flex h-16 shrink-0 items-center justify-between border-b border-line px-8">
			<div className="min-w-0">
				<h1 className="truncate font-display text-[17px] font-medium tracking-tight">{title}</h1>
				<div className="mt-0.5 flex items-center gap-2 font-mono text-[11px] text-faint">
					<span>{sessionId}</span>
					<span className="text-line">/</span>
					<span>{meta}</span>
				</div>
			</div>
			<div className="flex items-center gap-2">
				<div className="flex h-7 items-center gap-2 rounded-[6px] border border-line bg-panel px-2.5">
					<span className={`size-1.5 rounded-full ${dot}`} />
					<span className="text-[11px] text-muted">{status}</span>
				</div>
				<button className="flex h-7 items-center gap-1.5 rounded-[6px] px-2 text-[11px] text-muted hover:bg-raised">
					<span className="icon-[lucide--activity] size-3.5" />
					报文
				</button>
				<button className="flex size-7 items-center justify-center rounded-[6px] text-muted hover:bg-raised">
					<span className="icon-[lucide--panel-right] size-4" />
				</button>
			</div>
		</header>
	);
}

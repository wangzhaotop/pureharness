import type { ReactNode } from "react";
import { LightSidebar } from "./LightSidebar";
import { SignalPanel } from "./SignalPanel";

export function LightShell({
	children,
	mode = "running",
}: {
	children: ReactNode;
	mode?: "running" | "approval" | "idle";
}) {
	return (
		<div className="relative flex h-full w-full overflow-hidden bg-surface text-surface-foreground">
			<div className="ph-grid pointer-events-none absolute inset-0 opacity-45" />
			<div className="ph-aura pointer-events-none absolute inset-0" />
			<LightSidebar />
			<main className="relative flex min-w-0 flex-1 flex-col bg-surface/55">{children}</main>
			<SignalPanel mode={mode} />
		</div>
	);
}

export function LightHeader({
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
	const live = state !== "idle";
	return (
		<header className="flex h-14 shrink-0 items-center justify-between border-b border-line px-6">
			<div className="flex min-w-0 items-baseline gap-3">
				<h1 className="truncate font-display text-[18px] font-semibold tracking-tight">{title}</h1>
				<span className="hidden shrink-0 font-mono text-[11px] text-faint md:block">
					{sessionId} / {meta}
				</span>
			</div>
			<div className="flex shrink-0 items-center gap-3">
				<div className="flex items-center gap-1.5 font-mono text-[11px] text-primary">
					<span className={`size-1.5 rounded-full bg-primary ${live ? "animate-breathe" : ""}`} />
					{status}
				</div>
				<div className="flex h-3 items-end gap-[2px]" aria-hidden="true">
					{[3, 6, 9, 5, 11, 7, 4].map((height, index) => (
						<span
							key={index}
							className="w-[2px] animate-wave rounded-full bg-primary/45"
							style={{ height: `${height}px`, animationDelay: `${index * 90}ms` }}
						/>
					))}
				</div>
				<div className="flex h-7 items-center gap-1.5 rounded-[5px] border border-line bg-raised px-2">
					<span className="font-mono text-[11px] tabular-nums text-muted">3,812</span>
					<span className="font-mono text-[11px] text-faint">/ 32k</span>
				</div>
				<button className="flex size-7 items-center justify-center rounded-[5px] text-muted hover:bg-raised">
					<span className="icon-[lucide--activity] size-4" />
				</button>
			</div>
		</header>
	);
}

import type { ReactNode } from "react";

type ToolStatus = "success" | "running" | "error";

const toolIcon: Record<string, string> = {
	fs_glob: "icon-[lucide--folder-search]",
	fs_grep: "icon-[lucide--search]",
	fs_read: "icon-[lucide--file-code]",
	fs_write: "icon-[lucide--file-plus]",
	run_command: "icon-[lucide--terminal]",
	calculator: "icon-[lucide--calculator]",
	get_time: "icon-[lucide--clock]",
};

export function ToolCard({
	name,
	args,
	status,
	duration,
	open = false,
	children,
}: {
	name: string;
	args: string;
	status: ToolStatus;
	duration: string;
	open?: boolean;
	children?: ReactNode;
}) {
	const border =
		status === "running" ? "border-primary/35" : status === "error" ? "border-danger/30" : "border-line";
	return (
		<div className={`relative overflow-hidden rounded-[10px] border ${border} bg-panel/75`}>
			{status === "running" ? (
				<div className="absolute inset-x-0 top-0 h-px overflow-hidden bg-primary/15">
					<div className="h-px w-1/3 animate-scan bg-primary" />
				</div>
			) : null}
			<div className="flex h-10 items-center gap-2 px-3">
				<span className={`${toolIcon[name] ?? "icon-[lucide--wrench]"} size-3.5 shrink-0 text-muted`} />
				<span className="shrink-0 font-mono text-[11.5px] text-surface-foreground">{name}</span>
				<span className="min-w-0 truncate font-mono text-[11px] text-faint">{args}</span>
				<div className="ml-auto flex shrink-0 items-center gap-1.5">
					{status === "running" ? (
						<>
							<span className="icon-[lucide--loader-circle] size-3 animate-spin text-primary" />
							<span className="text-[11px] text-primary">运行中</span>
						</>
					) : status === "error" ? (
						<>
							<span className="icon-[lucide--x] size-3 text-danger" />
							<span className="text-[11px] text-danger">失败</span>
						</>
					) : (
						<>
							<span className="icon-[lucide--check] size-3 text-success" />
							<span className="font-mono text-[11px] tabular-nums text-faint">{duration}</span>
						</>
					)}
					<span className={`${open ? "icon-[lucide--chevron-down]" : "icon-[lucide--chevron-right]"} size-3 text-faint`} />
				</div>
			</div>
			{open && children ? (
				<div className="border-t border-line/60 bg-surface/45 px-3 py-2.5 font-mono text-[11px] leading-[18px] text-muted">
					{children}
				</div>
			) : null}
		</div>
	);
}

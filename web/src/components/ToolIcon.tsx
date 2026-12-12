import {
  Calculator,
  Clock,
  FileCode2,
  FilePenLine,
  FilePlus2,
  FolderSearch,
  Globe,
  Orbit,
  Search,
  Terminal,
  Wrench,
} from "lucide-react";

export function ToolIcon({ name, size = 14 }: { name: string; size?: number }) {
  switch (name) {
    case "fs_glob":
      return <FolderSearch size={size} />;
    case "fs_grep":
      return <Search size={size} />;
    case "fs_read":
      return <FileCode2 size={size} />;
    case "fs_write":
      return <FilePlus2 size={size} />;
    case "fs_edit":
      return <FilePenLine size={size} />;
    case "web_fetch":
      return <Globe size={size} />;
    case "run_command":
      return <Terminal size={size} />;
    case "calculator":
      return <Calculator size={size} />;
    case "get_time":
      return <Clock size={size} />;
    case "subagent":
      return <Orbit size={size} />;
    default:
      return <Wrench size={size} />;
  }
}

package cn.codez.pureharness.web;

import cn.codez.pureharness.core.Project;
import cn.codez.pureharness.core.ProjectMemory;
import cn.codez.pureharness.core.Workspace;
import cn.codez.pureharness.core.skills.SkillRegistry;
import cn.codez.pureharness.llm.ChatModel;
import cn.codez.pureharness.mcp.McpManager;
import cn.codez.pureharness.mcp.ModelSamplingHandler;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 一个项目的运行时底座：{@link Workspace} + {@link McpManager} + {@link SkillRegistry}。
 * <p>
 * <b>为什么单独一层</b>：这三样东西都是"项目级"的，而且都是**有代价**的资源——
 * {@code McpManager} 会拉起子进程、{@code SkillRegistry} 要扫目录。所以不能每个会话建一份，
 * 也不能全局只建一份（那就退回单工作区了）。按项目缓存、切项目时复用，正好。
 * <p>
 * <b>边界怎么定的</b>：{@code rootPath} 是唯一入口，{@code mcp.json} 和 {@code skills/}
 * 都从它派生，{@link Workspace} 也拿它当沙箱根。项目之间因此天然隔离——
 * 同名文件不会串，{@code ../} 也翻不出去。
 * <p>
 * 这里只管"建资源"，不管 HTTP。路由在 {@link WebServer}，避免上下文跟着协议变。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
final class ProjectContext implements AutoCloseable {

    private final Project project;
    private final Workspace workspace;
    private final McpManager mcp;
    private final SkillRegistry skills;
    private final ProjectMemory memory;

    /**
     * 按项目根目录建上下文。
     * <p>
     * 配置缺失都是合法的：没有 {@code mcp.json} 就是"这个项目不用 MCP"，
     * 没有 {@code skills/} 就是"没有技能"，两个加载器自己会返回空集合。
     *
     * @param project 项目
     * @param model   宿主模型，MCP sampling 请求要拿它跑补全
     */
    ProjectContext(Project project, ChatModel model) {
        this(project, model, defaultGlobalRoot());
    }

    /**
     * @param globalRoot 全局配置目录（{@code ~/.pureharness}）。里面可以放
     *                   {@code skills/} 和 {@code mcp.json}，所有项目共享；
     *                   项目根目录下的同名内容会覆盖它。{@code null} 表示用默认位置
     */
    ProjectContext(Project project, ChatModel model, Path globalRoot) {
        if (project == null) {
            throw new IllegalArgumentException("project 不能为空");
        }
        this.project = project;
        this.workspace = new Workspace(project.rootPath());

        Path global = (globalRoot == null ? defaultGlobalRoot() : globalRoot)
                .toAbsolutePath().normalize();
        Path projectSkills = workspace.root().resolve("skills");
        Path projectMcp = workspace.root().resolve("mcp.json");

        // 技能：全局在前、项目在后；同名技能以项目里的为准
        List<Path> skillRoots = new ArrayList<>();
        skillRoots.add(global.resolve("skills"));
        skillRoots.add(projectSkills);
        this.skills = SkillRegistry.loadAll(skillRoots);

        // MCP：同样两层，项目 mcp.json 覆盖全局 mcp.json 的同名 server
        List<Path> mcpConfigs = new ArrayList<>();
        mcpConfigs.add(global.resolve("mcp.json"));
        mcpConfigs.add(projectMcp);
        this.mcp = McpManager.loadAll(mcpConfigs, new ModelSamplingHandler(model));

        // 记忆不用 load：ProjectMemory 每次调用都现读盘，构造只是记下根目录
        this.memory = new ProjectMemory(workspace.root());
    }

    /** {@code ~/.pureharness}：全局技能与全局 MCP 配置的家。 */
    static Path defaultGlobalRoot() {
        return Path.of(System.getProperty("user.home"), ".pureharness");
    }

    Project project() {
        return project;
    }

    String projectId() {
        return project.id();
    }

    Workspace workspace() {
        return workspace;
    }

    McpManager mcp() {
        return mcp;
    }

    SkillRegistry skills() {
        return skills;
    }

    /** 项目记忆（{@code AGENTS.local.md} / {@code AGENTS.md}）。 */
    ProjectMemory memory() {
        return memory;
    }

    /** 关掉 MCP 连接（可能挂着子进程）。SkillRegistry 是纯内存的，不需要收尾。 */
    @Override
    public void close() {
        mcp.close();
    }
}

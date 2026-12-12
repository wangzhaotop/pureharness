package cn.codez.pureharness.core;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 项目仓库的验收。重点在四件事：
 * <ol>
 *   <li>第一次启动自动补默认项目，{@code activeProjectId} 指向它</li>
 *   <li>新建项目会真的建目录，并且自动成为当前项目</li>
 *   <li>{@code projects.json} 存盘再读回来，字段一个不差</li>
 *   <li><b>坏文件不让服务起不来</b>——读不出来就退回空表再补默认项目</li>
 * </ol>
 * <p>
 * 全程离线、不联网、不要 API Key；数据写临时目录，不碰 {@code ~/.pureharness}。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-13
 */
public final class ProjectCheck {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static int passed;
    private static int failed;

    private ProjectCheck() {
    }

    public static void main(String[] args) throws IOException {
        System.out.println("ProjectCheck —— 项目仓库：默认项目 / 新建切换 / 落盘往返 / 坏文件容错");

        Path temp = Files.createTempDirectory("pureharness-project-check");
        System.out.println("临时目录：" + temp);

        try {
            defaultProject(temp);
            createAndOpen(temp);
            jsonRoundTrip(temp);
            brokenFile(temp);
            missingFields(temp);
        } finally {
            deleteTree(temp);
        }

        System.out.println();
        System.out.println("结果：" + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ========== ① 首次启动补默认项目 ==========
    private static void defaultProject(Path temp) {
        System.out.println();
        System.out.println("① 首次启动：自动注册默认项目");
        Path file = temp.resolve("first").resolve("projects.json");
        Path workspace = temp.resolve("first").resolve("my-workspace");
        createDirs(workspace);

        ProjectStore store = new ProjectStore(file);
        check("第一次打开时列表是空的", store.list().isEmpty());
        check("没有 active", store.activeProjectId() == null);

        store.ensureDefault(workspace);
        List<Project> all = store.list();
        check("ensureDefault 之后有一个项目", all.size() == 1);

        Project only = all.get(0);
        System.out.println("   默认项目：" + only);
        check("默认项目 id 是 default", Project.DEFAULT_ID.equals(only.id()));
        check("名字取根目录末级名", "my-workspace".equals(only.name()));
        check("根目录是绝对路径", only.rootPath().isAbsolute());
        check("根目录对得上", workspace.toAbsolutePath().normalize().equals(only.rootPath()));
        check("isDefault 为 true", only.isDefault());
        check("createdAt 有值", only.createdAt() > 0);
        check("lastOpenedAt 兜底为 createdAt", only.lastOpenedAt() == only.createdAt());

        check("activeProjectId 指向 default", Project.DEFAULT_ID.equals(store.activeProjectId()));
        check("active() 拿得到项目", store.active() != null
                && Project.DEFAULT_ID.equals(store.active().id()));
        check("get(default) 拿得到项目", store.get(Project.DEFAULT_ID) != null);
        check("get(不存在) 返回 null", store.get("p_nope") == null);

        check("ensureDefault 顺手落盘了", Files.isRegularFile(file));
        check("临时文件没留下", !Files.exists(file.resolveSibling("projects.json.tmp")));

        // 再 ensureDefault 一次不应该重复添加
        store.ensureDefault(workspace);
        check("重复 ensureDefault 不重复添加", store.list().size() == 1);

        // 换一个启动目录重开：默认项目还在，不会被改成新目录
        ProjectStore reopened = new ProjectStore(file);
        reopened.ensureDefault(temp.resolve("another-workspace"));
        check("换启动目录不覆盖已有默认项目", reopened.list().size() == 1);
        check("默认项目根目录没被改",
                workspace.toAbsolutePath().normalize().equals(reopened.active().rootPath()));
        check("重开后 active 还是 default",
                Project.DEFAULT_ID.equals(reopened.activeProjectId()));
    }

    // ========== ② 新建 / 切换 ==========
    private static void createAndOpen(Path temp) {
        System.out.println();
        System.out.println("② 新建项目 + 切换 active");
        Path dir = temp.resolve("second");
        Path workspace = dir.resolve("workspace-a");
        createDirs(workspace);
        ProjectStore store = new ProjectStore(dir.resolve("projects.json"));
        store.ensureDefault(workspace);

        Path newRoot = dir.resolve("nested").resolve("workspace-b");
        check("新建前目录不存在", !Files.exists(newRoot));
        Project created = store.create("第二个项目", newRoot);
        System.out.println("   新建：" + created);
        check("新建项目真的建了目录", Files.isDirectory(newRoot));
        check("id 以 p_ 开头", created.id().startsWith("p_"));
        check("id 不是 default", !created.isDefault());
        check("名字原样保留", "第二个项目".equals(created.name()));
        check("根目录是 normalize 过的绝对路径",
                newRoot.toAbsolutePath().normalize().equals(created.rootPath()));
        check("新建即成为 active", created.id().equals(store.activeProjectId()));
        check("列表里有两个项目", store.list().size() == 2);

        // 切回默认项目
        sleep(5);
        Project opened = store.open(Project.DEFAULT_ID);
        check("open 返回对应项目", Project.DEFAULT_ID.equals(opened.id()));
        check("open 改了 active", Project.DEFAULT_ID.equals(store.activeProjectId()));
        check("open 刷新了 lastOpenedAt", opened.lastOpenedAt() >= created.lastOpenedAt());

        // 再切到新项目，lastOpenedAt 应该继续往前走
        sleep(5);
        Project reopened = store.open(created.id());
        check("切回新项目成功", created.id().equals(store.activeProjectId()));
        check("lastOpenedAt 单调前进", reopened.lastOpenedAt() > opened.lastOpenedAt());

        // 列表排序：非默认的（最近打开的）在前，default 垫底
        List<Project> ordered = store.list();
        check("非默认项目排在 default 前面", created.id().equals(ordered.get(0).id()));
        check("default 排在最后", Project.DEFAULT_ID.equals(ordered.get(ordered.size() - 1).id()));

        // 参数校验
        expectError("空名字新建要报错", () -> store.create("   ", dir.resolve("x")));
        expectError("null 路径新建要报错", () -> store.create("名字", null));
        expectError("open 不存在的项目要报错", () -> store.open("p_nope"));
        check("失败的新建没有污染列表", store.list().size() == 2);

        // 同一目录建两次：目录已存在也不该炸
        Project sameRoot = store.create("同目录再来一个", newRoot);
        check("已存在的目录也能建项目", sameRoot != null);
        check("两次建项目拿到不同 id", !sameRoot.id().equals(created.id()));
    }

    // ========== ③ JSON 往返 ==========
    private static void jsonRoundTrip(Path temp) throws IOException {
        System.out.println();
        System.out.println("③ projects.json 存盘 / 读回");
        Path dir = temp.resolve("third");
        Path workspace = dir.resolve("workspace");
        createDirs(workspace);

        ProjectStore store = new ProjectStore(dir.resolve("projects.json"));
        store.ensureDefault(workspace);
        Project created = store.create("往返项目", dir.resolve("round-trip"));
        long expectedActive = created.lastOpenedAt();

        String raw = Files.readString(dir.resolve("projects.json"));
        System.out.println("   projects.json 前 160 字：" + raw.replaceAll("\\s+", " ").substring(0, 160));

        @SuppressWarnings("unchecked")
        Map<String, Object> wire = MAPPER.readValue(raw, Map.class);
        check("顶层有 activeProjectId", wire.containsKey("activeProjectId"));
        check("顶层有 projects 数组", wire.get("projects") instanceof List);
        check("activeProjectId 是新项目", created.id().equals(wire.get("activeProjectId")));

        ProjectStore reloaded = new ProjectStore(dir.resolve("projects.json"));
        check("读回来 active 一致", created.id().equals(reloaded.activeProjectId()));
        check("读回来项目数一致", reloaded.list().size() == 2);

        Project back = reloaded.get(created.id());
        check("按 id 读得回来", back != null);
        check("name 一致", created.name().equals(back.name()));
        check("rootPath 一致", created.rootPath().equals(back.rootPath()));
        check("createdAt 一致", created.createdAt() == back.createdAt());
        check("lastOpenedAt 一致", expectedActive == back.lastOpenedAt());
        check("lastOpenedAt 不是 1970", back.lastOpenedAt() > 0);

        Project defaultBack = reloaded.get(Project.DEFAULT_ID);
        check("默认项目也在", defaultBack != null && defaultBack.isDefault());
        check("默认项目根目录一致", workspace.toAbsolutePath().normalize()
                .equals(defaultBack.rootPath()));

        // 读回来的对象可以继续用（切项目要落盘）
        reloaded.open(Project.DEFAULT_ID);
        ProjectStore third = new ProjectStore(dir.resolve("projects.json"));
        check("open 之后落盘生效", Project.DEFAULT_ID.equals(third.activeProjectId()));
    }

    // ========== ④ 坏文件容错 ==========
    private static void brokenFile(Path temp) throws IOException {
        System.out.println();
        System.out.println("④ 坏文件：不许把服务带崩");

        Path dir = temp.resolve("broken");
        createDirs(dir);
        Path file = dir.resolve("projects.json");
        Path workspace = dir.resolve("workspace");
        createDirs(workspace);

        // 半截 JSON——写到一半断电的样子
        Files.writeString(file, "{\"activeProjectId\":\"p_x\",\"projects\":[{\"id\":\"p_x\",");
        ProjectStore truncated = new ProjectStore(file);
        check("半截 JSON 不抛异常", true);
        check("半截 JSON 时列表为空", truncated.list().isEmpty());
        truncated.ensureDefault(workspace);
        check("坏文件后补上了默认项目", truncated.list().size() == 1);
        check("坏文件后 active 指向 default",
                Project.DEFAULT_ID.equals(truncated.activeProjectId()));
        check("坏文件被覆盖成合法 JSON",
                Files.readString(file).contains("\"activeProjectId\""));

        // 完全不是 JSON
        Files.writeString(file, "这不是 json，只是用户手滑");
        ProjectStore garbage = new ProjectStore(file);
        check("非 JSON 文件也读得开", garbage.list().isEmpty());
        garbage.ensureDefault(workspace);
        check("非 JSON 文件后也有默认项目", garbage.list().size() == 1);

        // 合法 JSON 但结构不对
        Files.writeString(file, "{\"activeProjectId\":123,\"projects\":\"不是数组\"}");
        ProjectStore wrongShape = new ProjectStore(file);
        check("结构不对时降级为空表", wrongShape.list().isEmpty());
        wrongShape.ensureDefault(workspace);
        check("结构不对时补默认项目", wrongShape.list().size() == 1);

        // 数组里混着坏记录：好的一条要留下
        Files.writeString(file, "{\"activeProjectId\":\"p_keep\",\"projects\":["
                + "{\"id\":\"p_keep\",\"name\":\"好的\",\"rootPath\":\"" + jsonEscape(dir.resolve("keep")) + "\","
                + "\"createdAt\":1000,\"lastOpenedAt\":2000},"
                + "{\"name\":\"没有 id\",\"rootPath\":\"/tmp/x\"},"
                + "{\"id\":\"p_no_path\"},"
                + "\"这甚至不是对象\","
                + "null]}");
        ProjectStore mixed = new ProjectStore(file);
        check("坏记录被跳过，好的留下", mixed.list().size() == 1);
        check("好记录字段完整", mixed.get("p_keep") != null
                && "好的".equals(mixed.get("p_keep").name())
                && mixed.get("p_keep").lastOpenedAt() == 2000);
        check("active 仍指向存在的项目", "p_keep".equals(mixed.activeProjectId()));

        // active 指向一个不存在的项目 → ensureDefault 纠正成 default
        Files.writeString(file, "{\"activeProjectId\":\"p_ghost\",\"projects\":["
                + "{\"id\":\"p_keep\",\"name\":\"好的\",\"rootPath\":\"" + jsonEscape(dir.resolve("keep")) + "\","
                + "\"createdAt\":1000,\"lastOpenedAt\":2000}]}");
        ProjectStore ghost = new ProjectStore(file);
        check("active 指向不存在的项目时先归零", ghost.activeProjectId() == null);
        ghost.ensureDefault(workspace);
        check("ensureDefault 把 active 拉回 default",
                Project.DEFAULT_ID.equals(ghost.activeProjectId()));
        check("原有项目没被删掉", ghost.get("p_keep") != null);
    }

    // ========== ⑤ 字段缺失的兜底 ==========
    private static void missingFields(Path temp) throws IOException {
        System.out.println();
        System.out.println("⑤ 字段缺失：能救的都救回来");
        Path dir = temp.resolve("partial");
        createDirs(dir);
        Path file = dir.resolve("projects.json");
        Path workspace = dir.resolve("workspace");
        createDirs(workspace);

        // 没有 name：拿目录名顶上；没有 lastOpenedAt：退回 createdAt
        Files.writeString(file, "{\"projects\":[{\"id\":\"p_partial\","
                + "\"rootPath\":\"" + jsonEscape(dir.resolve("partial-root")) + "\","
                + "\"createdAt\":12345}]}");
        ProjectStore store = new ProjectStore(file);
        Project partial = store.get("p_partial");
        check("没 name 时用目录名", partial != null && "partial-root".equals(partial.name()));
        check("没 lastOpenedAt 时退回 createdAt", partial != null
                && partial.lastOpenedAt() == 12345);
        check("没 activeProjectId 时为 null", store.activeProjectId() == null);

        store.ensureDefault(workspace);
        check("补默认项目后有两个", store.list().size() == 2);
        check("默认项目排在最后（兜底项不抢位置）",
                Project.DEFAULT_ID.equals(store.list().get(1).id()));
        check("active 指向 default", Project.DEFAULT_ID.equals(store.activeProjectId()));

        // 文件不存在时构造函数也不该炸
        ProjectStore none = new ProjectStore(temp.resolve("nowhere").resolve("projects.json"));
        check("文件不存在时是空表", none.list().isEmpty());
    }

    // ===== 工具方法 =====

    private static void expectError(String label, Runnable action) {
        try {
            action.run();
            check(label, false);
        } catch (RuntimeException e) {
            System.out.println("   " + e.getMessage());
            check(label, true);
        }
    }

    private static String jsonEscape(Path path) {
        return path.toAbsolutePath().normalize().toString().replace("\\", "\\\\");
    }

    private static void createDirs(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录删不掉不影响验收结论，系统会自己回收
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    private static void check(String label, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  ✓ " + label);
        } else {
            failed++;
            System.out.println("  ✗ " + label);
        }
    }
}

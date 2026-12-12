package cn.codez.pureharness.core;

import cn.codez.pureharness.llm.Message;
import cn.codez.pureharness.llm.Usage;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 会话仓库。一个会话一个 {@code .json} 文件，目录默认 {@code ~/.pureharness/sessions/}。
 * <p>
 * <b>为什么落成 JSON 而不是自己发明格式</b>：报文层已经有 {@link Message#toWire()} /
 * {@link Message#fromWire()}，存盘直接复用它，等于把"磁盘格式"和"协议格式"合成一份。
 * 好处是翻文件时看到的就是发出去的报文，肉眼就能对照排查。
 * <p>
 * <b>为什么先写临时文件再改名</b>：直接往目标文件写，写到一半进程被杀，
 * 留下的就是半截 JSON——下次启动加载直接失败，整个会话没了。
 * 改名在同一文件系统内是原子的，所以要么是旧文件，要么是新文件，没有中间态。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class SessionStore {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String SUFFIX = ".json";

    /** 落盘用的临时后缀。不以 .json 结尾，所以 {@link #list()} 不会把它当会话读。 */
    private static final String TEMP_SUFFIX = ".json.tmp";

    private final Path root;

    public SessionStore() {
        this(defaultRoot());
    }

    /**
     * 指定根目录。
     * <p>
     * 自检靠它把数据写进临时目录——验收程序不该往用户真实的
     * {@code ~/.pureharness} 里塞测试数据。
     */
    public SessionStore(Path root) {
        if (root == null) {
            throw new IllegalArgumentException("root 不能为空");
        }
        this.root = root.toAbsolutePath().normalize();
    }

    /** {@code ~/.pureharness/sessions/}。 */
    public static Path defaultRoot() {
        return Path.of(System.getProperty("user.home"), ".pureharness", "sessions");
    }

    public Path root() {
        return root;
    }

    /**
     * 保存（覆盖写）。
     *
     * @throws RuntimeException 磁盘写失败，消息里带完整路径
     */
    public void save(Session session) {
        if (session == null) {
            throw new IllegalArgumentException("session 不能为空");
        }
        Path file = fileOf(session.id());
        Path temp = file.resolveSibling(session.id() + TEMP_SUFFIX);

        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("id", session.id());
        wire.put("createdAt", session.createdAt());
        // title 空着就不写：老文件里"没有 title 字段"和"title 为空"是一回事，没必要落个空串
        if (session.title() != null && !session.title().isBlank()) {
            wire.put("title", session.title());
        }
        // pinned 只在 true 时写：默认 false 不落盘，文件更清爽，也方便人肉翻看
        if (session.pinned()) {
            wire.put("pinned", true);
        }
        // projectId 的落盘规则是三态，不能只用一个"写/不写"表达：
        //   默认项目 → 不写字段（老版本文件里没有它，读回来也按 default 算，两者等价）
        //   具体项目 → 写 id
        //   无项目   → 写空串。这一格是必需的：字段缺失代表"升级前的默认项目"，
        //              想让 null 熬过一次存盘再读回来，就必须留一个和"缺失"不同的标记
        String projectId = session.projectId();
        if (projectId == null) {
            wire.put("projectId", "");
        } else if (!Project.DEFAULT_ID.equals(projectId)) {
            wire.put("projectId", projectId);
        }
        List<Map<String, Object>> messages = new ArrayList<>(session.history().size());
        for (Message message : session.history()) {
            Map<String, Object> item = message.toWire();
            // toWire() 是协议格式，不含 usage。存盘时单独补一份——
            // 这样刷新页面还能看到"那次跑了多少 token"，而报文本身保持干净。
            Usage usage = message.usage();
            if (usage != null && usage.isPresent()) {
                Map<String, Object> usageWire = new LinkedHashMap<>();
                usageWire.put("prompt_tokens", usage.promptTokens());
                usageWire.put("completion_tokens", usage.completionTokens());
                usageWire.put("total_tokens", usage.totalTokens());
                if (usage.cachedTokens() > 0) {
                    usageWire.put("cached_tokens", usage.cachedTokens());
                }
                item.put("usage", usageWire);
            }
            messages.add(item);
        }
        wire.put("messages", messages);

        // 计划清单：空表不落盘。老文件里没有这个字段，读回来也是空表，
        // 所以"没有计划"和"字段缺失"是同一件事，没必要写个空数组进去。
        List<TodoItem> todos = session.todos();
        if (!todos.isEmpty()) {
            List<Map<String, Object>> todoWire = new ArrayList<>(todos.size());
            for (TodoItem todo : todos) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", todo.id());
                item.put("text", todo.text());
                item.put("status", todo.status().wireName());
                todoWire.add(item);
            }
            wire.put("todos", todoWire);
        }

        long now = System.currentTimeMillis();
        try {
            Files.createDirectories(root);
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), wire);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // 写坏了先把临时文件清掉，免得下次 list() 时留下一个孤儿
            deleteQuietly(temp);
            throw new RuntimeException("保存会话失败：" + file + "（" + e.getMessage() + "）", e);
        }
        session.touch(now);
    }

    /**
     * 这个 id 有没有对应的会话文件。
     * <p>
     * 给 Web 路由判断 404 用：直接 {@link #load} 再 catch 也能做，但那会把
     * "文件不存在"和"文件坏了"混成一件事，前者该 404、后者该 500。
     * id 的路径校验仍然走 {@link #fileOf}，非法 id 会抛 IllegalArgumentException。
     */
    public boolean exists(String id) {
        return Files.isRegularFile(fileOf(id));
    }

    /**
     * 按 id 读回一个会话。
     *
     * @throws RuntimeException 文件不存在或者内容坏了
     */
    public Session load(String id) {
        Path file = fileOf(id);
        if (!Files.isRegularFile(file)) {
            throw new RuntimeException("会话不存在：" + id + "（找不到 " + file + "）");
        }
        return read(file);
    }

    /**
     * 所有会话，按修改时间倒序（最近聊过的在最前面）。
     * <p>
     * 单个文件坏了只跳过并喊一声，不让整个列表打不开——用户还要靠它去挑别的会话。
     */
    public List<Session> list() {
        if (!Files.isDirectory(root)) {
            return List.of();   // 一次都没存过，属于正常情况，不是错误
        }
        List<Session> sessions = new ArrayList<>();
        try (Stream<Path> files = Files.list(root)) {
            for (Path file : files.filter(SessionStore::isSessionFile).toList()) {
                try {
                    sessions.add(read(file));
                } catch (RuntimeException e) {
                    System.err.println("[会话] 跳过读不了的文件 " + file.getFileName()
                            + "：" + e.getMessage());
                }
            }
        } catch (IOException e) {
            throw new RuntimeException("列出会话失败：" + root + "（" + e.getMessage() + "）", e);
        }
        // 置顶优先（pinned=true 排前面），同档位内再按修改时间倒序
        sessions.sort(Comparator
                .comparingInt((Session session) -> session.pinned() ? 0 : 1)
                .thenComparing(Comparator.comparingLong(Session::updatedAt).reversed()));
        return sessions;
    }

    /**
     * 全部会话，<b>包含无项目的通用对话</b>，排序规则和 {@link #list()} 完全一致
     * （pinned 优先 + updatedAt 倒序）。
     * <p>
     * 和 {@link #list()} 的区别只有一个：{@code list()} 本来就返回全部（它不按项目筛），
     * 但语义上它是"磁盘上有哪些会话文件"，而这里是"侧边栏要展示的所有会话"——
     * 包括 projectId 为 null 的那些。分开两个名字是为了让调用方读代码时不会想当然：
     * {@code list(projectId)} 才是按项目筛，{@code listAll()} 永远不筛。
     */
    public List<Session> listAll() {
        return list();
    }

    /**
     * 某个项目下的会话，排序规则和 {@link #list()} 一致。
     * <p>
     * 过滤在内存里做而不是按文件名：会话文件名只有 id，不带项目信息，
     * 硬要按目录分就得在升级时搬文件，那会把"旧会话还在原地"这件事搞砸。
     * 会话量是几百个的量级，全读一遍再筛完全够用。
     * <p>
     * <b>无项目的会话不会被 {@code list(null)} 捞到</b>：{@code null} 在这里按
     * {@link Project#DEFAULT_ID} 处理（WebServer 的 activeProjectId 理论上不会 null，
     * 少一层空指针总归是好事）。无项目会话只走 {@link #listAll()} 再按 null 过滤。
     *
     * @param projectId 项目 id；{@code null} / 空白 视作 {@link Project#DEFAULT_ID}
     */
    public List<Session> list(String projectId) {
        String wanted = projectId == null || projectId.isBlank()
                ? Project.DEFAULT_ID
                : projectId.strip();
        List<Session> filtered = new ArrayList<>();
        for (Session session : list()) {
            if (wanted.equals(session.projectId())) {
                filtered.add(session);
            }
        }
        return filtered;
    }

    /**
     * 删除一个会话。只删 {@code sessions/} 下的单个 json 文件，
     * id 仍然走 {@link #fileOf} 的路径校验，不能借删除跳到别的目录。
     */
    public void delete(String id) {
        Path file = fileOf(id);
        try {
            if (!Files.deleteIfExists(file)) {
                throw new RuntimeException("会话不存在：" + id);
            }
        } catch (IOException e) {
            throw new RuntimeException("删除会话失败：" + file + "（" + e.getMessage() + "）", e);
        }
    }

    /**
     * 最近改动过的会话；一个都没有返回 {@code null}。
     * <p>
     * 返回 null 而不是抛异常：第一次启动本来就没有会话，那是正常状态。
     */
    public Session latest() {
        List<Session> sessions = list();
        return sessions.isEmpty() ? null : sessions.get(0);
    }

    /**
     * 造一个新会话（还没落盘，等 {@link #save} 才写文件）。
     * <p>
     * id 精确到秒，同一秒内连按两次 {@code /new} 会撞车——撞了就等过这一秒再取，
     * 免得新会话直接把上一个覆盖掉。等待有上限，时钟被冻住也不会死循环。
     */
    public Session newSession() {
        String id = Session.nowId();
        for (int attempt = 0; attempt < 40 && Files.isRegularFile(fileOf(id)); attempt++) {
            try {
                Thread.sleep(50L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            id = Session.nowId();
        }
        return new Session(id, System.currentTimeMillis());
    }

    // ===== 内部实现 =====

    private Session read(Path file) {
        Map<String, Object> wire;
        try {
            wire = MAPPER.readValue(file.toFile(), new TypeReference<Map<String, Object>>() {
            });
        } catch (IOException e) {
            throw new RuntimeException("读取会话失败：" + file + "（" + e.getMessage() + "）", e);
        }

        String id = text(wire.get("id"));
        if (id == null || id.isBlank()) {
            // 文件里的 id 丢了就以文件名为准——总比整个会话打不开强
            id = stripSuffix(file.getFileName().toString());
        }

        List<Message> history = new ArrayList<>();
        if (wire.get("messages") instanceof List<?> rawMessages) {
            for (Object raw : rawMessages) {
                if (raw instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> messageWire = (Map<String, Object>) map;
                    Message message = Message.fromWire(messageWire);
                    if (message != null) {
                        // 存盘时另存的 usage，读回来挂上（老文件没有这个字段，就是 null）
                        Object rawUsage = messageWire.get("usage");
                        if (rawUsage instanceof Map<?, ?> usageMap) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> usageWire = (Map<String, Object>) usageMap;
                            message = message.withUsage(Usage.fromWire(usageWire));
                        }
                        history.add(message);
                    }
                }
            }
        }

        Session session = new Session(id, number(wire.get("createdAt"), 0L), history);
        // 老文件没有 title / pinned 字段：text() 给 null、bool() 给 false，正好是默认值
        session.setTitle(text(wire.get("title")));
        session.setPinned(bool(wire.get("pinned")));
        // projectId 是三态，判定顺序不能反：
        //   字段缺失（老文件）→ default，等价于升级前"所有会话都在启动目录那个项目里"
        //   字段存在但为空/null → null，即无项目的通用对话
        //   字段存在且有值     → 那个项目
        // 不能直接 setProjectId(text(...))：text() 对缺失也返回 null，
        // 会把老文件误判成"无项目"，让升级前的会话从项目列表里整批消失。
        if (wire.containsKey("projectId")) {
            session.setProjectId(text(wire.get("projectId")));
        } else {
            session.setProjectId(Project.DEFAULT_ID);
        }
        // 老文件没有 todos：读出来就是空表，和"没建过计划"一致
        session.setTodos(readTodos(wire.get("todos")));
        // 修改时间以文件为准：/sessions 排的是"什么时候动过"，不是"什么时候建的"
        session.touch(lastModified(file));
        return session;
    }

    /**
     * 读回计划清单。
     * <p>
     * 坏记录逐条跳过而不是整份作废：清单是"帮助模型别忘事"的辅助信息，
     * 丢一条比整个会话打不开好得多。缺 id 的交给 {@link TodoItem} 的紧凑构造器补。
     */
    private static List<TodoItem> readTodos(Object raw) {
        if (!(raw instanceof List<?> items)) {
            return List.of();
        }
        List<TodoItem> todos = new ArrayList<>(items.size());
        for (Object entry : items) {
            if (entry instanceof Map<?, ?> map) {
                String text = text(map.get("text"));
                if (text == null || text.isBlank()) {
                    continue;   // 没有正文的待办没有意义
                }
                todos.add(new TodoItem(
                        text(map.get("id")),
                        text,
                        TodoItem.Status.parse(map.get("status"))));
            } else if (entry instanceof String text && !text.isBlank()) {
                // 容忍纯字符串写法：["改 A", "改 B"]
                todos.add(new TodoItem(null, text));
            }
        }
        return todos;
    }

    private Path fileOf(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("会话 id 不能为空");
        }
        // id 会从命令行直接进来（/use <id>），带路径分隔符就能跳出 sessions 目录
        if (id.contains("/") || id.contains("\\") || id.contains("..")) {
            throw new IllegalArgumentException("会话 id 不合法：" + id);
        }
        return root.resolve(id + SUFFIX);
    }

    private static boolean isSessionFile(Path file) {
        return Files.isRegularFile(file) && file.getFileName().toString().endsWith(SUFFIX);
    }

    private static long lastModified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            throw new RuntimeException("读取会话修改时间失败：" + file + "（" + e.getMessage() + "）", e);
        }
    }

    private static String stripSuffix(String fileName) {
        return fileName.endsWith(SUFFIX)
                ? fileName.substring(0, fileName.length() - SUFFIX.length())
                : fileName;
    }

    private static String text(Object value) {
        return value instanceof String s ? s : null;
    }

    private static long number(Object value, long fallback) {
        return value instanceof Number n ? n.longValue() : fallback;
    }

    private static boolean bool(Object value) {
        return value instanceof Boolean b && b;
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 临时文件删不掉不影响这次保存的结论，下一次写会覆盖它
        }
    }
}

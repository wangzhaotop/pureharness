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
                item.put("usage", usageWire);
            }
            messages.add(item);
        }
        wire.put("messages", messages);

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
        sessions.sort(Comparator.comparingLong(Session::updatedAt).reversed());
        return sessions;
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
        // 修改时间以文件为准：/sessions 排的是"什么时候动过"，不是"什么时候建的"
        session.touch(lastModified(file));
        return session;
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

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 临时文件删不掉不影响这次保存的结论，下一次写会覆盖它
        }
    }
}

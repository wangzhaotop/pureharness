package cn.codez.pureharness.core;

import java.nio.file.Path;

/**
 * 工作区沙箱。所有文件类工具都被关在这个目录里。
 * <p>
 * <b>为什么需要它</b>：模型会拿到用户随便一句话，然后自己决定读哪个文件。
 * 如果它（或者诱导它的人）说出 {@code ../../../../etc/passwd}，而你不拦，
 * 那就是把整台机器交出去了。
 * <p>
 * 拦的办法很简单：把路径 normalize 之后，检查它是不是还在根目录下面。
 * <pre>
 * /Users/me/project  +  ../../../etc/passwd
 *   → normalize → /Users/etc/passwd
 *   → startsWith(/Users/me/project) 为 false → 拒绝
 * </pre>
 * 注意必须用 {@code normalize()} 之后的路径判断，否则 {@code a/../../b} 这种能绕过去。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-11
 */
public final class Workspace {

    private final Path root;

    public Workspace(Path root) {
        if (root == null) {
            throw new IllegalArgumentException("root 不能为空");
        }
        this.root = root.toAbsolutePath().normalize();
    }

    /** 以进程当前目录为根。 */
    public static Workspace currentDir() {
        return new Workspace(Path.of(System.getProperty("user.dir")));
    }

    public Path root() {
        return root;
    }

    /**
     * 把模型给的路径解析成真实路径，并保证它没跑出根目录。
     *
     * @param path 相对路径（基于根）或绝对路径（必须在根内）
     * @throws IllegalArgumentException 越界
     */
    public Path resolve(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("path 不能为空");
        }
        Path given = Path.of(path);
        Path resolved = (given.isAbsolute() ? given : root.resolve(given)).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException(
                    "路径超出工作区：" + resolved + "（工作区是 " + root + "）");
        }
        return resolved;
    }

    /** 相对路径，日志里看着清爽。 */
    public String relativize(Path path) {
        return root.relativize(path).toString();
    }
}

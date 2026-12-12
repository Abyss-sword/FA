package application.identity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * 工作区目录边界工具（3.4-B A）。
 *
 * <p>身份库中的 {@code workspace.directory} 只保存 {@code workspaces/} 下的单段目录名；
 * 任何绝对路径、父目录跳转、路径分隔符和符号链接逃逸都会在登记/读取时被拒绝，
 * 避免身份库被篡改后把业务读写引到数据根目录之外。</p>
 */
public final class WorkspacePaths {

    public static final String WORKSPACES_DIRECTORY = "workspaces";

    /** 目录名最大长度（避免 Windows 路径超限，也避免异常长的登记值）。 */
    private static final int MAX_DIRECTORY_NAME = 100;

    private WorkspacePaths() {
    }

    /** 数据根目录下的 workspaces 目录（绝对归一化路径）。 */
    public static Path workspacesRoot(Path rootDir) {
        if (rootDir == null) {
            throw new IllegalArgumentException("数据根目录不能为 null");
        }
        return rootDir.toAbsolutePath().normalize().resolve(WORKSPACES_DIRECTORY);
    }

    /**
     * 校验工作区目录名：只允许 {@code workspaces/} 下的单段简单名。
     *
     * <p>拒绝空值、{@code .} / {@code ..}、以点开头的隐藏/保留名、路径分隔符、
     * Windows 盘符/冒号、控制字符、绝对路径以及多段路径。</p>
     */
    public static String requireDirectoryName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new IllegalArgumentException("工作区目录名不能为空");
        }
        String name = rawName.trim();
        if (name.length() > MAX_DIRECTORY_NAME) {
            throw new IllegalArgumentException("工作区目录名过长：" + name);
        }
        if (".".equals(name) || "..".equals(name)) {
            throw new IllegalArgumentException("工作区目录名非法：" + rawName);
        }
        if (name.charAt(0) == '.') {
            throw new IllegalArgumentException("工作区目录名不能以点开头（保留名）：" + rawName);
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || Character.isISOControl(c)) {
                throw new IllegalArgumentException("工作区目录名不能包含路径分隔符/盘符/控制字符：" + rawName);
            }
        }
        try {
            Path probe = Path.of(name);
            if (probe.isAbsolute() || probe.getNameCount() != 1) {
                throw new IllegalArgumentException("工作区目录名必须是简单名，不能是绝对/多段路径：" + rawName);
            }
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("工作区目录名非法：" + rawName, e);
        }
        return name;
    }

    /** 把身份库中的相对目录名解析为 workspaces 下的绝对路径，并校验不越界。 */
    public static Path resolveWorkspaceDirectory(Path rootDir, String storedDirectory) {
        String name = requireDirectoryName(storedDirectory);
        Path workspacesRoot = workspacesRoot(rootDir).toAbsolutePath().normalize();
        Path resolved = workspacesRoot.resolve(name).toAbsolutePath().normalize();
        if (!resolved.getParent().equals(workspacesRoot)) {
            throw new IllegalArgumentException("工作区目录越界：" + storedDirectory);
        }
        return resolved;
    }

    /** 校验给定目录必须位于 {@code root/workspaces} 下（不要求目录已存在）。 */
    public static Path requireDirectoryUnderRoot(Path rootDir, Path directory) {
        if (directory == null) {
            throw new IllegalArgumentException("工作区目录不能为 null");
        }
        Path workspacesRoot = workspacesRoot(rootDir).toAbsolutePath().normalize();
        Path normalized = directory.toAbsolutePath().normalize();
        if (!normalized.startsWith(workspacesRoot) || normalized.equals(workspacesRoot)) {
            throw new IllegalArgumentException("工作区目录必须位于 " + workspacesRoot + " 下：" + normalized);
        }
        if (normalized.getParent() == null || !normalized.getParent().equals(workspacesRoot)) {
            throw new IllegalArgumentException("工作区目录必须是 workspaces 下的直接子目录：" + normalized);
        }
        return normalized;
    }

    /** 校验已存在的工作区目录：位于 workspaces 下、是目录、不是符号链接、真实路径不逃逸。 */
    public static Path requireExistingWorkspaceDirectory(Path rootDir, Path directory) {
        Path normalized = requireDirectoryUnderRoot(rootDir, directory);
        requireWorkspacesRootNotSymlink(rootDir);
        if (Files.isSymbolicLink(normalized)) {
            throw new IllegalArgumentException("工作区目录不能是符号链接：" + normalized);
        }
        if (!Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("工作区目录不存在：" + normalized);
        }
        try {
            requireRealPathInside(rootDir, normalized);
        } catch (IOException e) {
            throw new IllegalArgumentException("无法校验工作区目录真实路径：" + normalized, e);
        }
        return normalized;
    }

    /** 创建新的工作区目录；同名目录已存在或位于符号链接上时拒绝。 */
    public static Path createWorkspaceDirectory(Path rootDir, String directoryName) throws IOException {
        String name = requireDirectoryName(directoryName);
        Path workspacesRoot = workspacesRoot(rootDir);
        Files.createDirectories(workspacesRoot);
        requireWorkspacesRootNotSymlink(rootDir);
        Path directory = workspacesRoot.resolve(name).toAbsolutePath().normalize();
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("工作区目录已存在：" + directory);
        }
        Files.createDirectory(directory);
        requireRealPathInside(rootDir, directory);
        return directory;
    }

    /** 计算已登记目录相对 workspaces 根的单段目录名。 */
    public static String relativeDirectoryName(Path rootDir, Path directory) {
        Path normalized = requireDirectoryUnderRoot(rootDir, directory);
        return normalized.getFileName().toString();
    }

    /** 数据根目录下的 workspaces 必须是真实目录，不能是符号链接（否则可能整体指向其他根）。 */
    private static void requireWorkspacesRootNotSymlink(Path rootDir) {
        Path workspacesRoot = workspacesRoot(rootDir);
        if (Files.isSymbolicLink(workspacesRoot)) {
            throw new IllegalArgumentException("workspaces 目录不能是符号链接：" + workspacesRoot);
        }
    }

    /** 真实路径必须仍在数据根目录之内（防止经符号链接逃逸到其他根目录）。 */
    public static void requireRealPathInside(Path rootDir, Path directory) throws IOException {
        Path realRoot = rootDir.toRealPath();
        Path realDirectory = directory.toRealPath();
        if (!realDirectory.startsWith(realRoot)) {
            throw new IllegalArgumentException("工作区真实路径越界（疑似符号链接逃逸）：" + realDirectory);
        }
    }
}

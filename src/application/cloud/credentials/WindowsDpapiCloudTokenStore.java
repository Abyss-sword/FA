package application.cloud.credentials;

import application.cloud.CloudTokenStore;
import application.cloud.CloudTokens;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

/**
 * Windows 安全令牌存储（3.4-B）：DPAPI 当前用户加密文件实现。
 *
 * <p>实现选择与安全边界见 {@code package-info.java}。3.4-C C5 起 DPAPI 调用走常驻
 * PowerShell worker（进程内单实例、空闲 2 分钟自动退出、崩溃自动重建），不再为每次
 * save/load 冷启动 PowerShell；加密算法、目录/文件名/载荷格式和失败闭合语义保持不变。</p>
 *
 * <p>核心约束：</p>
 * <ul>
 *   <li>令牌只写入 {@code %LOCALAPPDATA%/FitnessAnalyzer/cloud-identity/<SHA-256(accountKey)>.bin}，
 *       文件内容是 DPAPI(CurrentUser) 密文；绝不写入 identity.db、app_prefs、日志、业务备份或工作区目录。</li>
 *   <li>账号键由调用方提供（OIDC 侧用 issuer + subject 派生），只作为 SHA-256 文件名与载荷内绑定；
 *       文件名和密文都不含账号/令牌明文。</li>
 *   <li>{@link #available()} 为 false（非 Windows、找不到 PowerShell、DPAPI 失败）时，
 *       {@link #save} 抛 {@link CloudTokenStorageException} 且不落任何文件，{@link #load} 返回 empty；
 *       没有任何明文回退路径。</li>
 *   <li>空文件、损坏密文、被替换的他人文件都返回 {@code Optional.empty()}，不崩溃、不写日志明文。</li>
 * </ul>
 *
 * <p>测试可通过系统属性 {@value #TOKEN_DIR_PROPERTY} 覆盖目录、
 * {@value #POWERSHELL_PROPERTY} 覆盖 PowerShell 路径；生产环境不设置时目录固定为 LOCALAPPDATA，
 * 与 {@code -Dfitnessanalyzer.dataDir}/工作区无关。</p>
 */
public final class WindowsDpapiCloudTokenStore implements CloudTokenStore, AutoCloseable {

    /** 覆盖令牌目录的系统属性（测试/受控部署用；生产默认 LOCALAPPDATA）。 */
    public static final String TOKEN_DIR_PROPERTY = "FA_CLOUD_TOKEN_DIR";

    /** 覆盖 PowerShell 可执行文件的系统属性（故障注入/自定义安装用）。 */
    public static final String POWERSHELL_PROPERTY = DpapiPowerShell.EXECUTABLE_PROPERTY;

    /** 人类可读适配器名；不含任何令牌内容。 */
    public static final String ADAPTER_NAME = "Windows DPAPI 加密文件（当前用户）";

    static final String FILE_SUFFIX = ".bin";
    static final String FORMAT_HEADER = "FA-CLOUD-TOKENS/1";

    private static final int MAX_PAYLOAD_BYTES = 1024 * 1024;
    private static final long MAX_STORED_FILE_BYTES = 4L * 1024 * 1024;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /**
     * 同一令牌文件的读/写/删按路径条带锁串行化（跨同 JVM 的所有 store 实例）。
     * Windows 上并发 MoveFileEx 覆盖同一目标会偶发 AccessDeniedException；锁住目标路径后，
     * 原子 rename 仍是单文件原子替换，读方要么读到旧版本要么读到新版本，不会读到半个文件。
     * 读/写/删使用同一组条带锁，因此读文件期间不会被原子替换打断。
     */
    private static final Object[] FILE_LOCKS = createFileLocks();
    private static final int FILE_LOCK_STRIPE_MASK = FILE_LOCKS.length - 1;

    private final Path tokenDir;
    private final DpapiPowerShell dpapi;

    /** 成功探测后复用；系统状态随后变化时实际调用仍失败闭合（见 package-info）。 */
    private volatile boolean availableProbed;

    /** 生产构造：令牌目录取 {@value #TOKEN_DIR_PROPERTY} 或 LOCALAPPDATA，PowerShell 取系统默认/注入。 */
    public WindowsDpapiCloudTokenStore() {
        this(resolveStorageDirectory(), DpapiPowerShell.resolveExecutable());
    }

    /**
     * 依赖注入构造（测试/嵌入）。
     *
     * @param tokenDir             令牌目录；null 表示本机没有可用安全目录（available() 为 false）
     * @param powershellExecutable PowerShell 可执行文件；null/空白表示不可用
     */
    public WindowsDpapiCloudTokenStore(Path tokenDir, String powershellExecutable) {
        this.tokenDir = tokenDir == null ? null : tokenDir.toAbsolutePath().normalize();
        this.dpapi = new DpapiPowerShell(powershellExecutable);
    }

    /**
     * 生产默认目录：{@code %LOCALAPPDATA%/FitnessAnalyzer/cloud-identity}。
     *
     * @return 规范化路径；LOCALAPPDATA 不可用时返回 null（适配器随后 available()=false）
     */
    public static Path defaultStorageDirectory() {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData == null || localAppData.isBlank()) {
            return null;
        }
        try {
            return Paths.get(localAppData, "FitnessAnalyzer", "cloud-identity")
                    .toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static Path resolveStorageDirectory() {
        String override = System.getProperty(TOKEN_DIR_PROPERTY);
        if (override != null && !override.isBlank()) {
            try {
                return Paths.get(override.trim()).toAbsolutePath().normalize();
            } catch (InvalidPathException e) {
                return null;
            }
        }
        return defaultStorageDirectory();
    }

    /** 令牌目录（可能为 null：非 Windows 且未注入目录）。 */
    public Path storageDirectory() {
        return tokenDir;
    }

    @Override
    public boolean available() {
        if (tokenDir == null || !DpapiPowerShell.isWindows()) {
            return false;
        }
        if (availableProbed) {
            return true;
        }
        try {
            Files.createDirectories(tokenDir);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        restrictDirectoryToCurrentUser(tokenDir);
        boolean available = dpapi.available();
        if (available) {
            availableProbed = true;
        }
        return available;
    }

    /**
     * 关闭常驻 DPAPI worker（幂等）。生产由 shutdown hook 兜底；测试用它避免 PowerShell 进程
     * 跨用例残留。关闭后再次调用 {@link #save}/{@link #load} 会按需重建 worker。
     */
    @Override
    public void close() {
        dpapi.close();
    }

    @Override
    public String adapterName() {
        return ADAPTER_NAME;
    }

    @Override
    public void save(String accountKey, CloudTokens tokens) {
        if (accountKey == null || accountKey.isBlank()) {
            throw new IllegalArgumentException("accountKey 不能为空");
        }
        if (tokens == null) {
            throw new IllegalArgumentException("tokens 不能为空");
        }
        requireAvailableForWrite();

        byte[] payload = null;
        try {
            payload = serialize(accountKey, tokens);
            if (payload.length > MAX_PAYLOAD_BYTES) {
                throw new CloudTokenStorageException("令牌载荷超过安全存储上限");
            }
            byte[] protectedBlob = dpapi.protect(payload);
            try {
                Path target = tokenFile(accountKey);
                synchronized (lockFor(target)) {
                    writeAtomically(target, protectedBlob);
                }
            } finally {
                wipe(protectedBlob);
            }
        } catch (CloudTokenStorageException e) {
            throw e;
        } catch (IOException e) {
            throw new CloudTokenStorageException("写入 Windows 安全凭据存储失败", e);
        } finally {
            wipe(payload);
        }
    }

    @Override
    public Optional<CloudTokens> load(String accountKey) {
        if (accountKey == null || accountKey.isBlank() || tokenDir == null) {
            return Optional.empty();
        }
        if (!available()) {
            return Optional.empty();
        }

        Path file = tokenFile(accountKey);
        byte[] protectedBlob = null;
        byte[] payload = null;
        try {
            synchronized (lockFor(file)) {
                if (!Files.isRegularFile(file)) {
                    return Optional.empty();
                }
                long size = Files.size(file);
                if (size <= 0 || size > MAX_STORED_FILE_BYTES) {
                    return Optional.empty();
                }
                protectedBlob = Files.readAllBytes(file);
            }
            payload = dpapi.unprotect(protectedBlob);
            if (payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES) {
                return Optional.empty();
            }
            return Optional.of(parse(accountKey, payload));
        } catch (IOException | RuntimeException e) {
            // 空/损坏/不可读/DPAPI 不可用/绑定不匹配：统一按未登录处理，不崩溃、不写明文日志。
            return Optional.empty();
        } finally {
            wipe(protectedBlob);
            wipe(payload);
        }
    }

    @Override
    public void delete(String accountKey) {
        if (accountKey == null || accountKey.isBlank() || tokenDir == null) {
            return;
        }
        try {
            Path file = tokenFile(accountKey);
            synchronized (lockFor(file)) {
                Files.deleteIfExists(file);
            }
        } catch (IOException | RuntimeException e) {
            throw new CloudTokenStorageException("删除 Windows 安全凭据存储条目失败");
        }
    }

    /** 账号对应的令牌文件（包内可见，供测试断言命名与 ACL）。 */
    Path tokenFile(String accountKey) {
        return tokenDir.resolve(sha256Hex(accountKey) + FILE_SUFFIX);
    }

    private static Object[] createFileLocks() {
        Object[] locks = new Object[64];
        for (int index = 0; index < locks.length; index++) {
            locks[index] = new Object();
        }
        return locks;
    }

    private static Object lockFor(Path target) {
        int hash = target.toAbsolutePath().normalize().hashCode() & 0x7fffffff;
        return FILE_LOCKS[hash & FILE_LOCK_STRIPE_MASK];
    }

    /** 包内测试/故障注入：访问底层常驻 worker 生命周期（不属于公开 API）。 */
    DpapiPowerShell dpapiForTesting() {
        return dpapi;
    }

    private void requireAvailableForWrite() {
        if (!available()) {
            throw new CloudTokenStorageException("Windows 安全凭据存储不可用，已拒绝写入令牌");
        }
    }

    private static byte[] serialize(String accountKey, CloudTokens tokens) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(768);
        writeLine(out, FORMAT_HEADER);
        writeLine(out, "account=" + sha256Hex(accountKey));
        writeLine(out, "access=" + base64Url(tokens.accessToken()));
        writeLine(out, "refresh=" + optionalBase64Url(tokens.refreshToken()));
        writeLine(out, "id=" + optionalBase64Url(tokens.idToken()));
        writeLine(out, "type=" + base64Url(tokens.tokenType()));
        writeLine(out, "expires=" + tokens.expiresAtEpochSeconds());
        writeLine(out, "scope=" + base64Url(tokens.scope()));
        return out.toByteArray();
    }

    private static CloudTokens parse(String accountKey, byte[] payload) {
        String text = new String(payload, StandardCharsets.US_ASCII);
        String[] lines = text.split("\\n", -1);
        if (lines.length == 9 && lines[8].isEmpty()) {
            lines = Arrays.copyOf(lines, 8);
        }
        if (lines.length != 8 || !FORMAT_HEADER.equals(lines[0])) {
            throw new IllegalArgumentException("invalid token payload");
        }
        if (!lines[1].equals("account=" + sha256Hex(accountKey))) {
            throw new IllegalArgumentException("token payload account mismatch");
        }
        String accessToken = decodeRequired(lines[2], "access");
        String refreshToken = decodeOptional(lines[3], "refresh");
        String idToken = decodeOptional(lines[4], "id");
        String tokenType = decodeRequired(lines[5], "type");
        long expiresAt = parseExpires(lines[6]);
        String scope = decodeOptional(lines[7], "scope");
        return new CloudTokens(accessToken, refreshToken, idToken, tokenType, expiresAt,
                scope == null ? "" : scope);
    }

    private static String decodeRequired(String line, String name) {
        String prefix = name + "=";
        if (!line.startsWith(prefix)) {
            throw new IllegalArgumentException("invalid token payload field");
        }
        String value = line.substring(prefix.length());
        if (value.isEmpty() || "-".equals(value)) {
            throw new IllegalArgumentException("missing token payload field");
        }
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static String decodeOptional(String line, String name) {
        String prefix = name + "=";
        if (!line.startsWith(prefix)) {
            throw new IllegalArgumentException("invalid token payload field");
        }
        String value = line.substring(prefix.length());
        if ("-".equals(value)) {
            return null;
        }
        if (value.isEmpty()) {
            return "";
        }
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static long parseExpires(String line) {
        String prefix = "expires=";
        if (!line.startsWith(prefix)) {
            throw new IllegalArgumentException("invalid token payload field");
        }
        return Long.parseLong(line.substring(prefix.length()));
    }

    private static void writeLine(ByteArrayOutputStream out, String line) {
        out.writeBytes(line.getBytes(StandardCharsets.US_ASCII));
        out.write('\n');
    }

    private static String base64Url(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String optionalBase64Url(String value) {
        return value == null ? "-" : base64Url(value);
    }

    static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(HEX[(b >> 4) & 0x0F]).append(HEX[b & 0x0F]);
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new CloudTokenStorageException("SHA-256 不可用");
        }
    }

    private void writeAtomically(Path target, byte[] protectedBlob) throws IOException {
        Path directory = target.getParent();
        Files.createDirectories(directory);
        restrictDirectoryToCurrentUser(directory);
        Path temp = Files.createTempFile(directory, ".fa-cloud-token-", ".tmp");
        boolean moved = false;
        try {
            restrictFileToCurrentUser(temp);
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(protectedBlob);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            moveReplacing(temp, target);
            moved = true;
            restrictFileToCurrentUser(target);
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 临时文件只含 DPAPI 密文；清理失败不影响失败闭合
                }
            }
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (FileAlreadyExistsException e) {
            Files.deleteIfExists(target);
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 尽力把目录 ACL 收紧为当前用户，并让新建子项继承；失败静默跳过。
     * DPAPI 密文是机密性主防线，ACL 是纵深防御，收紧失败也绝不回退明文。
     */
    private static void restrictDirectoryToCurrentUser(Path directory) {
        try {
            AclFileAttributeView view = Files.getFileAttributeView(directory,
                    AclFileAttributeView.class);
            if (view == null) {
                return;
            }
            UserPrincipal user = currentUser(directory);
            AclEntry entry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(user)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT)
                    .build();
            view.setAcl(List.of(entry));
        } catch (IOException | RuntimeException ignored) {
            // 见方法注释：ACL 收紧失败不影响 DPAPI 加密，也绝不落明文。
        }
    }

    private static void restrictFileToCurrentUser(Path file) {
        try {
            AclFileAttributeView view = Files.getFileAttributeView(file,
                    AclFileAttributeView.class);
            if (view == null) {
                return;
            }
            UserPrincipal user = currentUser(file);
            AclEntry entry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(user)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build();
            view.setAcl(List.of(entry));
        } catch (IOException | RuntimeException ignored) {
            // 见 restrictDirectoryToCurrentUser 注释
        }
    }

    private static UserPrincipal currentUser(Path path) throws IOException {
        String userName = System.getProperty("user.name", "");
        if (!userName.isBlank()) {
            try {
                return FileSystems.getDefault().getUserPrincipalLookupService()
                        .lookupPrincipalByName(userName);
            } catch (IOException | RuntimeException ignored) {
                // 回退到文件 owner（例如服务账号查不到名称时）
            }
        }
        return Files.getOwner(path);
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}

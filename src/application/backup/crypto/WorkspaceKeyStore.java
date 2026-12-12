package application.backup.crypto;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 工作区备份密钥库：把 WMK/DEK 明文 JSON 交给 {@link LocalKeyProtector} 加密后写入单文件。
 *
 * <p>文件位置：{@code <dataRoot>/backup-keys/<workspaceId>/keys.bin}。
 * workspaceId 只允许字母、数字、下划线和连字符，长度 3..100，且最终路径必须落在
 * dataRoot 内，防止路径穿越。文件布局：</p>
 *
 * <pre>
 * magic 'FABK-KS1'（8 字节 ASCII） + 4 字节大端 payloadLength + protector.protect(JSON)
 * </pre>
 *
 * <p>保护器密文之外的任何内容都不可信：magic、长度、JSON 字段、Base64 长度、工作区绑定
 * 或当前版本不一致时统一抛 {@code CORRUPT_CONTAINER}，绝不会静默重建或覆盖损坏文件。
 * 密钥 JSON 只存在于保护器输出之后，绝不落盘；写入采用临时文件 + fsync + 原子 move，
 * 并尽力把目录/文件权限收紧到当前用户。</p>
 *
 * <p>本类不使用静态单例；每个实例绑定一个 dataRoot + workspaceId + protector。并发调用
 * 通过按路径条带的 JVM 内锁串行化，保证 rotate 的读-改-写不会互相覆盖。</p>
 */
public final class WorkspaceKeyStore implements AutoCloseable {

    /** 密钥库明文 JSON 的格式标识，同时也是文件 magic。 */
    public static final String FORMAT = "FABK-KS1";

    private static final byte[] MAGIC = FORMAT.getBytes(StandardCharsets.US_ASCII);
    private static final int HEADER_BYTES = 12;
    private static final int MAX_PROTECTED_PAYLOAD_BYTES = 1_048_576;
    private static final int MAX_KEYS = 512;
    private static final Set<String> ROOT_FIELDS =
            Set.of("format", "workspaceId", "currentKeyVersion", "keys");
    private static final Set<String> KEY_FIELDS =
            Set.of("keyVersion", "workspaceMasterKey", "backupDek", "createdAt");

    private static final Object[] FILE_LOCKS = createFileLocks();
    private static final int FILE_LOCK_MASK = FILE_LOCKS.length - 1;

    private final Path dataRoot;
    private final String workspaceId;
    private final LocalKeyProtector protector;
    private final Path keyFile;

    public WorkspaceKeyStore(Path dataRoot, String workspaceId, LocalKeyProtector protector) {
        if (dataRoot == null) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "数据根目录为空");
        }
        CryptoSupport.requireWorkspaceId(workspaceId);
        if (protector == null) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "密钥保护器为空");
        }
        this.dataRoot = dataRoot.toAbsolutePath().normalize();
        this.workspaceId = workspaceId;
        this.protector = protector;
        Path resolved = this.dataRoot.resolve("backup-keys").resolve(workspaceId)
                .resolve("keys.bin").normalize();
        if (!resolved.startsWith(this.dataRoot)) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "密钥库路径越界");
        }
        this.keyFile = resolved;
    }

    /** 密钥文件是否已经存在（即使内容损坏也返回 true，避免 initialize 误覆盖）。 */
    public boolean hasKey() {
        return Files.isRegularFile(keyFile);
    }

    /**
     * 首次初始化：生成 32 字节 WMK/DEK、keyVersion=1 并原子写入。
     *
     * @throws BackupCryptoException 已存在（INVALID_ARGUMENT）、保护器不可用
     *         （KEY_STORE_UNAVAILABLE）或写盘失败
     */
    public BackupKeyBundle initialize() {
        synchronized (lockFor(keyFile)) {
            if (Files.exists(keyFile)) {
                throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                        "备份密钥已存在，拒绝覆盖");
            }
            requireProtectorAvailable();
            byte[] workspaceMasterKey = CryptoSupport.randomBytes(BackupKeyBundle.KEY_BYTES);
            byte[] backupDek = CryptoSupport.randomBytes(BackupKeyBundle.KEY_BYTES);
            byte[] json = null;
            byte[] protectedPayload = null;
            byte[] fileBytes = null;
            try {
                Instant createdAt = Instant.now();
                StoredKey entry = new StoredKey(1, workspaceMasterKey, backupDek, createdAt);
                json = encodePayload(List.of(entry), 1);
                protectedPayload = protect(json);
                fileBytes = frame(protectedPayload);
                try {
                    CryptoSupport.writeAtomically(keyFile, fileBytes, false);
                } catch (FileAlreadyExistsException e) {
                    throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                            "备份密钥已存在，拒绝覆盖");
                } catch (IOException e) {
                    throw new BackupCryptoException(
                            BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                            "写入备份密钥库失败", e);
                }
                return new BackupKeyBundle(workspaceId, 1, workspaceMasterKey, backupDek,
                        createdAt);
            } finally {
                CryptoSupport.wipe(json);
                CryptoSupport.wipe(protectedPayload);
                CryptoSupport.wipe(fileBytes);
                CryptoSupport.wipe(workspaceMasterKey);
                CryptoSupport.wipe(backupDek);
            }
        }
    }

    /** 读取当前版本的密钥束；无密钥抛 NO_KEY，保护器不可用抛 KEY_STORE_UNAVAILABLE。 */
    public BackupKeyBundle current() {
        synchronized (lockFor(keyFile)) {
            requireKeyFile();
            requireProtectorAvailable();
            try (KeyState state = readStateLocked()) {
                return state.bundleFor(workspaceId, state.currentVersion);
            }
        }
    }

    /** 读取指定历史版本；版本不存在抛 NO_KEY。 */
    public BackupKeyBundle forVersion(int keyVersion) {
        if (keyVersion < 1) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "密钥版本不合法");
        }
        synchronized (lockFor(keyFile)) {
            requireKeyFile();
            requireProtectorAvailable();
            try (KeyState state = readStateLocked()) {
                return state.bundleFor(workspaceId, keyVersion);
            }
        }
    }

    /** 当前密钥版本；无密钥抛 NO_KEY。 */
    public int currentKeyVersion() {
        synchronized (lockFor(keyFile)) {
            requireKeyFile();
            requireProtectorAvailable();
            try (KeyState state = readStateLocked()) {
                return state.currentVersion;
            }
        }
    }

    /**
     * 轮换备份 DEK：保留 WMK，生成新 DEK，keyVersion+1；旧版本全部保留。
     *
     * <p>读-改-写全程持有同一路径锁；新文件通过临时文件 + 原子 move 替换，失败时旧文件不变。</p>
     */
    public BackupKeyBundle rotate() {
        synchronized (lockFor(keyFile)) {
            requireKeyFile();
            requireProtectorAvailable();
            try (KeyState state = readStateLocked()) {
                if (state.currentVersion >= Integer.MAX_VALUE - 1) {
                    throw new BackupCryptoException(BackupCryptoException.Code.LIMIT_EXCEEDED,
                            "备份密钥版本已达上限");
                }
                int nextVersion = state.currentVersion + 1;
                StoredKey current = state.keys.get(state.currentVersion);
                if (current == null) {
                    throw corrupt("当前密钥版本缺失");
                }
                byte[] newDek = CryptoSupport.randomBytes(BackupKeyBundle.KEY_BYTES);
                byte[] newWmk = Arrays.copyOf(current.workspaceMasterKey,
                        BackupKeyBundle.KEY_BYTES);
                Instant createdAt = Instant.now();
                StoredKey added = new StoredKey(nextVersion, newWmk, newDek, createdAt);
                TreeMap<Integer, StoredKey> all = new TreeMap<>(state.keys);
                all.put(nextVersion, added);
                byte[] json = null;
                byte[] protectedPayload = null;
                byte[] fileBytes = null;
                try {
                    json = encodePayload(all.values(), nextVersion);
                    protectedPayload = protect(json);
                    fileBytes = frame(protectedPayload);
                    try {
                        CryptoSupport.writeAtomically(keyFile, fileBytes, true);
                    } catch (IOException e) {
                        throw new BackupCryptoException(
                                BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                                "更新备份密钥库失败", e);
                    }
                    return new BackupKeyBundle(workspaceId, nextVersion, newWmk, newDek,
                            createdAt);
                } finally {
                    CryptoSupport.wipe(json);
                    CryptoSupport.wipe(protectedPayload);
                    CryptoSupport.wipe(fileBytes);
                    CryptoSupport.wipe(newDek);
                    CryptoSupport.wipe(newWmk);
                }
            }
        }
    }

    /** 删除密钥库文件；文件不存在时静默成功。空目录尽力清理，失败不覆盖删除语义。 */
    public void deleteAll() {
        synchronized (lockFor(keyFile)) {
            try {
                Files.deleteIfExists(keyFile);
                deleteIfEmpty(keyFile.getParent());
                deleteIfEmpty(keyFile.getParent().getParent());
            } catch (IOException e) {
                throw new BackupCryptoException(
                        BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                        "删除备份密钥库失败", e);
            }
        }
    }

    /**
     * 本类不持有常驻密钥句柄：每次调用在读取/写入结束后即清零内存中的密钥数组。
     * 提供 close() 只为让上层服务统一用 try-with-resources 管理生命周期；
     * 传入的 {@link LocalKeyProtector} 归调用方所有，本类不会擅自关闭它。
     */
    @Override
    public void close() {
        // 无后台资源需要释放
    }

    /** 包内测试用：密钥文件路径。 */
    Path keyFile() {
        return keyFile;
    }

    // ---- 内部实现 ----

    private void requireProtectorAvailable() {
        if (!protector.available()) {
            throw new BackupCryptoException(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    "本机备份密钥保护器不可用");
        }
    }

    private void requireKeyFile() {
        if (!Files.isRegularFile(keyFile)) {
            throw new BackupCryptoException(BackupCryptoException.Code.NO_KEY,
                    "当前工作区没有备份密钥");
        }
    }

    private byte[] protect(byte[] plaintext) {
        if (!protector.available()) {
            throw new BackupCryptoException(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    "本机备份密钥保护器不可用");
        }
        byte[] blob;
        try {
            blob = protector.protect(plaintext);
        } catch (RuntimeException e) {
            throw new BackupCryptoException(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    "备份密钥加密失败");
        }
        if (blob == null || blob.length == 0 || blob.length > MAX_PROTECTED_PAYLOAD_BYTES) {
            CryptoSupport.wipe(blob);
            throw new BackupCryptoException(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    "备份密钥加密失败");
        }
        return blob;
    }

    private byte[] unprotect(byte[] blob) {
        if (!protector.available()) {
            throw new BackupCryptoException(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    "本机备份密钥保护器不可用");
        }
        byte[] plaintext;
        try {
            plaintext = protector.unprotect(blob);
        } catch (RuntimeException e) {
            throw corrupt("备份密钥库无法解密");
        }
        if (plaintext == null || plaintext.length == 0
                || plaintext.length > MAX_PROTECTED_PAYLOAD_BYTES) {
            CryptoSupport.wipe(plaintext);
            throw corrupt("备份密钥库内容长度无效");
        }
        return plaintext;
    }

    private KeyState readStateLocked() {
        long size;
        byte[] file;
        try {
            size = Files.size(keyFile);
            if (size < HEADER_BYTES || size > HEADER_BYTES + MAX_PROTECTED_PAYLOAD_BYTES) {
                throw corrupt("备份密钥库长度无效");
            }
            file = Files.readAllBytes(keyFile);
        } catch (IOException e) {
            throw corrupt("读取备份密钥库失败");
        }
        try {
            if (file.length != size) {
                throw corrupt("备份密钥库长度不一致");
            }
            for (int index = 0; index < MAGIC.length; index++) {
                if (file[index] != MAGIC[index]) {
                    throw corrupt("备份密钥库 magic 不匹配");
                }
            }
            long payloadLength = ((long) (file[8] & 0xFF) << 24)
                    | ((long) (file[9] & 0xFF) << 16)
                    | ((long) (file[10] & 0xFF) << 8)
                    | (file[11] & 0xFF);
            if (payloadLength < 1 || payloadLength > MAX_PROTECTED_PAYLOAD_BYTES
                    || HEADER_BYTES + payloadLength != file.length) {
                throw corrupt("备份密钥库长度字段无效");
            }
            byte[] protectedPayload = Arrays.copyOfRange(file, HEADER_BYTES, file.length);
            byte[] json;
            try {
                json = unprotect(protectedPayload);
            } finally {
                CryptoSupport.wipe(protectedPayload);
            }
            try {
                return parsePayload(json);
            } finally {
                CryptoSupport.wipe(json);
            }
        } finally {
            CryptoSupport.wipe(file);
        }
    }

    private KeyState parsePayload(byte[] json) {
        Map<String, Object> root = CryptoJson.parseObject(json, MAX_PROTECTED_PAYLOAD_BYTES);
        CryptoJson.requireExactKeys(root, ROOT_FIELDS);
        if (!FORMAT.equals(CryptoJson.requireString(root, "format"))) {
            throw corrupt("备份密钥库格式不匹配");
        }
        if (!workspaceId.equals(CryptoJson.requireString(root, "workspaceId"))) {
            throw corrupt("备份密钥库工作区不匹配");
        }
        int currentVersion = CryptoJson.requireInt(root, "currentKeyVersion", 1,
                Integer.MAX_VALUE);
        List<?> keys = CryptoJson.requireList(root, "keys");
        if (keys.isEmpty() || keys.size() > MAX_KEYS) {
            throw corrupt("备份密钥库条目数无效");
        }
        TreeMap<Integer, StoredKey> parsed = new TreeMap<>();
        try {
            for (Object item : keys) {
                Map<String, Object> keyMap = CryptoJson.objectOf(item, "keys[]");
                CryptoJson.requireExactKeys(keyMap, KEY_FIELDS);
                int keyVersion = CryptoJson.requireInt(keyMap, "keyVersion", 1,
                        Integer.MAX_VALUE);
                if (parsed.containsKey(keyVersion)) {
                    throw corrupt("备份密钥库版本重复");
                }
                byte[] workspaceMasterKey = null;
                byte[] backupDek = null;
                try {
                    workspaceMasterKey = CryptoSupport.decodeBase64(
                            CryptoJson.requireString(keyMap, "workspaceMasterKey"),
                            BackupCryptoException.Code.CORRUPT_CONTAINER,
                            "workspaceMasterKey", BackupKeyBundle.KEY_BYTES,
                            BackupKeyBundle.KEY_BYTES);
                    backupDek = CryptoSupport.decodeBase64(
                            CryptoJson.requireString(keyMap, "backupDek"),
                            BackupCryptoException.Code.CORRUPT_CONTAINER, "backupDek",
                            BackupKeyBundle.KEY_BYTES, BackupKeyBundle.KEY_BYTES);
                    Instant createdAt = CryptoJson.requireInstant(keyMap, "createdAt");
                    parsed.put(keyVersion,
                            new StoredKey(keyVersion, workspaceMasterKey, backupDek, createdAt));
                } catch (RuntimeException e) {
                    CryptoSupport.wipe(workspaceMasterKey);
                    CryptoSupport.wipe(backupDek);
                    throw e;
                }
            }
            if (!parsed.containsKey(currentVersion)) {
                throw corrupt("当前密钥版本缺失");
            }
            if (parsed.lastKey() != currentVersion) {
                throw corrupt("当前密钥版本不是最高版本");
            }
            return new KeyState(currentVersion, parsed);
        } catch (RuntimeException e) {
            parsed.values().forEach(StoredKey::wipe);
            throw e;
        }
    }

    private byte[] encodePayload(Iterable<StoredKey> keys, int currentVersion) {
        List<StoredKey> ordered = new ArrayList<>();
        for (StoredKey key : keys) {
            ordered.add(key);
        }
        ordered.sort(Comparator.comparingInt(key -> key.keyVersion));
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", FORMAT);
        root.put("workspaceId", workspaceId);
        root.put("currentKeyVersion", currentVersion);
        List<Object> entries = new ArrayList<>();
        for (StoredKey key : ordered) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("keyVersion", key.keyVersion);
            entry.put("workspaceMasterKey", Base64.getEncoder().encodeToString(
                    key.workspaceMasterKey));
            entry.put("backupDek", Base64.getEncoder().encodeToString(key.backupDek));
            entry.put("createdAt", key.createdAt.toString());
            entries.add(entry);
        }
        root.put("keys", entries);
        return CryptoJson.write(root).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] frame(byte[] protectedPayload) {
        if (protectedPayload == null || protectedPayload.length == 0
                || protectedPayload.length > MAX_PROTECTED_PAYLOAD_BYTES) {
            throw new BackupCryptoException(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    "备份密钥保护结果无效");
        }
        byte[] out = new byte[HEADER_BYTES + protectedPayload.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        out[8] = (byte) (protectedPayload.length >>> 24);
        out[9] = (byte) (protectedPayload.length >>> 16);
        out[10] = (byte) (protectedPayload.length >>> 8);
        out[11] = (byte) protectedPayload.length;
        System.arraycopy(protectedPayload, 0, out, HEADER_BYTES, protectedPayload.length);
        return out;
    }

    private static void deleteIfEmpty(Path directory) {
        if (directory == null) {
            return;
        }
        try {
            Files.deleteIfExists(directory);
        } catch (DirectoryNotEmptyException ignored) {
            // 同目录下还有其它文件/版本，保留
        } catch (IOException ignored) {
            // 目录清理是尽力而为；密钥文件已删除，下一次 current() 会返回 NO_KEY
        }
    }

    private static Object[] createFileLocks() {
        Object[] locks = new Object[64];
        for (int index = 0; index < locks.length; index++) {
            locks[index] = new Object();
        }
        return locks;
    }

    private static Object lockFor(Path path) {
        int hash = path.toAbsolutePath().normalize().hashCode() & 0x7FFFFFFF;
        return FILE_LOCKS[hash & FILE_LOCK_MASK];
    }

    private static BackupCryptoException corrupt(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.CORRUPT_CONTAINER, message);
    }

    /** 已解析的全部版本；close 时清零所有密钥数组。 */
    private static final class KeyState implements AutoCloseable {
        private final int currentVersion;
        private final TreeMap<Integer, StoredKey> keys;

        private KeyState(int currentVersion, TreeMap<Integer, StoredKey> keys) {
            this.currentVersion = currentVersion;
            this.keys = keys;
        }

        private BackupKeyBundle bundleFor(String workspaceId, int keyVersion) {
            StoredKey key = keys.get(keyVersion);
            if (key == null) {
                throw new BackupCryptoException(BackupCryptoException.Code.NO_KEY,
                        "指定版本的备份密钥不存在");
            }
            return new BackupKeyBundle(workspaceId, key.keyVersion, key.workspaceMasterKey,
                    key.backupDek, key.createdAt);
        }

        @Override
        public void close() {
            keys.values().forEach(StoredKey::wipe);
        }
    }

    /** 单版本密钥材料；数组所有权归本对象。 */
    private static final class StoredKey {
        private final int keyVersion;
        private final byte[] workspaceMasterKey;
        private final byte[] backupDek;
        private final Instant createdAt;

        private StoredKey(int keyVersion, byte[] workspaceMasterKey, byte[] backupDek,
                Instant createdAt) {
            this.keyVersion = keyVersion;
            this.workspaceMasterKey = workspaceMasterKey;
            this.backupDek = backupDek;
            this.createdAt = createdAt;
        }

        private void wipe() {
            CryptoSupport.wipe(workspaceMasterKey);
            CryptoSupport.wipe(backupDek);
        }
    }
}

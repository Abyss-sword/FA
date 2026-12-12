package service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import util.StoragePaths;

/**
 * 照片库密钥存储（M3 PH-01）：首次使用时生成 32 字节随机密钥，写入
 * {@code <数据目录>/vault/photo.key}，之后每次启动读取同一把密钥。
 *
 * <p>设计约束：</p>
 * <ul>
 *   <li><b>密钥不随备份/同步</b>：路径在 {@code vault/}，不在 {@code photos/} 目录内，
 *       而 {@code BackupService} 只打包 {@code photos/} 等业务目录，因此数据库与加密照片可备份，
 *       密钥默认不进 ZIP；换机恢复时需要另行迁出密钥，否则照片无法解密（这是刻意的安全边界）。</li>
 *   <li><b>密钥绝不写日志、不进异常消息</b>：本类只抛出“读取/初始化失败”一类说明，不含密钥字节。</li>
 *   <li><b>只做尽力而为的本用户权限收紧</b>：支持 POSIX 时设为 {@code rw-------}；Windows 上尝试把
 *       ACL 收窄为当前用户。任何系统不支持或权限不足都静默跳过——<b>不宣称</b> SQLite 或文件系统默认加密，
 *       也不宣称密钥在系统级不可被同用户进程读取。</li>
 *   <li>密钥文件格式：magic {@code FAPK}（4 字节 ASCII）+ 版本 1 字节 + 32 字节密钥，共 37 字节；
 *       长度/magic/版本任一不符都抛明确异常，不静默重新生成（重新生成会导致旧照片永久无法解密）。</li>
 * </ul>
 *
 * <p>密钥缓存是进程内的：不同数据目录会重新读取对应文件，测试可用 {@link #resetForTesting()} 清缓存。</p>
 */
public final class PhotoVaultKeyStore {

    /** 密钥文件名（不含目录）。 */
    public static final String KEY_FILE_NAME = "photo.key";

    /** 密钥目录名（位于数据目录下，与 {@code photos/} 平级）。 */
    public static final String KEY_DIR_NAME = "vault";

    /** 密钥文件 magic（ASCII）。 */
    public static final String KEY_MAGIC = "FAPK";

    /** 密钥文件格式版本。 */
    public static final int KEY_FORMAT_VERSION = 1;

    /** 密钥字节数（AES-256）。 */
    public static final int KEY_BYTES = 32;

    /** 文件头长度：magic 4 字节 + 版本 1 字节。 */
    public static final int HEADER_BYTES = KEY_MAGIC.length() + 1;

    /** 密钥文件总长度。 */
    public static final int FILE_BYTES = HEADER_BYTES + KEY_BYTES;

    private static final byte[] MAGIC_BYTES = KEY_MAGIC.getBytes(StandardCharsets.US_ASCII);
    private static final Object LOCK = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 已加载密钥对应的数据目录密钥路径；数据目录切换时缓存自然失效。 */
    private static Path cachedPath;
    private static SecretKey cachedKey;

    private PhotoVaultKeyStore() {
    }

    /** 密钥目录 {@code <数据目录>/vault}。 */
    public static Path keyDir() {
        return StoragePaths.dataDir().resolve(KEY_DIR_NAME);
    }

    /** 密钥文件路径 {@code <数据目录>/vault/photo.key}。 */
    public static Path keyPath() {
        return keyDir().resolve(KEY_FILE_NAME);
    }

    /**
     * 读取已有密钥；不存在时生成新密钥并落盘。
     *
     * @return AES-256 密钥（进程内缓存，不暴露密钥字节）
     * @throws KeyStoreException 密钥文件存在但损坏、或无法创建/读取时
     */
    public static SecretKey loadOrCreate() {
        Path path = keyPath();
        synchronized (LOCK) {
            if (cachedKey != null && path.equals(cachedPath)) {
                return cachedKey;
            }
            byte[] keyBytes = readOrCreate(path);
            SecretKey key = new SecretKeySpec(keyBytes, "AES");
            Arrays.fill(keyBytes, (byte) 0);
            cachedPath = path;
            cachedKey = key;
            return key;
        }
    }

    /** 读取已有密钥；文件不存在/损坏时明确失败，绝不静默生成新密钥（解密/恢复路径使用）。 */
    public static SecretKey loadExisting() {
        Path path = keyPath();
        if (!Files.isRegularFile(path)) {
            throw new KeyStoreException("照片库密钥不存在，需先恢复密钥");
        }
        return loadOrCreate();
    }

    /** 仅测试：清空进程内密钥缓存，不影响磁盘文件。 */
    public static synchronized void resetForTesting() {
        cachedPath = null;
        cachedKey = null;
    }

    private static byte[] readOrCreate(Path path) {
        if (Files.isRegularFile(path)) {
            return readKey(path);
        }
        try {
            Files.createDirectories(path.getParent());
        } catch (IOException e) {
            throw new KeyStoreException("创建照片库密钥目录失败", e);
        }
        byte[] key = new byte[KEY_BYTES];
        RANDOM.nextBytes(key);
        byte[] file = new byte[FILE_BYTES];
        System.arraycopy(MAGIC_BYTES, 0, file, 0, MAGIC_BYTES.length);
        file[MAGIC_BYTES.length] = (byte) KEY_FORMAT_VERSION;
        System.arraycopy(key, 0, file, HEADER_BYTES, KEY_BYTES);
        try {
            Files.write(path, file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            restrictToOwner(path);
            return key;
        } catch (FileAlreadyExistsException e) {
            // 并发首次启动：另一方已创建，读取其结果，绝不覆盖已有密钥。
            return readKey(path);
        } catch (IOException e) {
            throw new KeyStoreException("写入照片库密钥失败", e);
        } finally {
            Arrays.fill(file, (byte) 0);
        }
    }

    private static byte[] readKey(Path path) {
        byte[] data;
        try {
            data = Files.readAllBytes(path);
        } catch (IOException e) {
            throw new KeyStoreException("读取照片库密钥失败", e);
        }
        try {
            if (data.length != FILE_BYTES) {
                throw new KeyStoreException("照片库密钥文件长度异常，拒绝使用（预期 " + FILE_BYTES
                        + " 字节，实际 " + data.length + " 字节）");
            }
            for (int i = 0; i < MAGIC_BYTES.length; i++) {
                if (data[i] != MAGIC_BYTES[i]) {
                    throw new KeyStoreException("照片库密钥文件 magic 不匹配，拒绝使用");
                }
            }
            if ((data[MAGIC_BYTES.length] & 0xFF) != KEY_FORMAT_VERSION) {
                throw new KeyStoreException("照片库密钥文件版本不支持："
                        + (data[MAGIC_BYTES.length] & 0xFF));
            }
            byte[] key = Arrays.copyOfRange(data, HEADER_BYTES, FILE_BYTES);
            return key;
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    /**
     * 尽力把密钥文件权限收窄为当前用户可读写：
     * POSIX 用 {@code rw-------}；Windows 尝试把 ACL 替换为当前用户一条 FULL 条目。
     * 不支持或失败时静默跳过（不影响可用性，文档不宣称系统级不可读）。
     */
    private static void restrictToOwner(Path path) {
        try {
            PosixFileAttributeView posix = Files.getFileAttributeView(path,
                    PosixFileAttributeView.class);
            if (posix != null) {
                posix.setPermissions(PosixFilePermissions.fromString("rw-------"));
                return;
            }
        } catch (Exception ignored) {
            // Windows 或受限文件系统：继续尝试 ACL
        }
        try {
            AclFileAttributeView aclView = Files.getFileAttributeView(path,
                    AclFileAttributeView.class);
            if (aclView == null) {
                return;
            }
            UserPrincipal owner = Files.getOwner(path);
            AclEntry ownerOnly = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build();
            aclView.setAcl(List.of(ownerOnly));
        } catch (Exception ignored) {
            // 尽力而为：权限收紧失败不影响密钥可用性，也绝不能让加密功能不可用
        }
    }

    /** 密钥存储失败（文件损坏/不可读写）；消息不含密钥字节。 */
    public static final class KeyStoreException extends RuntimeException {

        public KeyStoreException(String message) {
            super(message);
        }

        public KeyStoreException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

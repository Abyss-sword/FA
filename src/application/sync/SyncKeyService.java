package application.sync;

import application.backup.crypto.BackupCryptoException;
import application.backup.crypto.BackupKeyBundle;
import application.backup.crypto.LocalKeyProtector;
import application.backup.crypto.WorkspaceKeyStore;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * 同步密钥服务：从 {@link WorkspaceKeyStore} 读取 WMK，派生独立用途的同步密钥。
 *
 * <p>不缓存密钥；每次调用读取-派生-清零。绑定到与云备份相同的 dataRoot
 * （{@code registry.rootDir()}），保证读取的是同一份 backup-keys/keys.bin。</p>
 */
public final class SyncKeyService implements AutoCloseable {

    /** 一次派生结果；{@link #close()} 清零内部密钥。 */
    public static final class SyncKey implements AutoCloseable {
        private final int keyVersion;
        private final byte[] key;

        private SyncKey(int keyVersion, byte[] key) {
            this.keyVersion = keyVersion;
            this.key = key;
        }

        public int keyVersion() {
            return keyVersion;
        }

        /** 返回副本；调用方负责清零。 */
        public byte[] copyKey() {
            return Arrays.copyOf(key, key.length);
        }

        @Override
        public void close() {
            SyncKeyDerivation.wipe(key);
        }
    }

    private final WorkspaceKeyStore keyStore;

    public SyncKeyService(Path dataRoot, String localWorkspaceId, LocalKeyProtector protector) {
        try {
            this.keyStore = new WorkspaceKeyStore(dataRoot, localWorkspaceId, protector);
        } catch (BackupCryptoException e) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT,
                    "同步密钥库参数无效：" + e.getMessage(), e);
        }
    }

    public boolean hasKey() {
        try {
            return keyStore.hasKey();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public int currentKeyVersion() {
        try {
            return keyStore.currentKeyVersion();
        } catch (BackupCryptoException e) {
            throw map(e, "读取同步密钥版本失败");
        }
    }

    /** 当前版本同步密钥。 */
    public SyncKey current() {
        return forVersion(0);
    }

    /** 指定 WMK 版本的同步密钥；version &lt;= 0 表示当前版本。 */
    public SyncKey forVersion(int version) {
        BackupKeyBundle bundle = null;
        byte[] wmk = null;
        try {
            bundle = version <= 0 ? keyStore.current() : keyStore.forVersion(version);
            wmk = bundle.copyWmk();
            byte[] key = SyncKeyDerivation.derive(wmk, bundle.workspaceId(), bundle.keyVersion());
            return new SyncKey(bundle.keyVersion(), key);
        } catch (BackupCryptoException e) {
            throw map(e, "读取同步密钥失败");
        } finally {
            SyncKeyDerivation.wipe(wmk);
            if (bundle != null) {
                bundle.destroy();
            }
        }
    }

    @Override
    public void close() {
        // WorkspaceKeyStore 无常驻句柄；protector 归调用方所有。
    }

    private static SyncException map(BackupCryptoException e, String fallback) {
        return switch (e.code()) {
            case NO_KEY, KEY_STORE_UNAVAILABLE -> new SyncException(
                    SyncException.Code.KEY_UNAVAILABLE, fallback + "：本机备份密钥不可用", e);
            case INVALID_ARGUMENT -> new SyncException(
                    SyncException.Code.INVALID_ARGUMENT, fallback, e);
            default -> new SyncException(SyncException.Code.CORRUPT_STATE, fallback, e);
        };
    }
}

package application.cloud.credentials;

import application.backup.crypto.BackupCryptoException;
import application.backup.crypto.LocalKeyProtector;

/**
 * 备份密钥库的 Windows DPAPI（CurrentUser）保护器。
 *
 * <p>复用 {@link DpapiPowerShell} 的常驻 worker，但使用独立 entropy
 * {@value #ENTROPY}，与云令牌存储的 entropy 隔离：即使两类密文被互换，DPAPI 也无法解开。
 * 现有令牌存储的默认构造行为/entropy 保持不变。</p>
 *
 * <p>非 Windows、找不到 PowerShell 或 DPAPI 探针失败时 {@link #available()} 返回 false，
 * {@link #protect(byte[])}/{@link #unprotect(byte[])} 抛
 * {@link BackupCryptoException}（KEY_STORE_UNAVAILABLE），绝不返回明文或空数组冒充成功。</p>
 *
 * <p>DPAPI worker 的传输层只接受 ASCII 单行载荷；备份密钥库 JSON 全部由 ASCII 字段
 * （Base64、ISO-8601、字母数字工作区 ID）组成，满足该约束。异常消息只含固定文案。</p>
 */
public final class WindowsDpapiKeyProtector implements LocalKeyProtector, AutoCloseable {

    /** 备份密钥库专用 DPAPI entropy。 */
    public static final String ENTROPY = "FitnessAnalyzer|backup-key-store|v1";

    /** 人类可读适配器名。 */
    public static final String NAME = "Windows DPAPI（当前用户，备份密钥）";

    private final DpapiPowerShell dpapi;

    /** 生产构造：使用系统默认 Windows PowerShell。 */
    public WindowsDpapiKeyProtector() {
        this(DpapiPowerShell.resolveExecutable());
    }
    /**
     * 依赖注入构造（测试/嵌入）。
     *
     * @param powershellExecutable PowerShell 可执行文件；null/空白表示本机不可用
     */
    public WindowsDpapiKeyProtector(String powershellExecutable) {
        this.dpapi = new DpapiPowerShell(powershellExecutable, ENTROPY);
    }

    @Override
    public boolean available() {
        return DpapiPowerShell.isWindows() && dpapi.available();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public byte[] protect(byte[] plaintext) {
        if (plaintext == null) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "备份密钥保护载荷为空");
        }
        if (!available()) {
            throw unavailable();
        }
        try {
            byte[] blob = dpapi.protect(plaintext);
            if (blob == null || blob.length == 0) {
                throw unavailable();
            }
            return blob;
        } catch (BackupCryptoException e) {
            throw e;
        } catch (RuntimeException e) {
            throw unavailable();
        }
    }

    @Override
    public byte[] unprotect(byte[] blob) {
        if (blob == null || blob.length == 0) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "备份密钥保护内容为空");
        }
        if (!available()) {
            throw unavailable();
        }
        try {
            byte[] plaintext = dpapi.unprotect(blob);
            if (plaintext == null || plaintext.length == 0) {
                throw unavailable();
            }
            return plaintext;
        } catch (BackupCryptoException e) {
            throw e;
        } catch (RuntimeException e) {
            throw unavailable();
        }
    }

    /** 关闭常驻 DPAPI worker（幂等）；关闭后下一次调用会按需重建。 */
    @Override
    public void close() {
        dpapi.close();
    }

    private static BackupCryptoException unavailable() {
        return new BackupCryptoException(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                "Windows DPAPI 备份密钥保护不可用");
    }
}

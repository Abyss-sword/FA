package application.backup.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.credentials.WindowsDpapiKeyProtector;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class WindowsDpapiKeyProtectorTest {

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
                .startsWith("windows");
    }

    @Test
    @DisplayName("不可用保护器：available=false，protect/unprotect 失败闭合，绝不返回明文")
    void unavailableProtectorFailsClosed() {
        WindowsDpapiKeyProtector protector = new WindowsDpapiKeyProtector(
                "Z:\\fa-test-no-such-dir\\powershell.exe");
        try {
            assertFalse(protector.available());
            assertEquals(WindowsDpapiKeyProtector.NAME, protector.name());
            assertEquals("FitnessAnalyzer|backup-key-store|v1",
                    WindowsDpapiKeyProtector.ENTROPY);
            TestSupport.assertCode(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    () -> protector.protect(new byte[] {1, 2, 3}));
            TestSupport.assertCode(BackupCryptoException.Code.KEY_STORE_UNAVAILABLE,
                    () -> protector.unprotect(new byte[] {1, 2, 3}));
        } finally {
            protector.close();
        }
    }

    @Test
    @DisplayName("Windows 冒烟：真实 DPAPI 保护/解保护往返（不可用时跳过）")
    void windowsDpapiRoundTrip() {
        Assumptions.assumeTrue(isWindows(), "Windows DPAPI 冒烟测试仅在 Windows 运行");
        WindowsDpapiKeyProtector protector = new WindowsDpapiKeyProtector();
        try {
            Assumptions.assumeTrue(protector.available(), "本机 PowerShell/DPAPI 不可用");
            byte[] plaintext = ("{\"format\":\"FABK-KS1\",\"probe\":\""
                    + "a".repeat(64) + "\"}").getBytes(StandardCharsets.US_ASCII);
            byte[] blob = protector.protect(plaintext);
            assertNotEquals(0, blob.length);
            assertFalse(java.util.Arrays.equals(plaintext, blob));
            assertArrayEquals(plaintext, protector.unprotect(blob));
            System.out.println("[BACKUP-DPAPI] protect/unprotect roundtrip ok; blobBytes="
                    + blob.length);
        } finally {
            protector.close();
        }
    }

    @Test
    @DisplayName("protect(null) 参数错误；空 blob 不当作成功")
    void invalidInputsRejected() {
        WindowsDpapiKeyProtector protector = new WindowsDpapiKeyProtector(
                "Z:\\fa-test-no-such-dir\\powershell.exe");
        try {
            TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                    () -> protector.protect(null));
            TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                    () -> protector.unprotect(new byte[0]));
        } finally {
            protector.close();
        }
    }
}

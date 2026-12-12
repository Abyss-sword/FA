package application.backup.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RecoveryCredentialTest {

    @Test
    @DisplayName("生成/显示格式：28 个 Base32 字符，7 组×4，可解析回同一凭据")
    void generateAndDisplayFormat() {
        RecoveryCredential credential = RecoveryCredential.generate();
        String display = credential.displayForm();
        assertTrue(display.matches("[0-9A-HJKMNP-TV-Z]{4}(-[0-9A-HJKMNP-TV-Z]{4}){6}"),
                "显示格式不匹配: " + display);
        String compact = display.replace("-", "");
        assertTrue(compact.length() == 28);
        assertTrue(compact.chars().allMatch(c -> TestSupport.CROCKFORD.indexOf(c) >= 0),
                "必须只含 Crockford Base32 大写字符");
        RecoveryCredential parsed = RecoveryCredential.parse(display);
        assertTrue(credential.matches(parsed));
        assertTrue(parsed.matches(credential));
        assertFalse(credential.toString().contains(compact),
                "toString 不得输出凭据内容");
    }

    @Test
    @DisplayName("parse 归一化：忽略 '-'/空格、大小写不敏感、I/L→1、O→0")
    void parseNormalization() {
        RecoveryCredential credential = RecoveryCredential.generate();
        String display = credential.displayForm();
        String noisy = "  " + display.toLowerCase(Locale.ROOT).replace("-", " - ") + "  ";
        assertTrue(credential.matches(RecoveryCredential.parse(noisy)));

        String compact = display.replace("-", "");
        char[] aliased = compact.toCharArray();
        for (int index = 0; index < aliased.length; index++) {
            if (aliased[index] == '1') {
                aliased[index] = index % 2 == 0 ? 'I' : 'L';
            } else if (aliased[index] == '0') {
                aliased[index] = 'O';
            }
        }
        assertTrue(credential.matches(RecoveryCredential.parse(new String(aliased))));
    }

    @Test
    @DisplayName("错误校验位/长度/非法字符/非规范尾填充位均拒绝")
    void invalidCredentialsAreRejected() {
        RecoveryCredential credential = RecoveryCredential.generate();
        String compact = credential.displayForm().replace("-", "");

        char last = compact.charAt(27);
        int lastValue = TestSupport.CROCKFORD.indexOf(last);
        String badChecksum = compact.substring(0, 27)
                + TestSupport.CROCKFORD.charAt((lastValue + 1) % 32);
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> RecoveryCredential.parse(badChecksum));

        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> RecoveryCredential.parse(compact.substring(0, 27)));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> RecoveryCredential.parse(compact + "0"));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> RecoveryCredential.parse(compact.substring(0, 10) + "U"
                        + compact.substring(11)));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> RecoveryCredential.parse(compact.substring(0, 10) + "!"
                        + compact.substring(11)));
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> RecoveryCredential.parse(null));

        int value = TestSupport.crockfordValue(compact.charAt(25));
        char[] nonCanonical = compact.toCharArray();
        nonCanonical[25] = TestSupport.CROCKFORD.charAt(value | 1);
        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> RecoveryCredential.parse(new String(nonCanonical)));
    }

    @Test
    @DisplayName("secretBytes 返回副本；matches 对不同凭据为 false，对 null 为 false")
    void secretCopyAndMatches() {
        RecoveryCredential first = RecoveryCredential.generate();
        RecoveryCredential second = RecoveryCredential.generate();
        assertNotEquals(first.displayForm(), second.displayForm());
        assertTrue(first.matches(first));
        assertFalse(first.matches(second));
        assertFalse(first.matches(null));

        byte[] before = first.secretBytes();
        byte[] copy = first.secretBytes();
        copy[0] ^= 0xFF;
        assertArrayEquals(before, first.secretBytes(), "内部密钥不得被外部数组修改");
        assertTrue(first.matches(RecoveryCredential.parse(first.displayForm())));
    }

    @Test
    @DisplayName("确定性 16 字节熵的编码/解析往返")
    void deterministicRoundTrip() {
        RecoveryCredential credential = RecoveryCredential.fromSecret(TestSupport.filled(16, 9));
        RecoveryCredential parsed = RecoveryCredential.parse(credential.displayForm());
        assertArrayEquals(credential.secretBytes(), parsed.secretBytes());
        assertTrue(credential.matches(parsed));
    }
}

package application.backup.crypto;

import java.security.MessageDigest;
import java.util.Arrays;

/**
 * 128 位恢复凭据：显示为 7 组 × 4 个 Crockford Base32 字符（含 2 个校验字符）。
 *
 * <h2>编码算法</h2>
 * <ol>
 *   <li>16 字节（128 位）熵按大端位序编码为 26 个 Crockford Base32 字符；
 *       26×5=130 位，最后 3 个有效位占第 26 个字符的高 3 位，低 2 位必须为 0。</li>
 *   <li>对 16 字节熵做 SHA-256，取摘要前 10 位，再编码为 2 个 Base32 字符；
 *       于是 26 + 2 = 28 个字符，显示时每 4 个一组，共 7 组，用 '-' 连接。</li>
 *   <li>字母表为 Crockford Base32：{@code 0123456789ABCDEFGHJKMNPQRSTVWXYZ}；
 *       输入时大小写不敏感，{@code I}/{@code L} 归一化为 1，{@code O} 归一化为 0，
 *       并忽略 '-' 与空格。{@code U} 不在字母表中，视为非法字符。</li>
 *   <li>解析时除校验两个校验字符外，还验证第 26 个数据字符的低 2 个填充位为 0，
 *       拒绝非规范编码。</li>
 * </ol>
 *
 * <p>安全边界：恢复凭据等价于“离线解密备份”的能力，必须与密文分开保存；
 * 本类不提供日志/字符串输出明文凭据的路径，{@link #toString()} 只输出占位符。</p>
 */
public final class RecoveryCredential {

    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final int SECRET_BYTES = 16;
    private static final int DATA_CHARS = 26;
    private static final int TOTAL_CHARS = 28;
    private static final int GROUP_SIZE = 4;

    private final byte[] secret;

    private RecoveryCredential(byte[] secret) {
        this.secret = Arrays.copyOf(secret, SECRET_BYTES);
    }

    /** 用 SecureRandom 生成 128 位新凭据。 */
    public static RecoveryCredential generate() {
        return new RecoveryCredential(CryptoSupport.randomBytes(SECRET_BYTES));
    }

    /** 包内测试/恢复路径：从 16 字节熵构造（复制入参）。 */
    static RecoveryCredential fromSecret(byte[] secret) {
        if (secret == null || secret.length != SECRET_BYTES) {
            throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                    "恢复凭据熵长度必须为 16 字节");
        }
        return new RecoveryCredential(secret);
    }

    /**
     * 解析用户输入的显示形式；忽略 '-' 与空格，大小写不敏感，I/L→1、O→0。
     *
     * @throws BackupCryptoException 长度、字符、填充位或校验位不合法（INVALID_ARGUMENT）
     */
    public static RecoveryCredential parse(String display) {
        if (display == null) {
            throw invalid();
        }
        StringBuilder normalized = new StringBuilder(TOTAL_CHARS);
        for (int index = 0; index < display.length(); index++) {
            char c = display.charAt(index);
            if (c == '-' || c == ' ') {
                continue;
            }
            if (c > 0x7F) {
                throw invalid();
            }
            char upper = Character.toUpperCase(c);
            if (upper == 'I' || upper == 'L') {
                upper = '1';
            } else if (upper == 'O') {
                upper = '0';
            }
            normalized.append(upper);
        }
        if (normalized.length() != TOTAL_CHARS) {
            throw invalid();
        }
        char[] chars = normalized.toString().toCharArray();
        for (char c : chars) {
            if (valueOf(c) < 0) {
                throw invalid();
            }
        }
        if ((valueOf(chars[DATA_CHARS - 1]) & 0x03) != 0) {
            throw invalid();
        }
        byte[] secret = decodeData(chars);
        int expectedChecksum = checksum(secret);
        int actualChecksum = (valueOf(chars[TOTAL_CHARS - 2]) << 5)
                | valueOf(chars[TOTAL_CHARS - 1]);
        int diff = expectedChecksum ^ actualChecksum;
        if (diff != 0) {
            CryptoSupport.wipe(secret);
            throw invalid();
        }
        return new RecoveryCredential(secret);
    }

    /** 人类可读形式，例如 {@code ABCD-EFGH-JKMN-PQRS-TVWX-YZ01-2345}。 */
    public String displayForm() {
        String compact = compactForm();
        StringBuilder out = new StringBuilder(TOTAL_CHARS + TOTAL_CHARS / GROUP_SIZE - 1);
        for (int index = 0; index < compact.length(); index++) {
            if (index > 0 && index % GROUP_SIZE == 0) {
                out.append('-');
            }
            out.append(compact.charAt(index));
        }
        return out.toString();
    }

    /** 返回 16 字节熵副本；调用方负责用后清零。 */
    public byte[] secretBytes() {
        return Arrays.copyOf(secret, SECRET_BYTES);
    }

    /** 常量时间比较两个凭据的 128 位熵。 */
    public boolean matches(RecoveryCredential other) {
        return other != null && MessageDigest.isEqual(secret, other.secret);
    }

    @Override
    public String toString() {
        return "RecoveryCredential[<redacted>]";
    }

    private String compactForm() {
        char[] out = new char[TOTAL_CHARS];
        int buffer = 0;
        int bits = 0;
        int position = 0;
        for (byte value : secret) {
            buffer = (buffer << 8) | (value & 0xFF);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                out[position++] = ALPHABET[(buffer >>> bits) & 0x1F];
                buffer &= (1 << bits) - 1;
            }
        }
        if (bits > 0) {
            out[position++] = ALPHABET[(buffer << (5 - bits)) & 0x1F];
        }
        if (position != DATA_CHARS) {
            throw new IllegalStateException("恢复凭据编码长度异常");
        }
        int check = checksum(secret);
        out[position++] = ALPHABET[(check >>> 5) & 0x1F];
        out[position++] = ALPHABET[check & 0x1F];
        if (position != TOTAL_CHARS) {
            throw new IllegalStateException("恢复凭据校验长度异常");
        }
        return new String(out);
    }

    private static byte[] decodeData(char[] chars) {
        byte[] out = new byte[SECRET_BYTES];
        int buffer = 0;
        int bits = 0;
        int position = 0;
        for (int index = 0; index < DATA_CHARS; index++) {
            int value = valueOf(chars[index]);
            if (value < 0) {
                throw invalid();
            }
            buffer = (buffer << 5) | value;
            bits += 5;
            while (bits >= 8) {
                bits -= 8;
                out[position++] = (byte) ((buffer >>> bits) & 0xFF);
                buffer &= (1 << bits) - 1;
            }
        }
        if (position != SECRET_BYTES || bits != 2 || buffer != 0) {
            CryptoSupport.wipe(out);
            throw invalid();
        }
        return out;
    }

    /** SHA-256(16B) 前 10 位。 */
    private static int checksum(byte[] secret) {
        byte[] digest = CryptoSupport.sha256(secret);
        try {
            return ((digest[0] & 0xFF) << 2) | ((digest[1] & 0xFF) >>> 6);
        } finally {
            CryptoSupport.wipe(digest);
        }
    }

    private static int valueOf(char c) {
        return switch (Character.toUpperCase(c)) {
            case '0', 'O' -> 0;
            case '1', 'I', 'L' -> 1;
            case '2' -> 2;
            case '3' -> 3;
            case '4' -> 4;
            case '5' -> 5;
            case '6' -> 6;
            case '7' -> 7;
            case '8' -> 8;
            case '9' -> 9;
            case 'A' -> 10;
            case 'B' -> 11;
            case 'C' -> 12;
            case 'D' -> 13;
            case 'E' -> 14;
            case 'F' -> 15;
            case 'G' -> 16;
            case 'H' -> 17;
            case 'J' -> 18;
            case 'K' -> 19;
            case 'M' -> 20;
            case 'N' -> 21;
            case 'P' -> 22;
            case 'Q' -> 23;
            case 'R' -> 24;
            case 'S' -> 25;
            case 'T' -> 26;
            case 'V' -> 27;
            case 'W' -> 28;
            case 'X' -> 29;
            case 'Y' -> 30;
            case 'Z' -> 31;
            default -> -1;
        };
    }

    private static BackupCryptoException invalid() {
        return new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                "恢复凭据格式或校验位不合法");
    }
}

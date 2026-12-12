package service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** 照片密钥恢复：把 vault/photo.key 导出为“口令加密”的独立恢复文件，并可校验后恢复。 */
public final class PhotoKeyRecoveryService {

    public static final String MAGIC = "FAKR1";
    public static final int FORMAT_VERSION = 1;
    public static final int PBKDF2_ITERATIONS = 210_000;
    public static final int SALT_BYTES = 16;
    public static final int IV_BYTES = 12;
    public static final int TAG_BITS = 128;

    /** 恢复失败（口令错误、文件损坏、拒绝覆盖已有不同密钥）。 */
    public static final class RecoveryException extends RuntimeException {
        public RecoveryException(String message) { super(message); }
        public RecoveryException(String message, Throwable cause) { super(message, cause); }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private PhotoKeyRecoveryService() {
    }

    /** 导出当前照片密钥；目标文件必须不存在，口令不能为空。 */
    public static void exportKey(Path target, char[] passphrase) {
        if (target == null || passphrase == null || passphrase.length == 0) {
            throw new IllegalArgumentException("恢复文件目标与口令不能为空");
        }
        Path keyPath = PhotoVaultKeyStore.keyPath();
        if (!Files.isRegularFile(keyPath)) {
            throw new RecoveryException("照片密钥不存在，无法导出");
        }
        byte[] keyFile = null;
        byte[] keyBytes = null;
        byte[] salt = new byte[SALT_BYTES];
        byte[] iv = new byte[IV_BYTES];
        try {
            keyFile = Files.readAllBytes(keyPath);
            keyBytes = Arrays.copyOfRange(keyFile, PhotoVaultKeyStore.HEADER_BYTES,
                    PhotoVaultKeyStore.HEADER_BYTES + PhotoVaultKeyStore.KEY_BYTES);
            RANDOM.nextBytes(salt);
            RANDOM.nextBytes(iv);
            SecretKey derived = derive(passphrase, salt);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, derived, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD((MAGIC + ":" + FORMAT_VERSION).getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(keyBytes);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(buffer)) {
                out.write(MAGIC.getBytes(StandardCharsets.US_ASCII));
                out.writeByte(FORMAT_VERSION);
                out.writeInt(PBKDF2_ITERATIONS);
                out.write(salt);
                out.write(iv);
                out.write(ciphertext);
            }
            Path parent = target.toAbsolutePath().normalize().getParent();
            if (parent != null) Files.createDirectories(parent);
            Path temp = Files.createTempFile(parent, "photo-key-", ".tmp");
            try {
                Files.write(temp, buffer.toByteArray());
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException | GeneralSecurityException failure) {
            throw new RecoveryException("导出照片密钥失败：" + failure.getMessage(), failure);
        } finally {
            wipe(keyFile);
            wipe(keyBytes);
        }
    }

    /**
     * 从恢复文件恢复密钥。
     *
     * <p>若当前已有不同密钥且 {@code allowReplace=false}，拒绝覆盖；覆盖会使现有照片无法解密。</p>
     */
    public static boolean importKey(Path source, char[] passphrase, boolean allowReplace) {
        if (source == null || !Files.isRegularFile(source) || passphrase == null
                || passphrase.length == 0) {
            throw new RecoveryException("恢复文件不存在或口令为空");
        }
        byte[] restored = null;
        try {
            byte[] data = Files.readAllBytes(source);
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
                byte[] magic = new byte[MAGIC.length()];
                in.readFully(magic);
                if (!MAGIC.equals(new String(magic, StandardCharsets.US_ASCII))) {
                    throw new RecoveryException("不是有效的照片密钥恢复文件");
                }
                int version = in.readUnsignedByte();
                if (version != FORMAT_VERSION) {
                    throw new RecoveryException("不支持的恢复文件版本：" + version);
                }
                int iterations = in.readInt();
                if (iterations < 100_000 || iterations > 2_000_000) {
                    throw new RecoveryException("恢复文件迭代次数异常");
                }
                byte[] salt = new byte[SALT_BYTES];
                byte[] iv = new byte[IV_BYTES];
                in.readFully(salt);
                in.readFully(iv);
                byte[] ciphertext = in.readAllBytes();
                SecretKey derived = derive(passphrase, salt, iterations);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, derived, new GCMParameterSpec(TAG_BITS, iv));
                cipher.updateAAD((MAGIC + ":" + FORMAT_VERSION).getBytes(StandardCharsets.UTF_8));
                restored = cipher.doFinal(ciphertext);
            }
            if (restored.length != PhotoVaultKeyStore.KEY_BYTES) {
                throw new RecoveryException("恢复出的密钥长度异常");
            }
            Path keyPath = PhotoVaultKeyStore.keyPath();
            if (Files.isRegularFile(keyPath)) {
                byte[] current = Files.readAllBytes(keyPath);
                byte[] currentKey = Arrays.copyOfRange(current, PhotoVaultKeyStore.HEADER_BYTES,
                        PhotoVaultKeyStore.HEADER_BYTES + PhotoVaultKeyStore.KEY_BYTES);
                boolean same = Arrays.equals(currentKey, restored);
                wipe(current);
                wipe(currentKey);
                if (same) {
                    return true;
                }
                if (!allowReplace) {
                    throw new RecoveryException("当前已有不同的照片密钥；覆盖会使现有照片无法解密");
                }
            }
            Path parent = keyPath.getParent();
            Files.createDirectories(parent);
            byte[] file = new byte[PhotoVaultKeyStore.FILE_BYTES];
            System.arraycopy(PhotoVaultKeyStore.KEY_MAGIC.getBytes(StandardCharsets.US_ASCII), 0,
                    file, 0, PhotoVaultKeyStore.KEY_MAGIC.length());
            file[PhotoVaultKeyStore.KEY_MAGIC.length()] = (byte) PhotoVaultKeyStore.KEY_FORMAT_VERSION;
            System.arraycopy(restored, 0, file, PhotoVaultKeyStore.HEADER_BYTES,
                    PhotoVaultKeyStore.KEY_BYTES);
            Path temp = Files.createTempFile(parent, "photo-key-restore-", ".tmp");
            try {
                Files.write(temp, file);
                Files.move(temp, keyPath, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                wipe(file);
                Files.deleteIfExists(temp);
            }
            PhotoVaultKeyStore.resetForTesting();
            return true;
        } catch (java.util.zip.ZipException | javax.crypto.AEADBadTagException badPassphrase) {
            throw new RecoveryException("口令错误或恢复文件损坏", badPassphrase);
        } catch (GeneralSecurityException failure) {
            throw new RecoveryException("口令错误或恢复文件损坏", failure);
        } catch (IOException failure) {
            throw new RecoveryException("读取/写入照片密钥失败：" + failure.getMessage(), failure);
        } finally {
            wipe(restored);
        }
    }

    private static SecretKey derive(char[] passphrase, byte[] salt) throws GeneralSecurityException {
        return derive(passphrase, salt, PBKDF2_ITERATIONS);
    }

    private static SecretKey derive(char[] passphrase, byte[] salt, int iterations)
            throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, iterations, 256);
        try {
            return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded(), "AES");
        } finally {
            spec.clearPassword();
        }
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }
}

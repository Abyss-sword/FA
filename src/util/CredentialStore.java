package util;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 本机 AI API Key 存储：与偏好文件分离，AES-GCM 加密后写入数据目录，
 * 不进入普通文本备份；密钥由当前系统用户信息派生（本地防护，非跨机可迁移）。
 */
public final class CredentialStore {

    private static final String FILE_NAME = "ai_credential.dat";

    private CredentialStore() {
    }

    private static Path file() {
        return StoragePaths.dataDir().resolve(FILE_NAME);
    }

    public static void save(String secret) {
        if (secret == null || secret.isBlank()) {
            clear();
            return;
        }
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
            String value = Base64.getEncoder().encodeToString(iv) + ":"
                    + Base64.getEncoder().encodeToString(encrypted);
            Path path = file();
            Files.createDirectories(path.getParent());
            Files.writeString(path, value, StandardCharsets.UTF_8);
        } catch (Exception e) {
            AppLog.error("保存 API Key 失败", e);
        }
    }

    public static String load() {
        Path path = file();
        if (!Files.exists(path)) {
            return "";
        }
        try {
            String value = Files.readString(path, StandardCharsets.UTF_8).trim();
            String[] parts = value.split(":", 2);
            if (parts.length != 2) {
                return "";
            }
            byte[] iv = Base64.getDecoder().decode(parts[0]);
            byte[] encrypted = Base64.getDecoder().decode(parts[1]);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) {
            AppLog.warn("读取 API Key 失败：" + e.getMessage());
            return "";
        }
    }

    public static void clear() {
        try {
            Files.deleteIfExists(file());
        } catch (IOException e) {
            AppLog.warn("清除 API Key 失败：" + e.getMessage());
        }
    }

    private static SecretKeySpec key() throws Exception {
        String material = System.getProperty("user.name", "user") + "|"
                + System.getProperty("user.home", ".") + "|FitnessAnalyzer";
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(material.getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(digest, "AES");
    }
}

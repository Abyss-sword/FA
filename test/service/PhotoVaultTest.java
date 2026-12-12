package service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import util.StoragePaths;

/**
 * {@link PhotoVault} 加密回归（M3 PH-01）：AES-GCM 往返、密文无明文特征、错误密钥/篡改失败、
 * 缩略图加密、密钥文件位置与格式、越界目标拒绝、明确异常。
 */
class PhotoVaultTest {

    private static final byte[] JPEG_MAGIC = new byte[] {
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
    private static final byte[] PNG_MAGIC = new byte[] {
            (byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47};
    private static final String PLAINTEXT_MARKER = "SECRET-PIXEL-MARKER-9f3a";

    @TempDir
    Path tempDir;

    private Path dataDir;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        PhotoVaultKeyStore.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        PhotoVaultKeyStore.resetForTesting();
    }

    @Test
    @DisplayName("加密往返：解密字节与源文件一致、摘要一致、文件头符合 FAPV1 格式")
    void encryptDecryptRoundTrip() throws Exception {
        Path source = tempDir.resolve("source-photo.jpg");
        byte[] plain = sampleImageBytes();
        Files.write(source, plain);
        Path target = PhotoVault.newPhotoPath(UUID.randomUUID().toString());

        Path encrypted = PhotoVault.encryptFile(source, target);
        assertEquals(target, encrypted);
        assertTrue(Files.isRegularFile(encrypted));
        assertTrue(Files.size(encrypted) >= PhotoVault.HEADER_BYTES + PhotoVault.TAG_BYTES);

        byte[] file = Files.readAllBytes(encrypted);
        assertEquals("FAPV1", new String(file, 0, 5, StandardCharsets.US_ASCII));
        assertEquals(PhotoVault.FORMAT_VERSION, file[5] & 0xFF);

        byte[] decrypted = PhotoVault.decryptToBytes(encrypted);
        assertArrayEquals(plain, decrypted, "解密结果应与源文件完全一致");
        assertEquals(PhotoVault.sha256(plain), PhotoVault.sha256(decrypted));
        assertTrue(PhotoVault.verify(encrypted), "合法密文应通过完整性校验");
    }

    @Test
    @DisplayName("密文不含 JPEG/PNG magic、不含原像素标记与文件名明文")
    void ciphertextContainsNoPlaintextOrMagic() throws Exception {
        Path source = tempDir.resolve("secret-source-name.jpg");
        byte[] plain = sampleImageBytes();
        Files.write(source, plain);
        Path target = PhotoVault.newPhotoPath(UUID.randomUUID().toString());
        PhotoVault.encryptFile(source, target);

        byte[] ciphertext = Files.readAllBytes(target);
        assertFalse(contains(ciphertext, JPEG_MAGIC), "密文不应含 JPEG magic");
        assertFalse(contains(ciphertext, PNG_MAGIC), "密文不应含 PNG magic");
        String asLatin1 = new String(ciphertext, StandardCharsets.ISO_8859_1);
        assertFalse(asLatin1.contains(PLAINTEXT_MARKER), "密文不应含原像素标记");
        assertFalse(asLatin1.contains("secret-source-name"), "密文不应含原文件名");
        assertFalse(contains(ciphertext, plain), "密文不应直接包含完整明文");
    }

    @Test
    @DisplayName("错误密钥：替换密钥文件后解密明确失败，不静默返回空数据")
    void wrongKeyFailsClearly() throws Exception {
        Path target = PhotoVault.newPhotoPath(UUID.randomUUID().toString());
        PhotoVault.encryptBytes(sampleImageBytes(), target);

        // 写入另一把格式合法但内容不同的密钥，并清空进程缓存。
        byte[] replacement = new byte[PhotoVaultKeyStore.FILE_BYTES];
        replacement[0] = (byte) 'F';
        replacement[1] = (byte) 'A';
        replacement[2] = (byte) 'P';
        replacement[3] = (byte) 'K';
        replacement[4] = (byte) PhotoVaultKeyStore.KEY_FORMAT_VERSION;
        byte[] otherKey = new byte[PhotoVaultKeyStore.KEY_BYTES];
        new SecureRandom().nextBytes(otherKey);
        System.arraycopy(otherKey, 0, replacement, PhotoVaultKeyStore.HEADER_BYTES, otherKey.length);
        Files.write(PhotoVaultKeyStore.keyPath(), replacement);
        PhotoVaultKeyStore.resetForTesting();

        PhotoVault.VaultException failure = assertThrows(PhotoVault.VaultException.class,
                () -> PhotoVault.decryptToBytes(target));
        assertTrue(failure.getMessage().contains("解密失败"),
                "错误密钥应明确报解密失败：" + failure.getMessage());
        assertFalse(PhotoVault.verify(target), "错误密钥下 verify 应为 false");
    }

    @Test
    @DisplayName("篡改检测：翻转密文字节或破坏文件头都会认证失败")
    void tamperedFileFails() throws Exception {
        Path target = PhotoVault.newPhotoPath(UUID.randomUUID().toString());
        PhotoVault.encryptBytes(sampleImageBytes(), target);
        byte[] file = Files.readAllBytes(target);

        byte[] tampered = file.clone();
        tampered[tampered.length - 1] = (byte) (tampered[tampered.length - 1] ^ 0x01);
        Path tamperedFile = PhotoVault.newPhotoPath(UUID.randomUUID().toString());
        Files.write(tamperedFile, tampered, StandardOpenOption.CREATE_NEW);
        assertThrows(PhotoVault.VaultException.class, () -> PhotoVault.decryptToBytes(tamperedFile));
        assertFalse(PhotoVault.verify(tamperedFile));

        byte[] corruptedHeader = file.clone();
        corruptedHeader[0] = (byte) 'X';
        Path headerFile = PhotoVault.newPhotoPath(UUID.randomUUID().toString());
        Files.write(headerFile, corruptedHeader, StandardOpenOption.CREATE_NEW);
        PhotoVault.VaultException headerFailure = assertThrows(PhotoVault.VaultException.class,
                () -> PhotoVault.decryptToBytes(headerFile));
        assertTrue(headerFailure.getMessage().contains("magic"),
                "损坏文件头应报 magic 不匹配：" + headerFailure.getMessage());
    }

    @Test
    @DisplayName("密钥文件：位于 <data>/vault/photo.key、格式 FAPK+版本+32 字节、不在 photos 目录内")
    void keyFileLocationAndFormat() throws Exception {
        SecretKey first = PhotoVaultKeyStore.loadOrCreate();
        Path keyPath = PhotoVaultKeyStore.keyPath();
        assertTrue(Files.isRegularFile(keyPath), "首次使用应生成密钥文件");
        assertEquals(dataDir.resolve("vault").resolve("photo.key").toAbsolutePath().normalize(),
                keyPath.toAbsolutePath().normalize());
        assertFalse(keyPath.toAbsolutePath().normalize()
                        .startsWith(dataDir.resolve("photos").toAbsolutePath().normalize()),
                "密钥不得位于 photos 目录（避免随照片备份）");

        byte[] file = Files.readAllBytes(keyPath);
        assertEquals(PhotoVaultKeyStore.FILE_BYTES, file.length, "密钥文件长度应为 37 字节");
        assertEquals("FAPK", new String(file, 0, 4, StandardCharsets.US_ASCII));
        assertEquals(PhotoVaultKeyStore.KEY_FORMAT_VERSION, file[4] & 0xFF);

        // 缓存清空后仍读到同一把密钥：用第一把密钥加密，重载后可解密。
        Path encrypted = PhotoVault.newPhotoPath(UUID.randomUUID().toString());
        PhotoVault.encryptBytes(new byte[] {1, 2, 3}, encrypted);
        PhotoVaultKeyStore.resetForTesting();
        assertEquals(first, PhotoVaultKeyStore.loadOrCreate(), "重新加载应得到同一把密钥");
        assertArrayEquals(new byte[] {1, 2, 3}, PhotoVault.decryptToBytes(encrypted));
    }

    @Test
    @DisplayName("缩略图：最大边 320 缩放后同样加密，解密可还原缩略图像素")
    void thumbnailIsScaledAndEncrypted() throws Exception {
        byte[] original = jpegBytes(640, 480);
        byte[] thumbnail = PhotoVault.thumbnailJpeg(original, PhotoVault.THUMBNAIL_MAX_SIDE);
        BufferedImage image = PhotoVault.decodeImage(thumbnail);
        assertEquals(PhotoVault.THUMBNAIL_MAX_SIDE, image.getWidth());
        assertEquals(240, image.getHeight(), "应保持 4:3 宽高比");

        Path target = PhotoVault.newThumbnailPath(UUID.randomUUID().toString());
        PhotoVault.encryptBytes(thumbnail, target);
        byte[] decrypted = PhotoVault.decryptToBytes(target);
        assertArrayEquals(thumbnail, decrypted);
        assertFalse(contains(Files.readAllBytes(target), JPEG_MAGIC), "缩略图密文也不应含 magic");
    }

    @Test
    @DisplayName("拒绝写照片库以外路径；源文件缺失/无法识别时给明确错误")
    void rejectsOutsideTargetsAndMissingSources() throws Exception {
        Path outside = tempDir.resolve("outside.bin");
        assertThrows(PhotoVault.VaultException.class,
                () -> PhotoVault.encryptBytes(new byte[] {1, 2}, outside));
        assertFalse(Files.exists(outside), "越界目标不应被创建");

        assertThrows(PhotoVault.VaultException.class, () -> PhotoVault.encryptFile(
                tempDir.resolve("missing.jpg"), PhotoVault.newPhotoPath(UUID.randomUUID().toString())));

        PhotoVault.VaultException decodeFailure = assertThrows(PhotoVault.VaultException.class,
                () -> PhotoVault.decodeImage("not an image".getBytes(StandardCharsets.UTF_8)));
        assertTrue(decodeFailure.getMessage().contains("图片格式"),
                "无法识别图片应给明确错误：" + decodeFailure.getMessage());
    }

    @Test
    @DisplayName("SHA-256 标准测试向量与路径越界防护")
    void sha256KnownVectorAndPathGuard() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                PhotoVault.sha256("abc".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(PhotoVault.VaultException.class,
                () -> PhotoVault.resolveStoredPath("photos/other/plain.jpg"));
        assertThrows(PhotoVault.VaultException.class, () -> PhotoVault.resolveStoredPath("../x.fapv"));
        Path vaultFile = PhotoVault.newPhotoPath(UUID.randomUUID().toString());
        String stored = PhotoVault.relativePath(vaultFile);
        assertTrue(stored.startsWith("photos/vault/"), "数据库路径应为相对 photos/vault：" + stored);
        assertEquals(vaultFile.toAbsolutePath().normalize(),
                PhotoVault.resolveStoredPath(stored).toAbsolutePath().normalize());
    }

    // ---- 测试数据 ----

    /** 合法 JPEG + 尾部附加明文标记：便于验证密文里没有明文。 */
    private static byte[] sampleImageBytes() {
        try {
            byte[] jpeg = jpegBytes(64, 48);
            byte[] marker = PLAINTEXT_MARKER.getBytes(StandardCharsets.US_ASCII);
            byte[] result = Arrays.copyOf(jpeg, jpeg.length + marker.length);
            System.arraycopy(marker, 0, result, jpeg.length, marker.length);
            return result;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] jpegBytes(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(20, 120, 60));
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(Color.WHITE);
            graphics.drawString(PLAINTEXT_MARKER, 4, height / 2);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpg", output), "测试环境应能写出 JPEG");
        return output.toByteArray();
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || haystack.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}

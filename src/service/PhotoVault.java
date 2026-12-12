package service;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

import util.StoragePaths;

/**
 * 本地加密照片文件（M3 PH-01）：AES-256/GCM 单文件加解密与缩略图生成。
 *
 * <p>文件格式（全部为明文头 + 密文，头不包含任何图片内容）：</p>
 * <pre>
 *   offset 0     magic "FAPV1"（5 字节 ASCII）
 *   offset 5     format version = 1（1 字节）
 *   offset 6     IV（12 字节，每次加密随机生成）
 *   offset 18    AES-GCM 密文（含 16 字节认证 tag）
 * </pre>
 *
 * <p>安全约定：</p>
 * <ul>
 *   <li>密钥来自 {@link PhotoVaultKeyStore}（{@code <数据目录>/vault/photo.key}），本类不落盘密钥；</li>
 *   <li>magic + version + IV 作为 GCM 的 AAD 参与认证，篡改文件头同样会解密失败；</li>
 *   <li>解密失败抛 {@link VaultException}（明确错误，不静默返回空图/占位图）；异常消息不含密钥与明文；</li>
 *   <li><b>只允许</b>把加密文件写进照片库目录 {@code <数据目录>/photos/vault/}；导入时只复制内容，
 *       不保留任何外部源路径引用；</li>
 *   <li>缩略图同样加密存储，最大边 {@value #THUMBNAIL_MAX_SIDE} 像素，仅用于列表/对比预览；</li>
 *   <li>本类不做任何网络访问，也不从照片推断体脂/体型评分。</li>
 * </ul>
 */
public final class PhotoVault {

    /** 加密文件 magic。 */
    public static final String MAGIC = "FAPV1";

    /** 加密文件格式版本。 */
    public static final int FORMAT_VERSION = 1;

    /** GCM IV 字节数。 */
    public static final int IV_BYTES = 12;

    /** GCM 认证 tag 字节数（128 bit）。 */
    public static final int TAG_BYTES = 16;

    /** 明文头总长度（magic + version + IV）。 */
    public static final int HEADER_BYTES = MAGIC.length() + 1 + IV_BYTES;

    /** 缩略图最大边长（像素）。 */
    public static final int THUMBNAIL_MAX_SIDE = 320;

    /** 加密照片文件扩展名。 */
    public static final String ENCRYPTED_EXTENSION = ".fapv";

    /** 明文照片大小上限（防御异常文件一次性读入内存）；超出时明确报错。 */
    public static final long MAX_SOURCE_BYTES = 64L * 1024L * 1024L;

    private static final byte[] MAGIC_BYTES = MAGIC.getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String DATA_PHOTOS_DIR = "photos";
    private static final String DATA_VAULT_DIR = "vault";

    private PhotoVault() {
    }

    /** 加密照片库目录 {@code <数据目录>/photos/vault}。 */
    public static Path vaultDir() {
        return StoragePaths.dataDir().resolve(DATA_PHOTOS_DIR).resolve(DATA_VAULT_DIR);
    }

    /** 原图加密文件路径（由 uuid 决定；目标必须不存在）。 */
    public static Path newPhotoPath(String uuid) {
        return vaultDir().resolve(safeUuid(uuid) + ENCRYPTED_EXTENSION);
    }

    /** 缩略图加密文件路径（由 uuid 决定；目标必须不存在）。 */
    public static Path newThumbnailPath(String uuid) {
        return vaultDir().resolve(safeUuid(uuid) + ".thumb" + ENCRYPTED_EXTENSION);
    }

    /**
     * 加密文件相对数据目录的路径（正斜杠，存数据库用）；文件必须在照片库目录内。
     *
     * @throws VaultException 路径不在照片库目录内
     */
    public static String relativePath(Path vaultFile) {
        Path dataDir = StoragePaths.dataDir().toAbsolutePath().normalize();
        Path absolute = vaultFile.toAbsolutePath().normalize();
        if (!absolute.startsWith(dataDir) || !isInsideVault(absolute)) {
            throw new VaultException("加密照片只能位于照片库目录内");
        }
        return dataDir.relativize(absolute).toString().replace((char) 92, (char) 47);
    }

    /**
     * 把数据库中的相对路径还原为绝对路径；兼容历史绝对路径，但两种形式都必须位于照片库目录内。
     *
     * @throws VaultException 路径为空、越界或不在照片库目录内
     */
    public static Path resolveStoredPath(String storedPath) {
        if (storedPath == null || storedPath.isBlank()) {
            throw new VaultException("照片加密文件路径为空");
        }
        Path relative = Path.of(storedPath.trim());
        Path absolute = relative.isAbsolute()
                ? relative.normalize()
                : StoragePaths.dataDir().resolve(relative).toAbsolutePath().normalize();
        if (!isInsideVault(absolute)) {
            throw new VaultException("照片路径不在加密照片库内，拒绝读取");
        }
        return absolute;
    }

    /** 路径是否位于照片库目录内（不存在也按路径判断）。 */
    public static boolean isInsideVault(Path path) {
        if (path == null) {
            return false;
        }
        Path vault = vaultDir().toAbsolutePath().normalize();
        return path.toAbsolutePath().normalize().startsWith(vault);
    }

    /**
     * 加密源文件到目标文件；源文件只读取，不在数据目录留下明文副本。
     *
     * @param source 用户选择的明文照片文件（只读）
     * @param target 目标加密文件，必须在 {@link #vaultDir()} 内且尚不存在
     * @return 目标文件路径
     * @throws VaultException 源文件缺失、目标越界、已存在或加解密失败
     */
    public static Path encryptFile(Path source, Path target) {
        if (source == null || !Files.isRegularFile(source)) {
            throw new VaultException("照片源文件缺失或不是普通文件");
        }
        byte[] plain;
        try {
            long size = Files.size(source);
            if (size > MAX_SOURCE_BYTES) {
                throw new VaultException("照片文件过大，无法导入加密照片库");
            }
            plain = Files.readAllBytes(source);
        } catch (IOException e) {
            throw new VaultException("读取照片源文件失败", e);
        }
        return encryptBytes(plain, target);
    }

    /**
     * 加密内存字节（例如缩略图）到目标文件；目标规则同 {@link #encryptFile(Path, Path)}。
     *
     * @param plain  明文字节（可为图片或缩略图）
     * @param target 目标加密文件，必须在 {@link #vaultDir()} 内且尚不存在
     * @return 目标文件路径
     * @throws VaultException 参数非法、目标越界/已存在或加密失败
     */
    public static Path encryptBytes(byte[] plain, Path target) {
        if (plain == null || plain.length == 0) {
            throw new VaultException("待加密内容为空");
        }
        if (plain.length > MAX_SOURCE_BYTES) {
            throw new VaultException("待加密照片超过大小上限，无法导入加密照片库");
        }
        ensureVaultTarget(target);
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        byte[] header = new byte[HEADER_BYTES];
        System.arraycopy(MAGIC_BYTES, 0, header, 0, MAGIC_BYTES.length);
        header[MAGIC_BYTES.length] = (byte) FORMAT_VERSION;
        System.arraycopy(iv, 0, header, MAGIC_BYTES.length + 1, IV_BYTES);
        byte[] ciphertext = encrypt(plain, iv, header);
        try {
            Files.createDirectories(target.toAbsolutePath().normalize().getParent());
            try (var out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                out.write(header);
                out.write(ciphertext);
            }
            return target;
        } catch (IOException e) {
            deleteQuietly(target);
            throw new VaultException("写入加密照片失败", e);
        }
    }

    /**
     * 解密文件为原始字节；认证失败（错误密钥/文件被篡改）抛 {@link VaultException}，绝不静默。
     *
     * @param encrypted 加密文件路径
     * @return 原始明文字节
     * @throws VaultException 文件缺失、格式非法、密钥不匹配或被篡改
     */
    public static byte[] decryptToBytes(Path encrypted) {
        if (encrypted == null || !Files.isRegularFile(encrypted)) {
            throw new VaultException("加密照片文件缺失");
        }
        byte[] data;
        try {
            if (Files.size(encrypted) > MAX_SOURCE_BYTES + HEADER_BYTES + TAG_BYTES) {
                throw new VaultException("加密照片文件大小异常");
            }
            data = Files.readAllBytes(encrypted);
        } catch (IOException e) {
            throw new VaultException("读取加密照片失败", e);
        }
        try {
            if (data.length < HEADER_BYTES + TAG_BYTES) {
                throw new VaultException("加密照片文件不完整");
            }
            for (int i = 0; i < MAGIC_BYTES.length; i++) {
                if (data[i] != MAGIC_BYTES[i]) {
                    throw new VaultException("加密照片 magic 不匹配，可能不是本应用的加密照片");
                }
            }
            if ((data[MAGIC_BYTES.length] & 0xFF) != FORMAT_VERSION) {
                throw new VaultException("加密照片格式版本不支持："
                        + (data[MAGIC_BYTES.length] & 0xFF));
            }
            byte[] iv = Arrays.copyOfRange(data, MAGIC_BYTES.length + 1, HEADER_BYTES);
            byte[] header = Arrays.copyOfRange(data, 0, HEADER_BYTES);
            return decrypt(data, iv, header);
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    /** 校验加密文件能否用当前密钥解开；任何异常都返回 false（仅用于完整性探测，不替代解密报错）。 */
    public static boolean verify(Path encrypted) {
        try {
            byte[] plain = decryptToBytes(encrypted);
            Arrays.fill(plain, (byte) 0);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 明文字节 SHA-256（小写 hex）；用于登记时核对原图完整性，不是加密算法。 */
    public static String sha256(byte[] data) {
        if (data == null) {
            throw new VaultException("待计算摘要的内容为空");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("运行环境缺少 SHA-256 实现", e);
        }
    }

    /**
     * 解码图片字节（JPEG/PNG 等 ImageIO 支持的格式）；无法识别时抛明确异常。
     *
     * @param imageBytes 图片文件字节
     * @return 解码后的图片（调用方负责后续缩放/缩略图）
     */
    public static BufferedImage decodeImage(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new VaultException("照片内容为空");
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (image == null) {
                throw new VaultException("无法识别的图片格式（仅支持 ImageIO 可解码的 JPEG/PNG）");
            }
            return image;
        } catch (IOException e) {
            throw new VaultException("读取照片图片数据失败", e);
        }
    }

    /** 生成缩略图（最大边 {@value #THUMBNAIL_MAX_SIDE} 像素）的 JPEG 字节。 */
    public static byte[] thumbnailJpeg(byte[] imageBytes, int maxSide) {
        return thumbnailJpeg(decodeImage(imageBytes), maxSide);
    }

    /**
     * 把图片缩放为 JPEG 缩略图；长边不超过 {@code maxSide}，保持宽高比，透明区域铺白底。
     *
     * @throws VaultException 参数非法或编码失败
     */
    public static byte[] thumbnailJpeg(BufferedImage source, int maxSide) {
        if (source == null) {
            throw new VaultException("照片图片为空，无法生成缩略图");
        }
        if (maxSide <= 0) {
            throw new VaultException("缩略图最大边长必须为正数");
        }
        int sourceWidth = source.getWidth();
        int sourceHeight = source.getHeight();
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            throw new VaultException("照片尺寸非法，无法生成缩略图");
        }
        double scale = Math.min(1.0, (double) maxSide / (double) Math.max(sourceWidth, sourceHeight));
        int width = Math.max(1, (int) Math.round(sourceWidth * scale));
        int height = Math.max(1, (int) Math.round(sourceHeight * scale));
        BufferedImage thumbnail = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = thumbnail.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").hasNext()
                ? ImageIO.getImageWritersByFormatName("jpeg").next() : null;
        if (writer == null) {
            throw new VaultException("运行环境缺少 JPEG 编码器，无法生成缩略图");
        }
        try (ImageOutputStream imageOutput = ImageIO.createImageOutputStream(output)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.85f);
            writer.setOutput(imageOutput);
            writer.write(null, new IIOImage(thumbnail, null, null), param);
        } catch (IOException e) {
            throw new VaultException("生成照片缩略图失败", e);
        } finally {
            writer.dispose();
        }
        return output.toByteArray();
    }

    /** 目标必须是照片库目录内、尚不存在的普通文件路径。 */
    private static void ensureVaultTarget(Path target) {
        if (target == null) {
            throw new VaultException("加密照片目标路径为空");
        }
        Path absolute = target.toAbsolutePath().normalize();
        if (!isInsideVault(absolute)) {
            throw new VaultException("加密照片只能写入照片库目录");
        }
        if (Files.exists(absolute)) {
            throw new VaultException("加密照片目标已存在，拒绝覆盖");
        }
    }

    private static byte[] encrypt(byte[] plain, byte[] iv, byte[] header) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, PhotoVaultKeyStore.loadOrCreate(),
                    new GCMParameterSpec(TAG_BYTES * 8, iv));
            cipher.updateAAD(header);
            return cipher.doFinal(plain);
        } catch (GeneralSecurityException e) {
            throw new VaultException("加密照片失败", e);
        }
    }

    private static byte[] decrypt(byte[] data, byte[] iv, byte[] header) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, PhotoVaultKeyStore.loadExisting(),
                    new GCMParameterSpec(TAG_BYTES * 8, iv));
            cipher.updateAAD(header);
            return cipher.doFinal(data, HEADER_BYTES, data.length - HEADER_BYTES);
        } catch (AEADBadTagException e) {
            throw new VaultException("照片解密失败：密钥不匹配或文件被篡改", e);
        } catch (PhotoVaultKeyStore.KeyStoreException missingKey) {
            throw new VaultException("照片库密钥不存在，需先恢复密钥", missingKey);
        } catch (GeneralSecurityException e) {
            throw new VaultException("照片解密失败", e);
        }
    }

    private static String safeUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            throw new VaultException("照片 uuid 不能为空");
        }
        String text = uuid.trim();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean allowed = (c >= (char) 48 && c <= (char) 57)
                    || (c >= (char) 97 && c <= (char) 122)
                    || (c >= (char) 65 && c <= (char) 90)
                    || c == (char) 45;
            if (!allowed) {
                throw new VaultException("照片 uuid 含非法字符");
            }
        }
        return text;
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 失败清理：保留原始异常，不在日志里输出任何明文/密钥
        }
    }

    /** 加密照片库异常：消息只说明操作与失败原因，不含密钥字节。 */
    public static final class VaultException extends RuntimeException {

        public VaultException(String message) {
            super(message);
        }

        public VaultException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

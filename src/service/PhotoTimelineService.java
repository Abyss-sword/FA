package service;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import model.ProgressPhoto;
import storage.ProgressPhotoStorage;
import util.AppLog;

/**
 * 照片时间轴 / 对比 / 删除编排服务（M3 PH-01）。
 *
 * <p>职责：把用户选择的照片复制进本地加密库并登记索引，提供时间轴筛选、单图/缩略图读取、
 * 两张照片的对比视图数据与删除清理。加解密细节在 {@link PhotoVault}，数据库读写细节在
 * {@code storage.ProgressPhotoStorage}，本类负责把两者编排成一次可失败可清理的操作。</p>
 *
 * <p>隐私与安全边界（默认禁止外发）：</p>
 * <ul>
 *   <li>{@link #EXTERNAL_UPLOAD_DISABLED} 恒为 {@code true}：本包不引入任何网络/HTTP 代码，
 *       照片字节只在本地进程内解密用于展示/对比，不写回明文文件，也不发送给任何外部服务；</li>
 *   <li>导入只允许“复制进加密库”：不保存外部源文件路径，加密文件固定位于
 *       {@code <数据目录>/photos/vault/}；</li>
 *   <li>删除时同时清理原图密文、缩略图密文与数据库索引，并返回备份保留说明；</li>
 *   <li>本类不根据照片推断体脂、体型评分或任何人体价值判断——照片只作为用户自己的进展记录展示。</li>
 * </ul>
 *
 * <p>失败语义：解密失败、文件缺失、索引不存在都抛 {@link PhotoException} /
 * {@link PhotoVault.VaultException}，绝不静默返回空图或占位图。</p>
 */
public final class PhotoTimelineService {

    /**
     * 照片外发开关：恒为 true 表示<b>外发禁用</b>。
     *
     * <p>FA 3.0 的 PH-01 只做本地加密照片库；如未来要增加“用户显式同意后把某张照片交给模型”的
     * 独立附件通道，必须另立工作包并单独实现预览/脱敏/授权，不能在本包直接打开网络能力。</p>
     */
    public static final boolean EXTERNAL_UPLOAD_DISABLED = true;

    /** 删除照片后的备份保留说明（UI 必须原样展示，避免用户误以为备份里也已删除）。 */
    public static final String BACKUP_RETENTION_NOTE = "照片已删除；备份 zip 中可能仍保留，需按备份策略清理";

    /** 临时加密分片的最大存活时长，超过后由 {@link #purgeExpiredCache()} 清理。 */
    public static final Duration DEFAULT_TEMP_MAX_AGE = Duration.ofHours(24);

    /** 加密库内临时分片文件名前缀（只有本类会创建这种文件）。 */
    private static final String TEMP_FILE_PREFIX = ".tmp-";

    private static final ProgressPhotoStorage STORAGE = new ProgressPhotoStorage();

    private PhotoTimelineService() {
    }

    /**
     * 新增一张照片：复制→加密原图→生成并加密缩略图→写数据库索引；任一步失败都清理已写文件。
     *
     * @param date      照片归属日期（用户选择，必须非空）
     * @param view      拍摄视角（必须非空）
     * @param condition 拍摄条件，可空；全空条件按“未记录”处理
     * @param source    用户选择的明文照片源文件（只读，不会留在数据目录）
     * @param note      用户备注，可空
     * @return 已登记的索引记录（含自增 id 与 sha256/尺寸）
     */
    public static ProgressPhoto addPhoto(LocalDate date, ProgressPhoto.View view,
                                         ProgressPhoto.Condition condition, Path source,
                                         String note) {
        return addPhoto(UUID.randomUUID().toString(), date, view, condition, source, note);
    }

    /**
     * 指定 uuid 的新增（包级可见）：供迁移/测试构造固定 uuid 场景，避免调用方自行拼路径。
     */
    static ProgressPhoto addPhoto(String uuid, LocalDate date, ProgressPhoto.View view,
                                  ProgressPhoto.Condition condition, Path source, String note) {
        if (date == null) {
            throw new PhotoException("照片日期不能为空");
        }
        if (view == null) {
            throw new PhotoException("照片视角不能为空");
        }
        if (source == null || !Files.isRegularFile(source)) {
            throw new PhotoException("照片源文件不存在或不是普通文件");
        }
        byte[] imageBytes;
        try {
            imageBytes = Files.readAllBytes(source);
        } catch (IOException e) {
            throw new PhotoException("读取照片源文件失败", e);
        }
        BufferedImage image = PhotoVault.decodeImage(imageBytes);
        int width = image.getWidth();
        int height = image.getHeight();
        byte[] thumbnail = PhotoVault.thumbnailJpeg(image, PhotoVault.THUMBNAIL_MAX_SIDE);
        String sha256 = PhotoVault.sha256(imageBytes);
        Path finalImage = PhotoVault.newPhotoPath(uuid);
        Path finalThumb = PhotoVault.newThumbnailPath(uuid);
        List<Path> written = new ArrayList<>();
        try {
            Path tempImage = PhotoVault.vaultDir().resolve(TEMP_FILE_PREFIX + uuid + "-"
                    + System.nanoTime() + "-image");
            Path tempThumb = PhotoVault.vaultDir().resolve(TEMP_FILE_PREFIX + uuid + "-"
                    + System.nanoTime() + "-thumb");
            PhotoVault.encryptBytes(imageBytes, tempImage);
            written.add(tempImage);
            PhotoVault.encryptBytes(thumbnail, tempThumb);
            written.add(tempThumb);
            // 先写临时分片再改名：崩溃最多留下可清理的 .tmp- 文件，不会出现“索引指向半截密文”。
            moveIntoPlace(tempImage, finalImage);
            written.add(finalImage);
            moveIntoPlace(tempThumb, finalThumb);
            written.add(finalThumb);
            ProgressPhoto pending = new ProgressPhoto(0, uuid, date, view,
                    normalizeCondition(condition), PhotoVault.relativePath(finalImage),
                    PhotoVault.relativePath(finalThumb), width, height, sha256,
                    normalizeNote(note), Instant.now(), null);
            ProgressPhoto stored = STORAGE.insert(pending);
            written.clear();
            return stored;
        } catch (RuntimeException e) {
            deleteQuietly(written);
            if (e instanceof PhotoException || e instanceof PhotoVault.VaultException) {
                throw e;
            }
            throw new PhotoException("登记照片失败", e);
        }
    }

    /** 时间轴查询：日期区间两端可空，只返回未删除照片，按日期倒序。 */
    public static List<ProgressPhoto> list(LocalDate from, LocalDate to) {
        return list(from, to, null);
    }

    /** 时间轴查询：日期区间与视角都可空，只返回未删除照片，按日期倒序。 */
    public static List<ProgressPhoto> list(LocalDate from, LocalDate to, ProgressPhoto.View view) {
        return STORAGE.list(from, to, view);
    }

    /** 全部未删除照片。 */
    public static List<ProgressPhoto> listAll() {
        return STORAGE.listAll();
    }

    /**
     * 解密读取原图字节（供 UI ImageView 展示）；照片不存在/已删除/密文缺失或被篡改都抛明确异常。
     */
    public static byte[] loadImageBytes(String uuid) {
        ProgressPhoto photo = requireActive(uuid);
        return decryptPhoto(photo);
    }

    /** 解密读取缩略图字节；没有缩略图或密文缺失时抛明确异常。 */
    public static byte[] loadThumbnailBytes(String uuid) {
        ProgressPhoto photo = requireActive(uuid);
        if (photo.thumbPath() == null || photo.thumbPath().isBlank()) {
            throw new PhotoException("该照片没有缩略图");
        }
        return PhotoVault.decryptToBytes(PhotoVault.resolveStoredPath(photo.thumbPath()));
    }

    /**
     * 对比两张照片：返回两条索引记录与各自解密后的原图字节，以及日期/视角/条件摘要。
     *
     * <p>不生成任何新文件、不修改索引；对比排版由 UI 负责（滑块/并排）。</p>
     *
     * @throws PhotoException 同一张照片、照片不存在或已删除
     */
    public static PhotoComparison compare(String uuidA, String uuidB) {
        if (uuidA == null || uuidA.isBlank() || uuidB == null || uuidB.isBlank()) {
            throw new PhotoException("对比照片的 uuid 不能为空");
        }
        if (uuidA.trim().equals(uuidB.trim())) {
            throw new PhotoException("不能把同一张照片与自身对比");
        }
        ProgressPhoto first = requireActive(uuidA);
        ProgressPhoto second = requireActive(uuidB);
        return new PhotoComparison(first, second, decryptPhoto(first), decryptPhoto(second));
    }

    /**
     * 删除照片：清理原图密文、缩略图密文与数据库索引，返回备份保留说明。
     *
     * <p>删除顺序：先删文件、再删索引。任一步文件清理失败都保留索引并抛异常，便于重试；
     * 文件已缺失时视为已清理（继续删索引）。备份 zip 里的历史副本不受本操作影响。</p>
     *
     * @return {@link #BACKUP_RETENTION_NOTE}
     */
    public static String delete(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            throw new PhotoException("删除照片需要 uuid");
        }
        ProgressPhoto photo = STORAGE.findByUuid(uuid)
                .orElseThrow(() -> new PhotoException("照片不存在，无法删除"));
        List<String> failures = new ArrayList<>();
        deleteStoredFile(photo.encryptedPath(), failures);
        deleteStoredFile(photo.thumbPath(), failures);
        if (!failures.isEmpty()) {
            throw new PhotoException("照片文件清理失败，索引已保留以便重试（失败 " + failures.size()
                    + " 个文件）");
        }
        STORAGE.markPurged(uuid);
        return BACKUP_RETENTION_NOTE;
    }

    /**
     * 清理加密库内过期临时分片（进程崩溃遗留），返回删除数量。
     *
     * <p>只删除本类创建的 {@code .tmp-} 前缀文件，绝不动用户照片或缩略图密文。</p>
     *
     * @param maxAge 临时文件最大存活时长，必须非负
     */
    public static int purgeTempFiles(Duration maxAge) {
        if (maxAge == null || maxAge.isNegative()) {
            throw new PhotoException("临时文件清理时长不能为负数");
        }
        Path directory = PhotoVault.vaultDir();
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        long cutoff = System.currentTimeMillis() - maxAge.toMillis();
        int removed = 0;
        try (Stream<Path> stream = Files.list(directory)) {
            for (Path file : stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith(TEMP_FILE_PREFIX))
                    .toList()) {
                try {
                    if (Files.getLastModifiedTime(file).toMillis() < cutoff
                            && Files.deleteIfExists(file)) {
                        removed++;
                    }
                } catch (IOException ignored) {
                    // 单个临时文件清理失败不影响其余文件，也不输出明文/密钥
                }
            }
        } catch (IOException e) {
            throw new PhotoException("读取照片临时文件目录失败", e);
        }
        return removed;
    }

    /**
     * 启动/空闲时调用的一键清理：删除超过 {@link #DEFAULT_TEMP_MAX_AGE} 的临时分片，
     * 返回删除数量。软删除索引的物理清除由 {@link #delete(String)} 完成，本方法不误删用户照片。
     */
    public static int purgeExpiredCache() {
        return purgeTempFiles(DEFAULT_TEMP_MAX_AGE);
    }

    /**
     * 把旧文件式照片（{@code photos/<plan>/} 明文）逐张导入加密库。
     *
     * <p>只复制内容到 vault 并登记索引，<b>不删除旧文件</b>（用户可自行确认后再清理）；
     * 逐张失败会被跳过并记录计数，不中断其余照片。可在应用迁移流程中调用一次。</p>
     *
     * @param legacyPlanName 旧 {@link ProgressPhotoStore} 使用的计划名
     * @return 成功导入的索引记录列表
     */
    public static List<ProgressPhoto> importLegacyPhotos(String legacyPlanName) {
        List<ProgressPhoto> imported = new ArrayList<>();
        int failed = 0;
        for (ProgressPhotoStore.PhotoEntry entry : ProgressPhotoStore.list(legacyPlanName)) {
            try {
                ProgressPhoto photo = addPhoto(entry.date(), ProgressPhoto.View.OTHER,
                        ProgressPhoto.Condition.EMPTY, entry.path(),
                        "legacy 导入：" + entry.fileName());
                imported.add(photo);
            } catch (RuntimeException e) {
                failed++;
            }
        }
        if (failed > 0) {
            AppLog.warn("旧照片导入加密库：成功 " + imported.size() + " 张，失败 " + failed + " 张");
        }
        return imported;
    }

    private static ProgressPhoto requireActive(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            throw new PhotoException("照片 uuid 不能为空");
        }
        ProgressPhoto photo = STORAGE.findByUuid(uuid)
                .orElseThrow(() -> new PhotoException("照片不存在"));
        if (photo.deleted()) {
            throw new PhotoException("照片已删除，无法读取");
        }
        return photo;
    }

    private static byte[] decryptPhoto(ProgressPhoto photo) {
        return PhotoVault.decryptToBytes(PhotoVault.resolveStoredPath(photo.encryptedPath()));
    }

    private static void deleteStoredFile(String storedPath, List<String> failures) {
        if (storedPath == null || storedPath.isBlank()) {
            return;
        }
        Path path;
        try {
            path = PhotoVault.resolveStoredPath(storedPath);
        } catch (PhotoVault.VaultException e) {
            failures.add(storedPath);
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            failures.add(storedPath);
        }
    }

    private static void moveIntoPlace(Path temp, Path target) {
        try {
            Files.move(temp, target);
        } catch (IOException e) {
            throw new PhotoException("保存加密照片文件失败", e);
        }
    }

    private static ProgressPhoto.Condition normalizeCondition(ProgressPhoto.Condition condition) {
        return condition == null || condition.isEmpty() ? null : condition;
    }

    private static String normalizeNote(String note) {
        return note == null || note.isBlank() ? null : note.trim();
    }

    private static void deleteQuietly(List<Path> paths) {
        for (Path path : paths) {
            if (path == null) {
                continue;
            }
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // 失败清理不覆盖原始异常，也不输出明文/密钥
            }
        }
    }

    /**
     * 两张照片的对比视图数据：索引元数据 + 解密后的原图字节 + 文本摘要。
     *
     * <p>字节数组做防御性拷贝，避免 UI 修改影响后续读取；本对象不落盘。</p>
     */
    public record PhotoComparison(ProgressPhoto first, ProgressPhoto second,
                                  byte[] firstImage, byte[] secondImage) {

        public PhotoComparison {
            if (first == null || second == null) {
                throw new PhotoException("对比照片不能为空");
            }
            if (firstImage == null || secondImage == null) {
                throw new PhotoException("对比照片图片数据不能为空");
            }
            firstImage = Arrays.copyOf(firstImage, firstImage.length);
            secondImage = Arrays.copyOf(secondImage, secondImage.length);
        }

        /** 日期 + 视角 + 拍摄条件的文本摘要（不包含图片内容）。 */
        public String summary() {
            return first.summary() + "  <->  " + second.summary();
        }
    }

    /** 照片编排失败（缺失、已删除、清理失败等）；消息不含密钥与明文图片内容。 */
    public static final class PhotoException extends RuntimeException {

        public PhotoException(String message) {
            super(message);
        }

        public PhotoException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

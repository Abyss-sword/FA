package service;

import util.StoragePaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 进度照片存储：照片仅保存在本地数据目录 photos/&lt;plan&gt;/ 下。
 * 文件名格式：yyyy-MM-dd_时间戳.扩展名，用于解析记录日期。
 */
public final class ProgressPhotoStore {

    public record PhotoEntry(LocalDate date, Path path) {
        public String fileName() {
            return path.getFileName().toString();
        }
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private ProgressPhotoStore() {
    }

    private static Path dirFor(String planName) {
        String safe = planName == null || planName.isBlank() ? "default" : planName.trim();
        safe = safe.replaceAll("[\\\\/:*?\"<>|]", "_");
        return StoragePaths.dataDir().resolve("photos").resolve(safe);
    }

    /** 保存照片（复制到本地数据目录）。 */
    public static Path save(String planName, LocalDate date, java.io.File source) throws IOException {
        if (source == null || !source.isFile()) {
            throw new IOException("photo file not found");
        }
        Path dir = dirFor(planName);
        Files.createDirectories(dir);
        String name = source.getName();
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.')) : ".png";
        String fileName = date.format(DATE) + "_" + System.currentTimeMillis() + ext;
        Path target = dir.resolve(fileName);
        Files.copy(source.toPath(), target, StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    /** 列出照片（按日期倒序）。 */
    public static List<PhotoEntry> list(String planName) {
        List<PhotoEntry> entries = new ArrayList<>();
        Path dir = dirFor(planName);
        if (!Files.isDirectory(dir)) {
            return entries;
        }
        try (var stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                String fileName = path.getFileName().toString();
                int underscore = fileName.indexOf('_');
                if (underscore <= 0) {
                    return;
                }
                try {
                    LocalDate date = LocalDate.parse(fileName.substring(0, underscore), DATE);
                    entries.add(new PhotoEntry(date, path));
                } catch (DateTimeParseException ignored) {
                    // 不符合命名规则的文件忽略
                }
            });
        } catch (IOException ignored) {
            return entries;
        }
        entries.sort(Comparator.comparing(PhotoEntry::date).reversed());
        return entries;
    }

    /** 删除照片；只允许删除照片目录内的文件。 */
    public static boolean delete(String planName, Path path) {
        if (path == null) {
            return false;
        }
        Path dir = dirFor(planName).toAbsolutePath().normalize();
        Path target = path.toAbsolutePath().normalize();
        if (!target.startsWith(dir)) {
            return false;
        }
        try {
            return Files.deleteIfExists(target);
        } catch (IOException e) {
            return false;
        }
    }
}

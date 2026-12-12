package service;

import util.AppInfo;
import util.AppLog;
import util.StoragePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 本地版本检查：读取数据目录 updates/version.txt（首行版本号，其余为更新说明），
 * 与当前版本比较。完全离线，不联网。
 */
public final class UpdateCheckService {

    public record UpdateInfo(boolean available, String latestVersion, String notes) {
    }

    private UpdateCheckService() {
    }

    public static Path manifestFile() {
        return StoragePaths.dataDir().resolve("updates").resolve("version.txt");
    }

    public static UpdateInfo checkLocalUpdate() {
        Path file = manifestFile();
        if (!Files.exists(file)) {
            return new UpdateInfo(false, AppInfo.VERSION, "");
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            String[] lines = text.split("\\R", 2);
            String latest = lines[0].trim();
            if (latest.isEmpty()) {
                return new UpdateInfo(false, AppInfo.VERSION, "");
            }
            String notes = lines.length > 1 ? lines[1] : "";
            return new UpdateInfo(compareVersions(latest, AppInfo.VERSION) > 0, latest, notes);
        } catch (IOException e) {
            AppLog.warn("读取本地更新清单失败：" + e.getMessage());
            return new UpdateInfo(false, AppInfo.VERSION, "");
        }
    }

    static int compareVersions(String left, String right) {
        String[] a = left.split("[.-]");
        String[] b = right.split("[.-]");
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            int x = i < a.length ? parseInt(a[i]) : 0;
            int y = i < b.length ? parseInt(b[i]) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        return 0;
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 可选：写入一个更新说明（供本地分发场景使用）。 */
    public static void writeManifest(String version, String notes) {
        try {
            Files.createDirectories(manifestFile().getParent());
            Files.writeString(manifestFile(), version + "\n" + (notes == null ? "" : notes),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            AppLog.error("写入更新清单失败", e);
        }
    }
}

package storage.migration;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Map;
import java.util.StringJoiner;

import util.StoragePaths;

/**
 * 迁移报告里的「文件式存储核验」：只读检查旧序列化文件（training_plans.dat / templates.dat）
 * 能否读取、包含多少条计划/模板，并与数据库计划数对照。
 *
 * <p>本类不迁移、不改名、不删除任何旧文件，也不触发 TemplateStorage 的自动导入；
 * 只把事实（存在/大小/条数/读取错误）如实写进 migration_log 报告，供后续文件迁移工作包核对。</p>
 */
final class LegacyFileStoreCheck {

    private final long dbPlanRows;
    private final FileStatus planFile;
    private final FileStatus templateFile;

    private LegacyFileStoreCheck(long dbPlanRows, FileStatus planFile, FileStatus templateFile) {
        this.dbPlanRows = dbPlanRows;
        this.planFile = planFile;
        this.templateFile = templateFile;
    }

    /** 读取旧文件状态与数据库计划数；旧文件缺失时条数为 null（未知，不伪造成 0）。 */
    static LegacyFileStoreCheck capture(Connection connection) {
        long dbPlanRows = MigrationVerifier.count(connection, "SELECT COUNT(*) FROM training_plan");
        if (dbPlanRows < 0) {
            dbPlanRows = 0;
        }
        return new LegacyFileStoreCheck(dbPlanRows, inspect(StoragePaths.planFile()),
                inspect(StoragePaths.templateFile()));
    }

    /** 旧计划文件可读且条数与数据库计划数一致；未知/读取失败时为 false，不当作通过。 */
    boolean planCountMatchesDb() {
        return planFile.entryCount() != null && planFile.entryCount() == dbPlanRows;
    }

    /** 写入报告 JSON（嵌套在 fileStore 字段）。 */
    void writeJson(JsonWriter json) {
        json.beginObject();
        json.name("dbPlanRows").value(dbPlanRows);
        json.name("planFile");
        writeFileStatus(json, planFile);
        json.name("templateFile");
        writeFileStatus(json, templateFile);
        json.name("legacyPlanCountMatchesDb").value(planCountMatchesDb());
        json.endObject();
    }

    /** 供报告 warnings 用的简短说明；无差异时返回 null。 */
    String warning() {
        StringJoiner builder = new StringJoiner("；");
        if (planFile.error() != null) {
            builder.add("旧计划文件读取失败：" + planFile.error());
        } else if (planFile.exists() && !planCountMatchesDb()) {
            builder.add("旧计划文件有 " + planFile.entryCount() + " 个计划，数据库有 "
                    + dbPlanRows + " 个（未自动迁移，需文件迁移工作包核对）");
        }
        if (templateFile.error() != null) {
            builder.add("旧模板文件读取失败：" + templateFile.error());
        }
        String text = builder.toString();
        return text.isEmpty() ? null : text;
    }

    private static void writeFileStatus(JsonWriter json, FileStatus status) {
        json.beginObject();
        json.name("path").value(status.path() == null ? null : status.path().toString());
        json.name("exists").value(status.exists());
        json.name("sizeBytes").value(status.sizeBytes());
        json.name("legacyEntryCount").value(status.entryCount());
        json.name("error").value(status.error());
        json.endObject();
    }

    private static FileStatus inspect(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return new FileStatus(path, false, 0L, null, null);
        }
        long size;
        try {
            size = Files.size(path);
        } catch (IOException e) {
            return new FileStatus(path, true, 0L, null, "读取文件大小失败：" + e.getMessage());
        }
        try {
            return new FileStatus(path, true, size, countSerializedEntries(path), null);
        } catch (IOException | ClassNotFoundException | RuntimeException e) {
            return new FileStatus(path, true, size, null, e.getClass().getSimpleName()
                    + ": " + e.getMessage());
        }
    }

    /**
     * 只读解析旧 Java 序列化文件并返回顶层条目数。
     *
     * <p>旧文件可能是 Map（计划名/模板名 → 数据）或单个旧格式对象（计 1 条）；
     * 解析失败如实抛给调用方记录，不把损坏文件当成空文件。</p>
     */
    private static Integer countSerializedEntries(Path path)
            throws IOException, ClassNotFoundException {
        try (ObjectInputStream input = new ObjectInputStream(Files.newInputStream(path))) {
            Object value = input.readObject();
            if (value instanceof Map<?, ?> map) {
                return map.size();
            }
            return value == null ? 0 : 1;
        }
    }

    /** 单个旧文件的核验结果；条数未知时为 null。 */
    private record FileStatus(Path path, boolean exists, long sizeBytes, Integer entryCount,
                              String error) {
    }
}

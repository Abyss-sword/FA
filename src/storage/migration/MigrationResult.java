package storage.migration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.StringJoiner;

/** 一次 {@link MigrationRunner} 执行的结果；数据库已是最新版本时 {@link #steps()} 为空。 */
public final class MigrationResult {

    /** 单个版本的迁移结果（含迁移前备份路径与报告 JSON）。 */
    public static final class Step {
        private final int version;
        private final String name;
        private final String backupFile;
        private final String reportJson;

        Step(int version, String name, String backupFile, String reportJson) {
            this.version = version;
            this.name = name;
            this.backupFile = backupFile;
            this.reportJson = reportJson;
        }

        public int version() {
            return version;
        }

        public String name() {
            return name;
        }

        /** 该版本迁移前的一致性快照文件（失败时保留，可用于人工恢复）。 */
        public String backupFile() {
            return backupFile;
        }

        /** 写入 migration_log.report_json 的迁移报告。 */
        public String reportJson() {
            return reportJson;
        }
    }

    private final int fromVersion;
    private final int toVersion;
    private final List<Step> steps;

    MigrationResult(int fromVersion, int toVersion, List<Step> steps) {
        this.fromVersion = fromVersion;
        this.toVersion = toVersion;
        this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
    }

    /** 是否有版本被实际执行。 */
    public boolean migrated() {
        return !steps.isEmpty();
    }

    public int fromVersion() {
        return fromVersion;
    }

    public int toVersion() {
        return toVersion;
    }

    public List<Step> steps() {
        return steps;
    }

    /** 一行摘要，供启动日志使用。 */
    public String summary() {
        if (steps.isEmpty()) {
            return "数据库结构已是最新 v" + toVersion + "，无需迁移";
        }
        StringJoiner joiner = new StringJoiner("，");
        for (Step step : steps) {
            joiner.add("v" + step.version() + " " + step.name()
                    + "（迁移前备份：" + step.backupFile() + "）");
        }
        return "v" + fromVersion + " -> v" + toVersion + "：" + joiner;
    }
}

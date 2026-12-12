package storage;

import model.TrainingPlan;
import util.AppLog;
import util.StoragePaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * 旧版 {@code training_plans.dat}（Java 序列化）的一次性导入。
 *
 * <p>计划定义现在只以 SQLite 为准（见 {@link DatabaseTrainingPlanStorage}）。
 * 启动时如果数据目录里还留着旧文件，就把数据库里没有的计划补进去，
 * 成功后把文件改名为 {@code .migrated}，之后不再读取。</p>
 */
public final class LegacyPlanFileImporter {

    private LegacyPlanFileImporter() {
    }

    /**
     * 导入旧计划文件中数据库还没有的计划。
     *
     * @return 实际导入的计划数量
     */
    public static int importIfNeeded(DatabaseTrainingPlanStorage dbStorage) {
        Path file = StoragePaths.planFile();
        if (!Files.isRegularFile(file)) {
            return 0;
        }
        int imported = 0;
        try {
            FileTrainingPlanStorage legacy = new FileTrainingPlanStorage(file.toString());
            List<String> names = legacy.getAllPlanNames();
            for (String name : names) {
                if (dbStorage.planExists(name)) {
                    continue;
                }
                TrainingPlan plan = legacy.loadPlan(name);
                if (plan != null && !plan.getExercises().isEmpty()) {
                    dbStorage.savePlanDefinition(plan);
                    imported++;
                    AppLog.info("已把旧计划文件导入数据库：" + name);
                }
            }
            markMigrated(file);
        } catch (Exception e) {
            AppLog.warn("旧计划文件导入失败：" + e.getMessage());
        }
        return imported;
    }

    /** 导入完成后改名，避免每次启动重复解析；失败时保持原文件不动。 */
    private static void markMigrated(Path file) {
        Path marker = file.resolveSibling(file.getFileName() + ".migrated");
        if (Files.exists(marker)) {
            return;
        }
        try {
            Files.move(file, marker, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            AppLog.warn("旧计划文件改名失败：" + e.getMessage());
        }
    }
}

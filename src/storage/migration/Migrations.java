package storage.migration;

import java.util.List;

/**
 * 内置迁移注册表。
 *
 * <p>按版本升序返回全部已知迁移。当前包含 v8（DB-01 稳定 ID/计划版本）、
 * v9（EX-01 动作库）、v10（PH-01 加密照片索引）与 v11（M4 MEM-01 Agent 长期记忆），
 * v21 为 3.5-B Lite 同步冲突日志；
 * 后续工作包在此追加新的 {@link Migration} 实现即可，{@link MigrationRunner}
 * 会校验版本连续性与顺序。</p>
 */
public final class Migrations {

    private Migrations() {
    }

    /** 返回按版本升序排列的全部内置迁移。 */
    public static List<Migration> all() {
        return List.of(new V8DomainMigration(), new V9ExerciseMigration(), new V10PhotoMigration(),
                new V11AgentMemoryMigration(), new V12SyncReceiptMigration(),
                new V13AdaptiveMigration(), new V14DatasetRehydrateMigration(),
                new V15AdaptiveHardeningMigration(), new V16OutcomeScopeMigration(), new V17OutcomeInterventionMigration(),
            new V18OutcomeExecutionTimesMigration(), new V19StableExecutionLinkMigration(),
                new V20WorkoutSourceDateMigration(), new V21SyncConflictMigration());
    }
}
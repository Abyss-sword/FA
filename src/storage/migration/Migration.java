package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 一个数据库结构迁移版本。
 *
 * <p>约定：</p>
 * <ul>
 *   <li>{@link #version()} 必须从 8 开始、连续递增；v1–v7 仍由
 *       {@code storage.Database} 的内联迁移处理；</li>
 *   <li>{@link #apply(Connection)} 在事务中执行，抛异常即整体回滚；</li>
 *   <li>迁移必须幂等（列/表用 IF NOT EXISTS、回填只处理缺失值），
 *       因为 MigrationRunner 会先在临时复制库上演练同一份迁移；</li>
 *   <li>迁移不得吞异常，也不得伪造未知数据（旧数据缺失字段保持 NULL）。</li>
 * </ul>
 */
public interface Migration {

    /** 结构版本号；v8 起由 MigrationRunner 按顺序执行。 */
    int version();

    /** 迁移名称，写入 migration_log 与报告，便于排查。 */
    String name();

    /**
     * 在给定连接上执行迁移；连接由调用方管理事务与提交。
     *
     * @param connection 已开启外键、自动提交由调用方控制的 SQLite 连接
     * @throws SQLException 任一步失败时抛出，由调用方回滚
     */
    void apply(Connection connection) throws SQLException;
}

package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * 可选接口：迁移可上报本版本特有的事实计数与告警，写入 {@code migration_log.report_json}。
 *
 * <p>只记录迁移实际观察到的事实（行数、映射置信度分布、待补项数量），
 * 不把未知/缺失伪造成 0。{@link MigrationRunner} 在真实库迁移事务内调用。</p>
 */
public interface MigrationDetails {

    /** 本版本特有的计数（键为报告字段名）。 */
    Map<String, Long> reportCounts(Connection connection) throws SQLException;

    /** 本版本特有的告警/待办说明；默认无。 */
    default List<String> reportWarnings(Connection connection) throws SQLException {
        return List.of();
    }
}

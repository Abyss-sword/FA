package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v10 照片库迁移（M3 PH-01）：建立本地加密进度照片的索引表 {@code progress_photo}。
 *
 * <p>本版本只新增数据库索引结构，不搬运也不改写旧文件式照片（{@code photos/&lt;plan&gt;/} 下的明文
 * 文件保持原样，由 {@code service.PhotoTimelineService#importLegacyPhotos} 在应用层按需导入加密库）。</p>
 *
 * <p>表结构：</p>
 * <ul>
 *   <li>{@code uuid}：全局唯一稳定 ID，文件命名与软删除都以它为准；</li>
 *   <li>{@code photo_date} + {@code view}：时间轴与视角筛选；</li>
 *   <li>{@code condition_json}：拍摄条件（光线/角度/距离/备注），未知字段为 JSON null；</li>
 *   <li>{@code encrypted_path}：vault 内加密文件的相对数据目录路径（如
 *       {@code photos/vault/&lt;uuid&gt;.fapv}），不保存任何外部源文件路径；</li>
 *   <li>{@code thumb_path}：加密缩略图路径，可空；</li>
 *   <li>{@code width/height/sha256}：原图尺寸与摘要，用于校验与对比展示；</li>
 *   <li>{@code created_at}/{@code deleted_at}：登记时间与软删除时间（ISO-8601 文本）。</li>
 * </ul>
 *
 * <p>幂等：表/索引均用 {@code IF NOT EXISTS}，迁移重复执行不会丢数据；
 * 迁移只建结构，不伪造任何照片行。</p>
 */
public final class V10PhotoMigration implements Migration, MigrationDetails {

    /** 迁移版本号。 */
    public static final int VERSION = 10;

    /** 迁移名称（写入 migration_log）。 */
    public static final String NAME = "v10-progress-photo";

    /** 照片索引表名。 */
    public static final String TABLE = "progress_photo";

    /** 时间轴索引名。 */
    public static final String INDEX_DATE = "idx_progress_photo_date";

    /** 视角筛选索引名。 */
    public static final String INDEX_VIEW = "idx_progress_photo_view";

    /** 建表 SQL；列 {@code view} 是 SQLite 关键字，统一加双引号书写。 */
    private static final String CREATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS progress_photo (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                uuid TEXT NOT NULL UNIQUE,
                photo_date DATE NOT NULL,
                "view" TEXT NOT NULL,
                condition_json TEXT,
                encrypted_path TEXT NOT NULL,
                thumb_path TEXT,
                width INTEGER,
                height INTEGER,
                sha256 TEXT,
                note TEXT,
                created_at TEXT NOT NULL,
                deleted_at TEXT
            )
            """;

    /** 索引 SQL；启动时由 {@link #createIndexes(Connection)} 幂等补齐。 */
    private static final List<String> INDEX_SQL = List.of(
            "CREATE INDEX IF NOT EXISTS " + INDEX_DATE + " ON progress_photo(photo_date)",
            "CREATE INDEX IF NOT EXISTS " + INDEX_VIEW + " ON progress_photo(\"view\")");

    @Override
    public int version() {
        return VERSION;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        ensureTables(connection);
        createIndexes(connection);
    }

    /** 建表（幂等）。 */
    private static void ensureTables(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(CREATE_TABLE_SQL);
        }
    }

    /**
     * 幂等创建 v10 索引；{@code storage.Database#createIndexes} 在每次启动时也会调用补齐，
     * 避免“迁移早就跑过、索引被手工删掉”的库长期缺索引。表不存在时直接返回。
     */
    public static void createIndexes(Connection connection) throws SQLException {
        if (!MigrationVerifier.tableExists(connection, TABLE)) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            for (String sql : INDEX_SQL) {
                statement.execute(sql);
            }
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("progressPhotoRows", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM " + TABLE));
        return counts;
    }
}

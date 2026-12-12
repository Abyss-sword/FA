package util;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 应用数据文件路径统一管理。
 *
 * <p>所有用户数据（SQLite 数据库、训练计划文件、模板文件）默认放在用户数据目录，
 * 而不是当前工作目录。这样可以避免：
 * <ul>
 *   <li>从快捷方式 / 安装目录启动时，数据库被建到只读目录或错误的位置；</li>
 *   <li>清理构建产物（如 dist 目录）时误删用户数据；</li>
 *   <li>不同启动方式读到不同的数据库。</li>
 * </ul>
 *
 * <p>默认目录：
 * <ul>
 *   <li>Windows：{@code %APPDATA%\FitnessAnalyzer}；</li>
 *   <li>其他系统：{@code ~/.fitnessanalyzer}。</li>
 * </ul>
 *
 * <p>可用系统属性 {@code -Dfitnessanalyzer.dataDir=<目录>} 或环境变量
 * {@code FITNESSANALYZER_DATA_DIR} 覆盖（便于测试与便携使用）。
 *
 * <p>首次启动时会把当前工作目录下的旧数据文件迁移到新目录（原文件保留不删除），
 * 每次启动前对数据库做一次时间戳备份，最多保留 {@value #MAX_BACKUPS} 份。
 */
public final class StoragePaths {

    /** 覆盖数据目录的系统属性。 */
    public static final String DATA_DIR_PROPERTY = "fitnessanalyzer.dataDir";
    /** 覆盖数据目录的环境变量。 */
    public static final String DATA_DIR_ENV = "FITNESSANALYZER_DATA_DIR";

    private static final String APP_DIR_NAME = "FitnessAnalyzer";
    private static final String DB_FILE_NAME = "fitness_analyzer.db";
    private static final String PLAN_FILE_NAME = "training_plans.dat";
    private static final String TEMPLATE_FILE_NAME = "templates.dat";
    private static final int MAX_BACKUPS = 7;
    private static final DateTimeFormatter BACKUP_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static Path activeDir;
    private static boolean initialized;

    private StoragePaths() {
    }

    /**
     * 初始化数据目录：解析目录、迁移旧数据、备份数据库。
     * 重复调用只会执行一次；目录不可用时回退到当前工作目录，保证应用仍可启动。
     */
    public static synchronized Path initialize() {
        if (initialized) {
            return activeDir;
        }
        Path preferred = preferredDir();
        try {
            Files.createDirectories(preferred);
            activeDir = preferred;
        } catch (IOException e) {
            activeDir = Paths.get("").toAbsolutePath().normalize();
            System.err.println("警告：无法创建/写入数据目录 " + preferred
                    + "（" + e.getClass().getSimpleName() + ": " + e.getMessage()
                    + "），回退到 " + activeDir);
        }
        initialized = true;

        try {
            migrateLegacyFiles();
        } catch (IOException e) {
            System.err.println("警告：旧数据迁移失败：" + e.getMessage());
        }
        try {
            backupDatabase();
        } catch (IOException e) {
            System.err.println("警告：数据库备份失败：" + e.getMessage());
        }
        System.out.println("数据目录: " + activeDir);
        return activeDir;
    }

    private static boolean hasExplicitDataDir() {
        String override = System.getProperty(DATA_DIR_PROPERTY);
        if (override == null || override.isBlank()) {
            override = System.getenv(DATA_DIR_ENV);
        }
        return override != null && !override.isBlank();
    }

    private static Path preferredDir() {
        String override = System.getProperty(DATA_DIR_PROPERTY);
        if (override == null || override.isBlank()) {
            override = System.getenv(DATA_DIR_ENV);
        }
        if (override != null && !override.isBlank()) {
            return Paths.get(override).toAbsolutePath().normalize();
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            return Paths.get(appData, APP_DIR_NAME);
        }
        String home = System.getProperty("user.home", ".");
        return Paths.get(home, "." + APP_DIR_NAME.toLowerCase(Locale.ROOT));
    }

    /** 数据目录（首次调用会自动初始化）。 */
    public static Path dataDir() {
        return initialize();
    }

    /** 解析“数据根目录”（与应用初始化相同规则），但不创建目录、不迁移旧文件、不激活工作区。 */
    public static Path configuredRootDir() {
        return preferredDir();
    }

    /**
     * 激活一个本地工作区目录作为唯一业务数据目录（安全重启后使用）。
     *
     * <p>与 {@link #initialize()} 不同：工作区目录已经由身份层创建，这里不执行“当前工作目录旧文件迁移”，
     * 只校验目录可写、切换静态活动目录并在已有业务库时做一次启动备份。切换工作区必须重启应用，
     * 避免旧上下文/缓存跨工作区复用。</p>
     */
    public static synchronized void activateWorkspace(Path workspaceDir) {
        if (workspaceDir == null) {
            throw new IllegalArgumentException("工作区目录不能为 null");
        }
        Path dir = workspaceDir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new IllegalStateException("工作区目录不可写：" + dir, e);
        }
        activeDir = dir;
        initialized = true;
        try {
            backupDatabase();
        } catch (IOException e) {
            System.err.println("警告：工作区数据库备份失败：" + e.getMessage());
        }
        System.out.println("工作区数据目录: " + activeDir);
    }

    /** 当前已激活目录（可能尚未初始化）；未激活时返回 null。 */
    public static synchronized Path activeDirOrNull() {
        return activeDir;
    }

    /** 仅测试：是否已激活。 */
    public static synchronized boolean isInitialized() {
        return initialized;
    }

    /**
     * 仅供测试：清空初始化状态，以便用 {@code -Dfitnessanalyzer.dataDir} 指向临时目录重新初始化。
     */
    public static synchronized void resetForTesting() {
        initialized = false;
        activeDir = null;
    }

    /** 数据库文件路径。 */
    public static Path dbPath() {
        return dataDir().resolve(DB_FILE_NAME);
    }

    /** SQLite JDBC 连接串。 */
    public static String dbUrl() {
        return "jdbc:sqlite:" + dbPath().toString().replace('\\', '/');
    }

    /** 训练计划文件路径。 */
    public static Path planFile() {
        return dataDir().resolve(PLAN_FILE_NAME);
    }

    /** 自定义模板文件路径。 */
    public static Path templateFile() {
        return dataDir().resolve(TEMPLATE_FILE_NAME);
    }

    /** 数据库备份目录。 */
    public static Path backupDir() {
        return dataDir().resolve("backup");
    }

    /**
     * 迁移前快照目录。
     *
     * <p>与启动自动备份分开存放：启动备份只保留 {@value #MAX_BACKUPS} 份并会轮换，
     * 迁移回滚点不能被它挤掉。每次数据库版本迁移前写一份，失败时保留用于人工恢复。</p>
     */
    public static Path migrationBackupDir() {
        return backupDir().resolve("migrations");
    }

    /**
     * 将当前工作目录下的旧数据文件复制到新数据目录（目标不存在时）。
     * 复制成功后把旧文件改名为 {@code *.migrated} 作为标记，避免以后重复复制出过期副本；
     * 数据本身始终保留在磁盘上，不会被删除。
     */
    private static void migrateLegacyFiles() throws IOException {
        migrateLegacyFiles(Paths.get("").toAbsolutePath().normalize());
    }

    /** 从指定目录迁移旧数据；测试用它避开真实工作目录。 */
    static void migrateLegacyFiles(Path sourceDir) throws IOException {
        for (String name : new String[] {DB_FILE_NAME, PLAN_FILE_NAME, TEMPLATE_FILE_NAME}) {
            Path legacy = sourceDir.resolve(name);
            Path target = activeDir.resolve(name);
            if (!Files.isRegularFile(legacy) || legacy.equals(target) || Files.exists(target)) {
                continue;
            }
            Files.copy(legacy, target, StandardCopyOption.COPY_ATTRIBUTES);
            System.out.println("已迁移旧数据: " + legacy + " -> " + target);
            markMigrated(legacy);
        }
    }

    /**
     * 给已经复制到数据目录的旧文件加上 {@code .migrated} 后缀。
     * 不改名内容、不删除文件；已存在同名标记时保持原样，避免覆盖更早的记录。
     */
    private static void markMigrated(Path legacy) {
        Path marker = legacy.resolveSibling(legacy.getFileName() + ".migrated");
        if (Files.exists(marker)) {
            return;
        }
        try {
            Files.move(legacy, marker);
        } catch (IOException e) {
            System.err.println("警告：旧数据标记失败：" + legacy + "：" + e.getMessage());
        }
    }

    /**
     * 启动时备份数据库，最多保留 {@value #MAX_BACKUPS} 份历史备份。
     *
     * <p>数据库运行在 WAL 模式：已提交但未 checkpoint 的页仍在 {@code -wal} 文件里，
     * 直接复制主库文件会得到缺数据（甚至不完整）的快照。所以复制前先
     * {@code PRAGMA wal_checkpoint(TRUNCATE)} 把 WAL 并回主库；checkpoint 失败时
     * 宁可跳过本次备份，也绝不复制可能缺 WAL 的数据。
     */
    private static void backupDatabase() throws IOException {
        Path db = activeDir.resolve(DB_FILE_NAME);
        if (!Files.isRegularFile(db) || Files.size(db) == 0L) {
            return;
        }
        Path dir = activeDir.resolve("backup");
        Files.createDirectories(dir);
        if (!checkpointWalForBackup(db)) {
            AppLog.warn("WAL checkpoint 失败，跳过本次数据库备份：" + db);
            // 备份跳过但历史清理照常执行，避免旧备份无限堆积。
            pruneBackups(dir);
            return;
        }
        Path target = dir.resolve("fitness_analyzer-"
                + LocalDateTime.now().format(BACKUP_TS) + ".db");
        Files.copy(db, target, StandardCopyOption.REPLACE_EXISTING);
        pruneBackups(dir);
    }

    /**
     * 备份前把 WAL 内容并回主库（TRUNCATE 模式）。
     *
     * <p>这里刻意用原生 JDBC 直连数据库文件，而不调用 {@code storage.Database.getConnection()}：
     * 备份发生在数据目录初始化阶段，必须避免提前触发 Database.initialize 的建表/迁移等副作用，
     * 同时不引入 util → storage 的反向依赖。
     *
     * @return true 表示 checkpoint 执行成功，此时复制主库文件是完整的
     */
    private static boolean checkpointWalForBackup(Path db) {
        try {
            // 显式加载驱动；即使 ServiceLoader 未生效也能给出明确日志。
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            AppLog.warn("WAL checkpoint 失败：SQLite JDBC 驱动未找到");
            return false;
        }
        String url = "jdbc:sqlite:" + db.toAbsolutePath().toString().replace('\\', '/');
        try (Connection connection = DriverManager.getConnection(url);
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            return true;
        } catch (SQLException e) {
            AppLog.warn("WAL checkpoint 失败：" + e.getMessage());
            return false;
        }
    }

    private static void pruneBackups(Path dir) {
        List<Path> backups = new ArrayList<>();
        try (DirectoryStream<Path> stream =
                     Files.newDirectoryStream(dir, "fitness_analyzer-*.db")) {
            for (Path path : stream) {
                backups.add(path);
            }
        } catch (IOException e) {
            System.err.println("警告：读取备份目录失败：" + e.getMessage());
            return;
        }
        if (backups.size() <= MAX_BACKUPS) {
            return;
        }
        backups.sort(Comparator.comparingLong(path -> path.toFile().lastModified()));
        int removeCount = backups.size() - MAX_BACKUPS;
        for (int i = 0; i < removeCount; i++) {
            try {
                Files.deleteIfExists(backups.get(i));
            } catch (IOException e) {
                System.err.println("警告：删除旧备份失败：" + backups.get(i) + "：" + e.getMessage());
            }
        }
    }
}

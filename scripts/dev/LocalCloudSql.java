import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.Properties;

/**
 * FitnessAnalyzer 3.4-B 本地认证环境 —— PostgreSQL JDBC 小工具。
 *
 * 背景：本机使用的 zonky embedded-postgres-binaries 是精简包（只有 initdb.exe / pg_ctl.exe /
 * postgres.exe，没有 psql.exe / createdb.exe），而启动脚本仍需要执行：
 *   - 建库 CREATE DATABASE fitnessanalyzer
 *   - ALTER ROLE / ALTER DATABASE / GRANT
 *   - 健康检查 SELECT 1 / SHOW server_version / current_database() 等
 * 因此提供这个单文件 JDBC helper，由 start/status 脚本调用（JDK 17+ 单文件源码模式，
 * 无需预编译：java -cp postgresql-jdbc.jar LocalCloudSql.java <url> <user> <password> <sql>）。
 *
 * 输出约定（与 psql -t -A 对齐）：
 *   - 有结果集：每行一个结果，列之间用制表符分隔（不输出列名/表头）；
 *   - 无结果集（DDL/DML）：输出 OK:<updateCount>；
 *   - 失败：stderr 输出异常并退出码 1（缺参数退出码 2）。
 */
public final class LocalCloudSql {

    private LocalCloudSql() {
    }

    public static void main(String[] args) {
        if (args.length < 4) {
            System.err.println("usage: LocalCloudSql <jdbcUrl> <user> <password> <sql>");
            System.exit(2);
        }
        String url = args[0];
        String user = args[1];
        String password = args[2];
        String sql = args[3];

        Properties props = new Properties();
        props.setProperty("user", user);
        props.setProperty("password", password);
        // 本地环境：连接/登录超时 5 秒，避免端口异常时脚本长时间挂起
        props.setProperty("connectTimeout", "5");
        props.setProperty("loginTimeout", "5");

        try (Connection connection = DriverManager.getConnection(url, props);
             Statement statement = connection.createStatement()) {
            boolean hasResultSet = statement.execute(sql);
            if (hasResultSet) {
                try (ResultSet rs = statement.getResultSet()) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int columnCount = meta.getColumnCount();
                    StringBuilder line = new StringBuilder();
                    while (rs.next()) {
                        line.setLength(0);
                        for (int i = 1; i <= columnCount; i++) {
                            if (i > 1) {
                                line.append('\t');
                            }
                            String value = rs.getString(i);
                            if (value != null) {
                                line.append(value);
                            }
                        }
                        System.out.println(line);
                    }
                }
            } else {
                System.out.println("OK:" + statement.getUpdateCount());
            }
            System.exit(0);
        } catch (Exception e) {
            System.err.println(e.getClass().getSimpleName() + ": " + e.getMessage());
            System.exit(1);
        }
    }
}

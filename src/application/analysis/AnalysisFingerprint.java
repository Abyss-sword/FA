package application.analysis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 相关表的数据指纹（AN-01 缓存失效依据）：每表的 count / max(rowid) / 轻量聚合校验。
 *
 * <p>用 SQL 聚合而不是全表读：插入/删除会改变 count，修改已有行会改变聚合校验（重量、次数、
 * 状态、revision、payload 长度等），因此“删改记录后缓存失效”。局限：只改“未被聚合覆盖的
 * 文本字段且长度不变”的编辑可能不改变指纹——这属于本方案的已知取舍，已写入结果 warnings 文档；
 * 界面在完成编辑后也可以调用 {@code AnalysisService.invalidateAll()} 强制重算。</p>
 *
 * @param dataVersion 数据版本（所有表指纹的 SHA-256 十六进制摘要，缓存键/审计用）
 * @param tables      表名 → 表指纹（有序，便于日志/测试对比）
 */
public record AnalysisFingerprint(String dataVersion, Map<String, TableFingerprint> tables) {

    public AnalysisFingerprint {
        if (dataVersion == null || dataVersion.isBlank()) {
            throw new IllegalArgumentException("数据指纹版本不能为空");
        }
        tables = tables == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(tables));
    }

    /** 单表指纹：行数、最大 rowid、聚合校验文本。 */
    public record TableFingerprint(String table, long rowCount, Long maxRowId, String aggregate) {
        public TableFingerprint {
            table = table == null ? "" : table.trim();
            aggregate = aggregate == null ? "" : aggregate;
        }

        /** 表不可读（结构缺失/查询失败）时的占位指纹。 */
        public static TableFingerprint unavailable(String table) {
            return new TableFingerprint(table, -1, null, "UNAVAILABLE");
        }

        /** 该表是否有可用指纹。 */
        public boolean available() {
            return rowCount >= 0;
        }
    }

    /** 表行数；表不存在/不可读时返回 0。 */
    public long rowCount(String table) {
        TableFingerprint value = tables.get(table);
        if (value == null || !value.available()) {
            return 0;
        }
        return Math.max(0, value.rowCount());
    }

    /** 是否包含某表指纹。 */
    public boolean hasTable(String table) {
        return tables.containsKey(table);
    }

    /** 规范文本（日志/调试；不含 SHA-256 本身）。 */
    public String canonicalText() {
        StringBuilder builder = new StringBuilder();
        for (TableFingerprint value : new TreeMap<>(tables).values()) {
            builder.append(value.table()).append('=')
                    .append(value.rowCount()).append('/')
                    .append(value.maxRowId() == null ? "-" : value.maxRowId()).append('/')
                    .append(value.aggregate()).append(';');
        }
        return builder.toString();
    }

    /** 由表指纹计算数据版本（按表名排序，保证跨调用稳定）。 */
    public static AnalysisFingerprint of(List<TableFingerprint> values) {
        Map<String, TableFingerprint> ordered = new LinkedHashMap<>();
        if (values != null) {
            for (TableFingerprint value : values) {
                if (value != null) {
                    ordered.put(value.table(), value);
                }
            }
        }
        StringBuilder canonical = new StringBuilder();
        for (TableFingerprint value : new TreeMap<>(ordered).values()) {
            canonical.append(value.table()).append('=')
                    .append(value.rowCount()).append('/')
                    .append(value.maxRowId() == null ? "-" : value.maxRowId()).append('/')
                    .append(value.aggregate()).append(';');
        }
        return new AnalysisFingerprint(sha256(canonical.toString()), ordered);
    }

    /** SHA-256 十六进制摘要。 */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}

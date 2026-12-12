package agent.evidence;

import storage.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.Locale;

/**
 * 证据解析器：把工具证据引用解析到实际数据库记录（用户/日期/版本由引用本身携带）。
 *
 * <p>只读、失败不猜测：找不到返回 NOT_FOUND，无法解析的类别返回 UNSUPPORTED，
 * 数据库异常返回 ERROR。调用方决定 UNSUPPORTED 是否放行（评测默认不放行）。</p>
 */
public final class EvidenceVerifier {

    public enum Status {
        VERIFIED,
        NOT_FOUND,
        UNSUPPORTED,
        ERROR
    }

    public record Verification(Status status, String detail) {
        public boolean verified() {
            return status == Status.VERIFIED;
        }
    }

    /** 校验一条证据引用。profileId 可为空（默认档案）。 */
    public Verification verify(String ref, String profileId) {
        if (ref == null || ref.isBlank()) {
            return new Verification(Status.NOT_FOUND, "空证据");
        }
        int split = ref.indexOf(':');
        if (split <= 0 || split == ref.length() - 1) {
            return new Verification(Status.UNSUPPORTED, "证据格式不支持：" + ref);
        }
        String kind = ref.substring(0, split).toLowerCase(Locale.ROOT);
        String rest = ref.substring(split + 1);
        String first = rest.split(":")[0];
        try {
            return switch (kind) {
                case "session" -> verifySession(first);
                case "diet" -> verifyDateText("diet_entry", "entry_date", first);
                case "body", "weight" -> verifyDateMillis("body_data", "date", first);
                case "planned" -> verifyPlanned(first);
                case "memory" -> verifyMemory(first, profileId);
                case "profile" -> verifyProfile(profileId);
                default -> new Verification(Status.UNSUPPORTED, "证据类别未登记：" + kind);
            };
        } catch (RuntimeException failure) {
            return new Verification(Status.ERROR, "证据校验失败：" + failure.getMessage());
        }
    }

    private static Verification verifySession(String token) {
        // clientId 优先；数字/UUID 形态查 client_id，日期形态查 training_date。
        try (Connection connection = Database.getConnection()) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT 1 FROM training_session WHERE client_id = ? LIMIT 1")) {
                ps.setString(1, token);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return new Verification(Status.VERIFIED, "session client_id");
                }
            }
            LocalDate date = parseDate(token);
            if (date == null) return new Verification(Status.NOT_FOUND, "无法解析 session 证据：" + token);
            long[] range = dayRange(date);
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT 1 FROM training_session WHERE training_date >= ? AND training_date < ? LIMIT 1")) {
                ps.setLong(1, range[0]);
                ps.setLong(2, range[1]);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next()
                            ? new Verification(Status.VERIFIED, "session date")
                            : new Verification(Status.NOT_FOUND, "session 日期无记录：" + token);
                }
            }
        } catch (Exception failure) {
            return new Verification(Status.ERROR, "session 校验失败：" + failure.getMessage());
        }
    }

    private static Verification verifyDateText(String table, String column, String token) {
        LocalDate date = parseDate(token);
        if (date == null) return new Verification(Status.NOT_FOUND, "无法解析日期证据：" + token);
        String sql = "SELECT 1 FROM " + table + " WHERE " + column + " = ? LIMIT 1";
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, date.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new Verification(Status.VERIFIED, table + " 日期存在")
                        : new Verification(Status.NOT_FOUND, table + " 日期无记录：" + token);
            }
        } catch (Exception failure) {
            return new Verification(Status.ERROR, "证据校验失败：" + failure.getMessage());
        }
    }

    /** 表里存 epoch 毫秒（body_data/training_session/planned_workout）。 */
    private static Verification verifyDateMillis(String table, String column, String token) {
        LocalDate date = parseDate(token);
        if (date == null) return new Verification(Status.NOT_FOUND, "无法解析日期证据：" + token);
        long[] range = dayRange(date);
        String sql = "SELECT 1 FROM " + table + " WHERE " + column + " >= ? AND " + column + " < ? LIMIT 1";
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, range[0]);
            ps.setLong(2, range[1]);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new Verification(Status.VERIFIED, table + " 日期存在")
                        : new Verification(Status.NOT_FOUND, table + " 日期无记录：" + token);
            }
        } catch (Exception failure) {
            return new Verification(Status.ERROR, "证据校验失败：" + failure.getMessage());
        }
    }

    private static long[] dayRange(LocalDate date) {
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        long start = date.atStartOfDay(zone).toInstant().toEpochMilli();
        long end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        return new long[]{start, end};
    }

    private static Verification verifyPlanned(String token) {
        try (Connection connection = Database.getConnection()) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT 1 FROM planned_workout WHERE uuid = ? LIMIT 1")) {
                ps.setString(1, token);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return new Verification(Status.VERIFIED, "planned uuid");
                }
            }
            LocalDate date = parseDate(token);
            if (date == null) return new Verification(Status.NOT_FOUND, "planned 证据无法解析：" + token);
            long[] range = dayRange(date);
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT 1 FROM planned_workout WHERE workout_date >= ? AND workout_date < ? LIMIT 1")) {
                ps.setLong(1, range[0]);
                ps.setLong(2, range[1]);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next()
                            ? new Verification(Status.VERIFIED, "planned date")
                            : new Verification(Status.NOT_FOUND, "planned 日期无记录：" + token);
                }
            }
        } catch (Exception failure) {
            return new Verification(Status.ERROR, "planned 校验失败：" + failure.getMessage());
        }
    }

    private static Verification verifyMemory(String id, String profileId) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT 1 FROM agent_memory WHERE id = ? AND (? IS NULL OR profile_id = ?)")) {
            String pid = profileId == null || profileId.isBlank() ? null : profileId;
            ps.setString(1, id);
            ps.setString(2, pid);
            ps.setString(3, pid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new Verification(Status.VERIFIED, "memory id")
                        : new Verification(Status.NOT_FOUND, "memory 不存在：" + id);
            }
        } catch (Exception failure) {
            return new Verification(Status.ERROR, "memory 校验失败：" + failure.getMessage());
        }
    }

    private static Verification verifyProfile(String profileId) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT 1 FROM profile WHERE id = ? LIMIT 1")) {
            ps.setString(1, profileId == null || profileId.isBlank()
                    ? Database.DEFAULT_PROFILE_ID : profileId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new Verification(Status.VERIFIED, "profile 存在")
                        : new Verification(Status.NOT_FOUND, "profile 不存在");
            }
        } catch (Exception failure) {
            return new Verification(Status.ERROR, "profile 校验失败：" + failure.getMessage());
        }
    }

    private static LocalDate parseDate(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            return LocalDate.parse(token.trim());
        } catch (RuntimeException invalid) {
            return null;
        }
    }
}

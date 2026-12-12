package application;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import model.TrainingPlan;
import model.TrainingSession;
import storage.Database;
import storage.TrainingSessionStorage;

/**
 * 训练应用服务（M1 薄层）：把草稿与会话完成流程收敛为可测试的事务边界。
 *
 * <p><b>持久化边界</b>：M1 的组级实时持久化用「整份草稿 JSON」承载——专注训练模型
 * （M1-05）在内存里维护 completeSet/undoSet，随操作调用
 * {@link #saveDraft(String, String, String)} 落一盘；结束训练时
 * {@link #finishSession(TrainingPlan, TrainingSession, String)} 一次性把会话、记录、组写入
 * 关系表（单事务），成功后删除草稿。
 *
 * <p><b>明确未实现</b>：DB 级逐组 upsert（completeSet/undoSet 直接写 {@code training_set}）
 * 推迟到 M2；本类没有、也不假装有这些方法，也没有引入事件总线或 DTO 事件。
 */
public class TrainingApplicationService {

    /** 草稿快照；revision 从 1 开始，每次保存 +1。 */
    public record SessionDraft(String sessionKey, String planName, String payloadJson,
                               long revision, String updatedAt) {
    }

    private static final String SELECT_DRAFT_SQL = """
        SELECT session_key, plan_name, payload_json, revision, updated_at
        FROM workout_session_draft
        WHERE session_key = ?
        """;

    private static final String UPSERT_DRAFT_SQL = """
        INSERT INTO workout_session_draft (session_key, plan_name, payload_json, updated_at, revision)
        VALUES (?, ?, ?, CURRENT_TIMESTAMP, 1)
        ON CONFLICT(session_key) DO UPDATE SET
            plan_name = excluded.plan_name,
            payload_json = excluded.payload_json,
            updated_at = CURRENT_TIMESTAMP,
            revision = workout_session_draft.revision + 1
        """;

    private static final String UPDATE_DRAFT_IF_REVISION_SQL = """
        UPDATE workout_session_draft
        SET plan_name = ?, payload_json = ?, updated_at = CURRENT_TIMESTAMP, revision = revision + 1
        WHERE session_key = ? AND revision = ?
        """;

    private final TrainingSessionStorage sessionStorage;

    /** 生产构造：使用默认 SQLite 存储（首次调用会触发数据库初始化）。 */
    public TrainingApplicationService() {
        this(new TrainingSessionStorage());
    }

    /** 测试/替换构造：注入存储实现。 */
    public TrainingApplicationService(TrainingSessionStorage sessionStorage) {
        if (sessionStorage == null) {
            throw new DomainError(DomainError.Code.INVALID, "sessionStorage 不能为 null");
        }
        this.sessionStorage = sessionStorage;
    }

    /**
     * 保存草稿（无版本校验 upsert）：不存在则新建 revision=1，已存在则 revision+1。
     *
     * @return 保存后的新 revision
     */
    public long saveDraft(String sessionKey, String planName, String payloadJson) {
        String key = requireKey(sessionKey);
        String plan = planName == null ? "" : planName.trim();
        String payload = requirePayload(payloadJson);
        return Database.inTransaction(connection -> {
            try (PreparedStatement pstmt = connection.prepareStatement(UPSERT_DRAFT_SQL)) {
                pstmt.setString(1, key);
                pstmt.setString(2, plan);
                pstmt.setString(3, payload);
                pstmt.executeUpdate();
            }
            return readDraftRevision(connection, key);
        }, "保存训练草稿失败：" + key);
    }

    /**
     * 保存草稿（乐观锁）：只有当前 revision 等于 expectedRevision 才写入。
     *
     * <p>草稿不存在抛 {@link DomainError.Code#NOT_FOUND}；版本不匹配抛
     * {@link DomainError.Code#CONFLICT}（UI 应以「有另一份未保存的修改」提示，而不是覆盖）。
     *
     * @return 保存后的新 revision（expectedRevision + 1）
     */
    public long saveDraft(String sessionKey, String planName, String payloadJson, long expectedRevision) {
        String key = requireKey(sessionKey);
        if (expectedRevision < 1) {
            throw new DomainError(DomainError.Code.INVALID, "expectedRevision 必须 >= 1");
        }
        String plan = planName == null ? "" : planName.trim();
        String payload = requirePayload(payloadJson);
        return Database.inTransaction(connection -> {
            try (PreparedStatement pstmt = connection.prepareStatement(UPDATE_DRAFT_IF_REVISION_SQL)) {
                pstmt.setString(1, plan);
                pstmt.setString(2, payload);
                pstmt.setString(3, key);
                pstmt.setLong(4, expectedRevision);
                if (pstmt.executeUpdate() == 0) {
                    long current = readDraftRevision(connection, key);
                    if (current == 0) {
                        throw new DomainError(DomainError.Code.NOT_FOUND, "草稿不存在：" + key);
                    }
                    throw new DomainError(DomainError.Code.CONFLICT,
                            "草稿版本冲突：期望 revision " + expectedRevision + "，当前 " + current);
                }
            }
            return expectedRevision + 1;
        }, "保存训练草稿失败：" + key);
    }

    /**
     * 列出某计划下全部草稿（新的来源隔离键之后，今日页需要跨来源查找）。
     * 按更新时间倒序，最多 50 条；损坏草稿由调用方安全降级。
     */
    public java.util.List<SessionDraft> listDrafts(String planName) {
        String plan = planName == null ? "" : planName.trim();
        if (plan.isEmpty()) {
            return java.util.List.of();
        }
        return Database.inTransaction(connection -> {
            java.util.List<SessionDraft> drafts = new java.util.ArrayList<>();
            try (PreparedStatement pstmt = connection.prepareStatement(
                    "SELECT session_key, plan_name, payload_json, revision, updated_at "
                            + "FROM workout_session_draft WHERE plan_name = ? "
                            + "ORDER BY updated_at DESC, revision DESC LIMIT 50")) {
                pstmt.setString(1, plan);
                try (ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        drafts.add(new SessionDraft(rs.getString("session_key"),
                                rs.getString("plan_name"), rs.getString("payload_json"),
                                rs.getLong("revision"), rs.getString("updated_at")));
                    }
                }
            }
            return drafts;
        }, "读取训练草稿列表失败：" + plan);
    }

    /** 读取草稿；不存在返回 null（UI 用 null 表示「没有可恢复的训练」）。 */
    public SessionDraft loadDraft(String sessionKey) {
        if (sessionKey == null || sessionKey.isBlank()) {
            return null;
        }
        String key = sessionKey.trim();
        return Database.inTransaction(connection -> {
            try (PreparedStatement pstmt = connection.prepareStatement(SELECT_DRAFT_SQL)) {
                pstmt.setString(1, key);
                try (ResultSet rs = pstmt.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    return new SessionDraft(rs.getString("session_key"),
                            rs.getString("plan_name"),
                            rs.getString("payload_json"),
                            rs.getLong("revision"),
                            rs.getString("updated_at"));
                }
            }
        }, "读取训练草稿失败：" + key);
    }

    /** 删除草稿；返回是否真的删掉了一行（重复删除返回 false，不抛异常）。 */
    public boolean deleteDraft(String sessionKey) {
        if (sessionKey == null || sessionKey.isBlank()) {
            return false;
        }
        String key = sessionKey.trim();
        return Database.inTransaction(connection -> {
            try (PreparedStatement pstmt = connection.prepareStatement(
                    "DELETE FROM workout_session_draft WHERE session_key = ?")) {
                pstmt.setString(1, key);
                return pstmt.executeUpdate() > 0;
            }
        }, "删除训练草稿失败：" + key);
    }

    /**
     * 结束训练：幂等保存会话（同一 plan + client_id 只落库一次），成功后删除草稿。
     *
     * <p>保存走 {@link TrainingSessionStorage#saveSessionIdempotent}，会话/记录/组在单事务内提交，
     * 30 组一次写入不会出现半份数据。草稿删除是独立事务；即使删除失败，重复调用
     * finishSession 也只会返回第一次的 session id，不会重复入账。
     *
     * @return 会话 ID
     */
    public int finishSession(TrainingPlan plan, TrainingSession session, String draftSessionKey) {
        if (plan == null) {
            throw new DomainError(DomainError.Code.INVALID, "训练计划不能为 null");
        }
        if (session == null) {
            throw new DomainError(DomainError.Code.INVALID, "训练会话不能为 null");
        }
        int sessionId;
        try {
            sessionId = sessionStorage.saveSessionIdempotent(plan, session);
        } catch (DomainError e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DomainError(DomainError.Code.INTERNAL, "保存训练会话失败：" + e.getMessage(), e);
        }
        if (sessionId <= 0) {
            throw new DomainError(DomainError.Code.INVALID, "训练会话为空，未写入数据库");
        }
        if (draftSessionKey != null && !draftSessionKey.isBlank()) {
            deleteDraft(draftSessionKey);
        }
        return sessionId;
    }

    private static long readDraftRevision(Connection connection, String sessionKey) throws SQLException {
        try (PreparedStatement pstmt = connection.prepareStatement(
                "SELECT revision FROM workout_session_draft WHERE session_key = ?")) {
            pstmt.setString(1, sessionKey);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getLong("revision") : 0L;
            }
        }
    }

    private static String requireKey(String sessionKey) {
        if (sessionKey == null || sessionKey.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "sessionKey 不能为空");
        }
        return sessionKey.trim();
    }

    private static String requirePayload(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "payloadJson 不能为空");
        }
        return payloadJson;
    }
}

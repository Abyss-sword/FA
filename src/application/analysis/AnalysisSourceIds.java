package application.analysis;

import model.TrainingSession;

import java.time.LocalDate;

/**
 * 来源记录 id 的稳定格式（AN-01 可追溯契约）。
 *
 * <p>UI 深度分析页点击任意点/明细行时，按前缀把 sourceId 解析回原始记录：</p>
 * <ul>
 *   <li>{@code session:<clientId>}（旧数据无 clientId 时为 {@code session:<localDate>}）→ training_session；</li>
 *   <li>{@code body:<localDate>} → body_data（user+date 唯一）；</li>
 *   <li>{@code diet:<id>} → diet_entry（营养视图预留）；</li>
 *   <li>{@code planned:<uuid>} → planned_workout；</li>
 *   <li>{@code plan_version:<id>} → plan_version；</li>
 *   <li>{@code cycle:<id>} → cycle；</li>
 *   <li>{@code recommendation:<id>} → recommendation；</li>
 *   <li>{@code proposal:<id>} → action_proposal。</li>
 * </ul>
 *
 * <p>来源 id 只是定位键，不含值/隐私文本；无效参数抛 IllegalArgumentException，避免生成打不开的引用。</p>
 */
public final class AnalysisSourceIds {

    /** 训练会话前缀。 */
    public static final String SESSION = "session:";
    /** 身体测量前缀。 */
    public static final String BODY = "body:";
    /** 饮食记录前缀。 */
    public static final String DIET = "diet:";
    /** 计划日程前缀。 */
    public static final String PLANNED = "planned:";
    /** 计划版本前缀。 */
    public static final String PLAN_VERSION = "plan_version:";
    /** 训练周期前缀。 */
    public static final String CYCLE = "cycle:";
    /** 建议前缀。 */
    public static final String RECOMMENDATION = "recommendation:";
    /** 提案前缀。 */
    public static final String PROPOSAL = "proposal:";

    private AnalysisSourceIds() {
    }

    /** 训练会话来源：优先 client_id（稳定幂等键），旧数据退回本地日期。 */
    public static String session(TrainingSession session) {
        if (session == null) {
            throw new IllegalArgumentException("训练会话不能为空");
        }
        String clientId = session.getClientId();
        if (clientId != null && !clientId.isBlank()) {
            return SESSION + clientId.trim();
        }
        return SESSION + session.getDate();
    }

    /** 身体测量来源：body:<date>（同一天只有一条测量记录）。 */
    public static String body(LocalDate date) {
        requireDate(date);
        return BODY + date;
    }

    /** 饮食记录来源：diet:<id>。 */
    public static String diet(long entryId) {
        if (entryId <= 0) {
            throw new IllegalArgumentException("饮食记录 id 必须为正数：" + entryId);
        }
        return DIET + entryId;
    }

    /** 计划日程来源：planned:<uuid>。 */
    public static String plannedWorkout(String workoutUuid) {
        return PLANNED + requireText(workoutUuid, "计划日程 uuid");
    }

    /** 计划日程来源：uuid 缺失时退回日期定位键 planned:date:<yyyy-MM-dd>（旧数据/触发器未补 uuid 的兜底）。 */
    public static String plannedWorkout(String workoutUuid, LocalDate fallbackDate) {
        if (workoutUuid == null || workoutUuid.isBlank()) {
            requireDate(fallbackDate);
            return PLANNED + "date:" + fallbackDate;
        }
        return plannedWorkout(workoutUuid);
    }
    /** 计划版本来源：plan_version:<id>。 */
    public static String planVersion(String versionId) {
        return PLAN_VERSION + requireText(versionId, "计划版本 id");
    }

    /** 训练周期来源：cycle:<id>。 */
    public static String cycle(String cycleId) {
        return CYCLE + requireText(cycleId, "训练周期 id");
    }

    /** 建议来源：recommendation:<id>。 */
    public static String recommendation(String recommendationId) {
        return RECOMMENDATION + requireText(recommendationId, "建议 id");
    }

    /** 提案来源：proposal:<id>。 */
    public static String proposal(String proposalId) {
        return PROPOSAL + requireText(proposalId, "提案 id");
    }

    /** 来源类型（冒号前的稳定前缀，含冒号），无法识别返回空串。 */
    public static String type(String sourceId) {
        if (sourceId == null) {
            return "";
        }
        String text = sourceId.trim();
        int index = text.indexOf(':');
        return index <= 0 ? "" : text.substring(0, index + 1);
    }

    /** 来源定位键（冒号后的部分），无法识别返回空串。 */
    public static String payload(String sourceId) {
        if (sourceId == null) {
            return "";
        }
        String text = sourceId.trim();
        int index = text.indexOf(':');
        return index < 0 || index == text.length() - 1 ? "" : text.substring(index + 1);
    }

    /** 是否是已知来源类型。 */
    public static boolean isKnown(String sourceId) {
        String type = type(sourceId);
        return SESSION.equals(type) || BODY.equals(type) || DIET.equals(type) || PLANNED.equals(type)
                || PLAN_VERSION.equals(type) || CYCLE.equals(type)
                || RECOMMENDATION.equals(type) || PROPOSAL.equals(type);
    }

    private static void requireDate(LocalDate date) {
        if (date == null) {
            throw new IllegalArgumentException("来源日期不能为空");
        }
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        return value.trim();
    }
}

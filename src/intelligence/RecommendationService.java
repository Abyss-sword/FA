package intelligence;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 建议服务（ALG-01~03 公共出口）：把进阶决策/负荷恢复结果转换为带证据、解释与有效期的建议。
 *
 * <p>只生成建议、不写数据库、不改变计划；有效期默认 7 天（可构造覆盖），过期后由
 * {@link #expireIfNeeded(Recommendation)} 或仓储更新状态。时间通过 {@link Clock} 注入，便于测试。
 */
public final class RecommendationService {

    /** 负荷建议结论：数据不足。 */
    public static final String DECISION_INSUFFICIENT = "INSUFFICIENT";
    /** 负荷建议结论：仅描述性复查（不推断风险）。 */
    public static final String DECISION_DESCRIPTIVE_REVIEW = "DESCRIPTIVE_LOAD_REVIEW";
    /** 原因码：ACWR 不可计算。 */
    public static final String REASON_ACWR_UNAVAILABLE = "ACWR_UNAVAILABLE";
    /** 原因码：ACWR 仅描述性。 */
    public static final String REASON_ACWR_DESCRIPTIVE_ONLY = "ACWR_DESCRIPTIVE_ONLY";
    /** 原因码：无训练记录。 */
    public static final String REASON_NO_TRAINING_RECORD = "NO_TRAINING_RECORD";
    /** 原因码：旧数据只有日期，时间未知。 */
    public static final String REASON_TIME_UNKNOWN = "TIME_UNKNOWN";
    /** 原因码：主观输入缺失。 */
    public static final String REASON_SUBJECTIVE_MISSING = "SUBJECTIVE_INPUT_MISSING";

    private final Clock clock;
    private final int validityDays;

    public RecommendationService() {
        this(Clock.systemUTC(), AlgorithmVersion.RECOMMENDATION_VALIDITY_DAYS);
    }

    public RecommendationService(Clock clock) {
        this(clock, AlgorithmVersion.RECOMMENDATION_VALIDITY_DAYS);
    }

    public RecommendationService(Clock clock, int validityDays) {
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.validityDays = Math.max(0, validityDays);
    }

    /** 进阶建议：直接承接 ProgressionDecision（不增删结论，只补解释与有效期）。 */
    public Recommendation forProgression(String subjectId, ProgressionDecision decision) {
        if (decision == null) {
            throw new IllegalArgumentException("进阶决策不能为空");
        }
        Instant now = clock.instant();
        return new Recommendation(null, RecommendationType.PROGRESSION, decision.decision().name(),
                decision.reasonCodes(), decision.evidenceRefs(), decision.confidenceClass(),
                decision.algorithmVersion(), now, expiresAt(now), RecommendationStatus.ACTIVE,
                subjectId, progressionSummary(decision));
    }

    /** 负荷/恢复建议：只描述最近训练、剂量与 ACWR，不给风险概率或安全区间。 */
    public Recommendation forLoadRecovery(String subjectId, LoadRecoveryService.AcwrDescription acwr,
                                          LoadRecoveryService.RecoveryHints hints) {
        if (hints == null) {
            throw new IllegalArgumentException("恢复提示不能为空");
        }
        Instant now = clock.instant();
        List<String> reasons = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        boolean acwrAvailable = acwr != null && acwr.isAvailable();
        if (acwrAvailable) {
            reasons.add(REASON_ACWR_DESCRIPTIVE_ONLY);
            evidence.add(acwr.metric().metricId());
            evidence.addAll(acwr.metric().sourceIds());
        } else {
            reasons.add(REASON_ACWR_UNAVAILABLE);
        }
        if (!hints.missingInputs().isEmpty()) {
            reasons.add(REASON_SUBJECTIVE_MISSING);
        }
        if (hints.completeness() == DataCompleteness.INSUFFICIENT) {
            reasons.add(REASON_NO_TRAINING_RECORD);
        }
        boolean timeUnknown = hints.hints().stream().anyMatch(hint ->
                LoadRecoveryService.RecoveryHint.KIND_LAST_TRAINING.equals(hint.kind())
                        && hint.message().contains("无法精确到小时"));
        if (timeUnknown) {
            reasons.add(REASON_TIME_UNKNOWN);
        }
        ConfidenceClass confidence = acwrAvailable ? ConfidenceClass.LOW : ConfidenceClass.INSUFFICIENT;
        String decision = acwrAvailable ? DECISION_DESCRIPTIVE_REVIEW : DECISION_INSUFFICIENT;
        String summary = hints.headline() + (acwrAvailable ? " " + acwr.interpretation() : "");
        return new Recommendation(null, RecommendationType.LOAD_RECOVERY, decision, reasons, evidence,
                confidence, AlgorithmVersion.ALG_03, now, expiresAt(now), RecommendationStatus.ACTIVE,
                subjectId, summary);
    }

    /** 若已过期且仍为 ACTIVE，返回 EXPIRED 副本；否则原样返回。 */
    public Recommendation expireIfNeeded(Recommendation recommendation) {
        if (recommendation == null) {
            return null;
        }
        return recommendation.isExpired(clock.instant())
                ? recommendation.withStatus(RecommendationStatus.EXPIRED) : recommendation;
    }

    /** 批量过期处理。 */
    public List<Recommendation> expireIfNeeded(List<Recommendation> recommendations) {
        if (recommendations == null || recommendations.isEmpty()) {
            return List.of();
        }
        return recommendations.stream().map(this::expireIfNeeded).toList();
    }

    /** 建议有效期终点。 */
    public Instant expiresAt(Instant generatedAt) {
        Instant base = generatedAt == null ? clock.instant() : generatedAt;
        return base.plus(validityDays, ChronoUnit.DAYS);
    }

    private static String progressionSummary(ProgressionDecision decision) {
        Double suggestedLoad = decision.suggestedLoadKg();
        String suggestedText = suggestedLoad == null ? null : MetricService.round(suggestedLoad) + " kg";
        return switch (decision.decision()) {
            case PROPOSE_INCREASE -> suggestedText == null
                    ? "建议加重，但当前缺少可展示的目标重量（需用户确认）。"
                    : "建议将重量提高到 " + suggestedText + "（需用户确认）。";
            case HOLD_AND_PROGRESS_REPS -> suggestedText == null
                    ? "建议维持当前重量，继续推进次数。"
                    : "建议维持 " + suggestedText + "，继续推进次数。";
            case PROPOSE_REVIEW_OR_DECREASE -> "建议复查负荷与恢复情况，必要时减重（不自动减）。";
            case REVIEW_REQUIRED -> "检测到疼痛或失败记录：请先检查动作与恢复，再决定是否进阶。";
            case INSUFFICIENT -> "可比历史不足，暂不给出加重建议。";
        };
    }
}

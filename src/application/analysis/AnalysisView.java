package application.analysis;

import java.util.Locale;

/**
 * 深度分析五视图（3.0 规范 §3.5 / AN-01）。
 *
 * <p>本枚举是数据层与 UI 的稳定契约：UI 深度分析页按 {@link #id()} 或枚举名切换查询，
 * 用 {@link #i18nKey()} 取本地化标题（文案键由 UI 层补充，数据层不写 messages），
 * 用 {@link #displayNameZh()} 作为无 i18n 场景（导出/测试/日志）的中文回退。</p>
 */
public enum AnalysisView {

    /** 身体变化：体重/体脂/围度实测 + 平滑趋势。 */
    BODY("body", "身体变化", "analysis.view.body"),
    /** 力量表现：按动作的 e1RM/重量/次数/PR。 */
    STRENGTH("strength", "力量表现", "analysis.view.strength"),
    /** 肌群训练量：工作组/直接组/间接组/等效组。 */
    MUSCLE_VOLUME("muscle_volume", "肌群训练量", "analysis.view.muscleVolume"),
    /** 负荷/恢复：负荷分量、描述性 ACWR、恢复提示。 */
    LOAD_RECOVERY("load_recovery", "负荷/恢复", "analysis.view.loadRecovery"),
    /** 周期复盘：计划快照 vs 实际、进阶决策与用户采纳结果。 */
    CYCLE_REVIEW("cycle_review", "周期复盘", "analysis.view.cycleReview");

    private final String id;
    private final String displayNameZh;
    private final String i18nKey;

    AnalysisView(String id, String displayNameZh, String i18nKey) {
        this.id = id;
        this.displayNameZh = displayNameZh;
        this.i18nKey = i18nKey;
    }

    /** 稳定视图 id（缓存键、导出、查询参数使用；不随语言变化）。 */
    public String id() {
        return id;
    }

    /** 中文回退标题：仅用于导出/日志/测试，UI 应使用 {@link #i18nKey()}。 */
    public String displayNameZh() {
        return displayNameZh;
    }

    /** 建议的 i18n 键（UI 层补充中英文文案；数据层不改 messages 文件）。 */
    public String i18nKey() {
        return i18nKey;
    }

    /** 是否使用训练记录（BODY 以外的四个视图）。 */
    public boolean usesTrainingData() {
        return this != BODY;
    }

    /**
     * 解析视图：接受 {@link #id()}、枚举名（不区分大小写）或中文标题。
     *
     * @throws IllegalArgumentException 无法识别时抛出（消息含可用取值）
     */
    public static AnalysisView parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("分析视图不能为空；可用值：BODY/STRENGTH/MUSCLE_VOLUME/LOAD_RECOVERY/CYCLE_REVIEW");
        }
        String text = raw.trim();
        for (AnalysisView view : values()) {
            if (view.id.equalsIgnoreCase(text) || view.name().equalsIgnoreCase(text)
                    || view.displayNameZh.equals(text)) {
                return view;
            }
        }
        String normalized = text.toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (AnalysisView view : values()) {
            if (view.id.equals(normalized)) {
                return view;
            }
        }
        throw new IllegalArgumentException("无法识别的分析视图：" + raw
                + "；可用值：BODY/STRENGTH/MUSCLE_VOLUME/LOAD_RECOVERY/CYCLE_REVIEW");
    }
}

package ui.anatomy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import model.MuscleGroup;
import util.LanguageManager;

/**
 * 人体肌群图的中英文文案与格式化（M3 SVG 人体肌群图）。
 *
 * <p>肌群名/区域名优先复用既有 {@code messages_zh_CN.properties} 与
 * {@code messages_en_US.properties} 的 {@code muscle.group.*}、{@code exercise.region.*} 键；
 * 本组件新增的图例/免责声明/提示文案先内置中英文两份，避免在 M3 子任务里改动全局 i18n 资源文件。
 * 若后续把这些键登记进 properties，只需替换本类内部的 {@code text(zh, en)} 取值来源，
 * 视图与数据契约无需改动（建议键名见任务报告）。
 *
 * <p>本类不依赖 JavaFX 工具包（只读取 LanguageManager 的当前语言），可在纯单元测试中使用。
 */
public final class BodyMapTexts {

    private static final String GROUP_SEPARATOR = " · ";

    private static final Map<String, String> REGION_ZH;
    private static final Map<String, String> REGION_EN;
    private static final Map<MuscleGroup, String> GROUP_EN;

    static {
        Map<String, String> zh = new LinkedHashMap<>();
        zh.put("upper", "上胸");
        zh.put("midlower", "中下胸");
        zh.put("back.uppertrap", "上斜方");
        zh.put("back.midlowertrap", "中下斜方");
        zh.put("back.lats", "背阔肌");
        zh.put("back.teres", "大圆肌");
        zh.put("back.rhomboids", "菱形肌");
        zh.put("back.erector", "竖脊肌");
        zh.put("legs.quads", "股四头肌");
        zh.put("legs.hamstrings", "腘绳肌");
        zh.put("shoulders.front", "前束");
        zh.put("shoulders.mid", "中束");
        zh.put("shoulders.rear", "后束");
        zh.put("arms.biceps", "二头肌");
        zh.put("arms.triceps", "三头肌");
        zh.put("arms.forearm", "前臂");
        zh.put("core.stability", "核心稳定");
        zh.put("core.abs", "腹直肌");
        zh.put("core.obliques", "侧腹");
        REGION_ZH = Collections.unmodifiableMap(zh);

        Map<String, String> en = new LinkedHashMap<>();
        en.put("upper", "Upper chest");
        en.put("midlower", "Mid/lower chest");
        en.put("back.uppertrap", "Upper traps");
        en.put("back.midlowertrap", "Mid/lower traps");
        en.put("back.lats", "Lats");
        en.put("back.teres", "Teres major");
        en.put("back.rhomboids", "Rhomboids");
        en.put("back.erector", "Erectors");
        en.put("legs.quads", "Quads");
        en.put("legs.hamstrings", "Hamstrings");
        en.put("shoulders.front", "Front delts");
        en.put("shoulders.mid", "Side delts");
        en.put("shoulders.rear", "Rear delts");
        en.put("arms.biceps", "Biceps");
        en.put("arms.triceps", "Triceps");
        en.put("arms.forearm", "Forearms");
        en.put("core.stability", "Core stability");
        en.put("core.abs", "Abs");
        en.put("core.obliques", "Obliques");
        REGION_EN = Collections.unmodifiableMap(en);

        Map<MuscleGroup, String> groups = new LinkedHashMap<>();
        groups.put(MuscleGroup.LEGS, "Legs");
        groups.put(MuscleGroup.CHEST, "Chest");
        groups.put(MuscleGroup.BACK, "Back");
        groups.put(MuscleGroup.SHOULDERS, "Shoulders");
        groups.put(MuscleGroup.ARMS, "Arms");
        groups.put(MuscleGroup.CORE, "Core");
        groups.put(MuscleGroup.GLUTES, "Glutes");
        groups.put(MuscleGroup.CALVES, "Calves");
        groups.put(MuscleGroup.NECK, "Neck");
        groups.put(MuscleGroup.TRAPS, "Traps");
        groups.put(MuscleGroup.CARDIO, "Cardio");
        GROUP_EN = Collections.unmodifiableMap(groups);
    }

    private final boolean english;

    private BodyMapTexts(boolean english) {
        this.english = english;
    }

    /** 中文文案。 */
    public static BodyMapTexts chinese() {
        return new BodyMapTexts(false);
    }

    /** 英文文案。 */
    public static BodyMapTexts english() {
        return new BodyMapTexts(true);
    }

    /** 按 {@link LanguageManager} 当前语言返回文案；语言未初始化时回退中文。 */
    public static BodyMapTexts current() {
        try {
            boolean english = LanguageManager.getInstance().getCurrentLanguage()
                    == LanguageManager.Language.ENGLISH;
            return new BodyMapTexts(english);
        } catch (RuntimeException unavailable) {
            return chinese();
        }
    }

    /** 是否为英文文案。 */
    public boolean isEnglish() {
        return english;
    }

    /** 中英文二选一。 */
    public String text(String zh, String en) {
        return english ? en : zh;
    }

    // ---------- 视图静态文案 ----------

    /** 正视人体制图标题。 */
    public String frontCaption() {
        return text("正面", "Front");
    }

    /** 背视人体制图标题。 */
    public String backCaption() {
        return text("背面", "Back");
    }

    /** 辅助区域（非局部肌肉）标题。 */
    public String auxCaption() {
        return text("其他（非局部）", "Other (non-local)");
    }

    /** 图例标题。 */
    public String legendTitle() {
        return text("图例", "Legend");
    }

    /** 悬停/键盘浏览的提示。 */
    public String detailPlaceholder() {
        return text("悬停肌群，或按 Tab / 方向键浏览；回车或空格选中。",
                "Hover a muscle, or use Tab / arrow keys; press Enter or Space to select.");
    }

    /** 文字列表标题（无障碍替代）。 */
    public String textListTitle() {
        return text("文字列表（无障碍替代）", "Text list (accessible alternative)");
    }

    /** 文字列表折叠面板的提示。 */
    public String textListHint() {
        return text("每个肌群的训练量、计划与近期训练说明；内容与图形一致。",
                "Per-muscle volume, plan and recent-training description; same data as the graphic.");
    }

    /** 文字摘要标题。 */
    public String summaryHeader() {
        return text("人体肌群图文字摘要", "Body muscle map text summary");
    }

    /** 时间窗说明前缀。 */
    public String windowPrefix() {
        return text("时间窗：", "Window: ");
    }

    // ---------- 肌群名 ----------

    /** 大肌群名称（优先复用既有 i18n 键，缺失时回退内置文案）。 */
    public String groupName(MuscleGroup group) {
        if (group == null) {
            return text("其他", "Other");
        }
        if (!english) {
            String localized = localized("muscle.group." + group.name().toLowerCase(Locale.ROOT));
            if (localized != null) {
                return localized;
            }
        }
        if (english) {
            return GROUP_EN.getOrDefault(group, group.name());
        }
        return group.getDescription();
    }

    /** 细分区域名称（无区域键时返回 {@code null}）。 */
    public String regionName(BodyMuscle muscle) {
        if (muscle == null || muscle.regionKey() == null) {
            return null;
        }
        if (!english) {
            String localized = localized("exercise.region." + muscle.regionKey());
            if (localized != null) {
                return localized;
            }
        }
        Map<String, String> fallback = english ? REGION_EN : REGION_ZH;
        return fallback.getOrDefault(muscle.regionKey(), muscle.regionKey());
    }

    /** 完整肌群名：有细分区域时显示“大肌群 · 细分区域”，否则只显示大肌群。 */
    public String muscleLabel(BodyMuscle muscle) {
        if (muscle == null) {
            return text("未知肌群", "Unknown muscle");
        }
        String group = groupName(muscle.muscleGroup());
        String region = regionName(muscle);
        return region == null || region.isBlank() ? group : group + GROUP_SEPARATOR + region;
    }

    /** 只有细分区域名（无区域时回退完整肌群名）。 */
    public String muscleNameOnly(BodyMuscle muscle) {
        String region = regionName(muscle);
        return region == null || region.isBlank() ? muscleLabel(muscle) : region;
    }

    // ---------- 状态与图例文案 ----------

    /** “无数据”。 */
    public String noDataLabel() {
        return text("无数据", "No data");
    }

    /** 图例：无数据（灰色）。 */
    public String legendNoData() {
        return text("无数据（灰色）", "No data (gray)");
    }

    /** 图例说明：无数据。 */
    public String legendNoDataDescription() {
        return text("灰色表示该时间窗内没有已完成工作组，不显示虚构强度。",
                "Gray means no completed working sets in this window; no strength is inferred.");
    }

    /** 图例：计划中（未完成）。 */
    public String legendPlanned() {
        return text("计划中（未完成）", "Planned (not completed)");
    }

    /** 图例说明：计划组不计入完成量。 */
    public String legendPlannedDescription() {
        return text("计划组单独标记，不计入完成训练量。",
                "Planned sets are marked separately and are not counted as completed volume.");
    }

    /** 图例：近 7 天训练。 */
    public String legendRecent() {
        return text("近 7 天训练", "Trained in last 7 days");
    }

    /** 图例说明：近期训练。 */
    public String legendRecentDescription() {
        return text("最近 " + BodyMapData.RECENT_WINDOW_DAYS + " 天内有完成组，仅表示“有记录”而不表示已恢复。",
                "Completed sets within the last " + BodyMapData.RECENT_WINDOW_DAYS
                        + " days; this only means recorded, not recovered.");
    }

    /** 图例：动作目标。 */
    public String legendTarget() {
        return text("动作目标", "Exercise target");
    }

    /** 图例说明：动作目标。 */
    public String legendTargetDescription() {
        return text("当前查看动作的目标肌群，仅作定位提示。",
                "Target muscles of the exercise being viewed; navigation hint only.");
    }

    /** 图例说明：量级条目。 */
    public String legendLevelDescription() {
        return text("记录量级（非医学恢复结论）", "Recorded volume bucket (not a medical recovery conclusion)");
    }

    /** 指定 level 的组数区间文案（图例/提示共用）。 */
    public String legendLevel(int level, LevelThresholds thresholds) {
        LevelThresholds effective = thresholds == null ? LevelThresholds.DEFAULT : thresholds;
        if (level <= 0) {
            return noDataLabel();
        }
        if (level >= 4) {
            return english ? effective.minSetsForLevel(4) + "+ sets"
                    : effective.minSetsForLevel(4) + "+ 组";
        }
        int min = effective.minSetsForLevel(level);
        int max = effective.maxSetsForLevel(level);
        return english ? min + "–" + max + " sets" : min + "–" + max + " 组";
    }

    /** 数据来源说明（随模型注入）。 */
    public String dataSourceNote() {
        return text("数据来源：已完成训练组（直接组 + 间接组）按肌群汇总；计划组单独标记，不计入完成训练量。",
                "Data source: completed working sets (direct + indirect) aggregated by muscle; planned sets are marked separately and not counted as completed volume.");
    }

    /** 免责声明：颜色不是医学结论。 */
    public String disclaimer() {
        return text("颜色仅表示该时间窗内已记录训练组数的量级，不表示肌肉恢复程度、损伤风险或任何医学结论。",
                "Colors show only the recorded working-set bucket for this window; they do not indicate muscle recovery, injury risk, or any medical conclusion.");
    }

    // ---------- 单肌群描述 ----------

    /** 单肌群的文字描述（文字摘要、详情标签与无障碍文本共用）。 */
    public String describe(MuscleState state) {
        if (state == null) {
            return noDataLabel();
        }
        StringBuilder builder = new StringBuilder(muscleLabel(state.muscle())).append(text("：", ": "));
        if (!state.hasData()) {
            if (state.plannedSets() > 0) {
                builder.append(text("无完成组（计划 " + state.plannedSets() + " 组，未计入训练量）",
                        "No completed sets (" + state.plannedSets() + " planned, not counted)"));
            } else {
                builder.append(noDataLabel());
            }
            if (state.target()) {
                builder.append(text("，动作目标", ", exercise target"));
            }
            return builder.toString();
        }
        builder.append(setsSummary(state.sets(), state.directSets(), state.indirectSets()));
        if (state.isRecent(BodyMapData.RECENT_WINDOW_DAYS)) {
            builder.append(text("，", ", ")).append(recentText(state.recentDays()));
        }
        if (state.plannedSets() > 0) {
            builder.append(text("，计划 " + state.plannedSets() + " 组（未计入完成量）",
                    ", " + state.plannedSets() + " planned (not counted)"));
        }
        if (state.target()) {
            builder.append(text("，动作目标", ", exercise target"));
        }
        return builder.toString();
    }

    /** 鼠标悬停/焦点详情提示（多行）。 */
    public String tooltip(MuscleState state, LevelThresholds thresholds) {
        if (state == null) {
            return noDataLabel();
        }
        LevelThresholds effective = thresholds == null ? LevelThresholds.DEFAULT : thresholds;
        StringBuilder builder = new StringBuilder(muscleLabel(state.muscle()));
        builder.append(System.lineSeparator()).append(text("工作组：", "Working sets: "))
                .append(state.sets());
        if (state.hasData()) {
            builder.append(text("（直接 " + state.directSets() + " / 间接 " + state.indirectSets() + "）",
                    " (" + state.directSets() + " direct / " + state.indirectSets() + " indirect)"));
        }
        if (state.plannedSets() > 0) {
            builder.append(System.lineSeparator()).append(text("计划：", "Planned: "))
                    .append(state.plannedSets()).append(text(" 组（未计入完成量）",
                            " sets (not counted as completed)"));
        }
        if (state.recentDays() != null) {
            builder.append(System.lineSeparator()).append(text("最近训练：", "Last trained: "))
                    .append(recentText(state.recentDays()));
        }
        builder.append(System.lineSeparator()).append(text("量级：", "Volume bucket: "))
                .append(legendLevel(state.level(), effective));
        if (state.target()) {
            builder.append(System.lineSeparator()).append(text("动作目标", "Exercise target"));
        }
        return builder.toString();
    }

    /** “N 组（直接 X / 间接 Y）”。 */
    public String setsSummary(int sets, int directSets, int indirectSets) {
        return english
                ? sets + " sets (" + directSets + " direct / " + indirectSets + " indirect)"
                : sets + " 组（直接 " + directSets + " / 间接 " + indirectSets + "）";
    }

    /** 最近训练天数文案。 */
    public String recentText(int days) {
        if (days <= 0) {
            return text("今天", "today");
        }
        return english ? (days == 1 ? "1 day ago" : days + " days ago") : days + " 天前";
    }

    // ---------- 内部工具 ----------

    private String localized(String key) {
        try {
            String value = LanguageManager.getInstance().getString(key);
            if (value == null || value.isBlank() || value.equals(key)) {
                return null;
            }
            return value;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}


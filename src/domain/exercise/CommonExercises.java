package domain.exercise;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 常用 100 动作的元数据补齐（EX-01）：英文名、常用别名、教学映射。
 *
 * <p>数据边界：</p>
 * <ul>
 *   <li>只覆盖“常用 100”，其余 1054 个内置动作的英文名保持 NULL（未知不编造）；</li>
 *   <li>{@code EXACT} 表示 {@code ExerciseGuideLibrary} 已收录同一动作名的要领；
 *       {@code REUSED} 表示复用同一动作模式的既有要领（动作模式相近，器械/角度差异需自行调整）；
 *       {@code TODO} 表示教学尚未收录且没有可靠可复用模式，必须显式暴露为待补；</li>
 *   <li>不复制教学正文，只保存指向 {@code ExerciseGuideLibrary} 的键与映射类型。</li>
 * </ul>
 */
public final class CommonExercises {

    /** 常用动作条目。guideKey 为空仅当 matchType=TODO。 */
    public record CommonExercise(String nameZh, String nameEn, List<String> aliases,
                                 String guideKey, GuideMatchType guideMatchType, String note) {

        public CommonExercise {
            if (nameZh == null || nameZh.isBlank()) {
                throw new IllegalArgumentException("常用动作名不能为空");
            }
            if (nameEn == null || nameEn.isBlank()) {
                throw new IllegalArgumentException("常用动作必须有英文名：" + nameZh);
            }
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            guideMatchType = guideMatchType == null ? GuideMatchType.TODO : guideMatchType;
            if (guideMatchType == GuideMatchType.TODO) {
                if (guideKey != null && !guideKey.isBlank()) {
                    throw new IllegalArgumentException("TODO 映射不能带 guideKey：" + nameZh);
                }
                guideKey = null;
            } else if (guideKey == null || guideKey.isBlank()) {
                throw new IllegalArgumentException("已映射教学必须有 guideKey：" + nameZh);
            }
            note = note == null || note.isBlank() ? null : note;
        }
    }

    /** 常用动作总数（产品约定 100）。 */
    public static final int EXPECTED_COUNT = 100;

    private static final List<CommonExercise> ALL = List.of(
            new CommonExercise("杠铃卧推", "Barbell Bench Press",
                    List.of("卧推", "平板卧推", "bench press"), "卧推", GuideMatchType.REUSED, null),
            new CommonExercise("哑铃卧推", "Dumbbell Bench Press",
                    List.of("平板哑铃卧推", "dumbbell bench press"), "哑铃卧推", GuideMatchType.EXACT, null),
            new CommonExercise("上斜杠铃卧推", "Incline Barbell Bench Press",
                    List.of("上斜卧推", "incline bench press"), "上斜卧推", GuideMatchType.REUSED, null),
            new CommonExercise("上斜哑铃卧推", "Incline Dumbbell Press",
                    List.of("incline dumbbell press"), "上斜卧推", GuideMatchType.REUSED, null),
            new CommonExercise("下斜杠铃卧推", "Decline Barbell Bench Press",
                    List.of("下斜卧推"), "卧推", GuideMatchType.REUSED, null),
            new CommonExercise("史密斯机卧推", "Smith Machine Bench Press",
                    List.of("史密斯卧推"), "卧推", GuideMatchType.REUSED, null),
            new CommonExercise("器械推胸", "Machine Chest Press",
                    List.of("坐姿器械推胸", "machine chest press"), "卧推", GuideMatchType.REUSED, null),
            new CommonExercise("蝴蝶机飞鸟", "Pec Deck Fly",
                    List.of("蝴蝶机夹胸", "pec deck"), null, GuideMatchType.TODO, null),
            new CommonExercise("绳索夹胸", "Cable Chest Fly",
                    List.of("绳索飞鸟", "cable fly"), null, GuideMatchType.TODO, null),
            new CommonExercise("杠铃片夹胸", "Plate Squeeze Press",
                    List.of(), null, GuideMatchType.TODO, null),
            new CommonExercise("双杠臂屈伸", "Chest Dip",
                    List.of("双杠撑", "chest dip"), "双杠臂屈伸", GuideMatchType.EXACT, null),
            new CommonExercise("双杠臂屈伸 (辅助)", "Assisted Dip",
                    List.of("辅助双杠臂屈伸", "assisted dip"), "双杠臂屈伸", GuideMatchType.REUSED, null),
            new CommonExercise("俯卧撑", "Push-Up",
                    List.of("push up"), "俯卧撑", GuideMatchType.EXACT, null),
            new CommonExercise("宽距俯卧撑", "Wide Push-Up",
                    List.of("wide push up"), "俯卧撑", GuideMatchType.REUSED, null),
            new CommonExercise("钻石俯卧撑", "Diamond Push-Up",
                    List.of("diamond push up"), "俯卧撑", GuideMatchType.REUSED, null),
            new CommonExercise("派克俯卧撑", "Pike Push-Up",
                    List.of("pike push up"), "俯卧撑", GuideMatchType.REUSED, null),
            new CommonExercise("硬拉", "Deadlift",
                    List.of("传统硬拉", "deadlift"), "硬拉", GuideMatchType.EXACT, null),
            new CommonExercise("相扑硬拉", "Sumo Deadlift",
                    List.of("sumo deadlift"), "硬拉", GuideMatchType.REUSED, null),
            new CommonExercise("罗马尼亚硬拉", "Romanian Deadlift",
                    List.of("RDL", "直腿硬拉", "romanian deadlift"), "罗马尼亚硬拉", GuideMatchType.EXACT, null),
            new CommonExercise("杠铃罗马尼亚硬拉", "Barbell Romanian Deadlift",
                    List.of("barbell RDL"), "罗马尼亚硬拉", GuideMatchType.REUSED, null),
            new CommonExercise("六角杠硬拉", "Trap Bar Deadlift",
                    List.of("hex bar deadlift"), "硬拉", GuideMatchType.REUSED, null),
            new CommonExercise("杠铃划船", "Barbell Row",
                    List.of("俯身杠铃划船", "划船", "bent over row"), "杠铃划船", GuideMatchType.EXACT, null),
            new CommonExercise("哑铃划船", "Dumbbell Row",
                    List.of("哑铃俯身划船", "dumbbell row"), "划船", GuideMatchType.REUSED, null),
            new CommonExercise("哑铃单臂划船", "One-Arm Dumbbell Row",
                    List.of("单臂哑铃划船", "one arm row"), "划船", GuideMatchType.REUSED, null),
            new CommonExercise("T杆划船", "T-Bar Row",
                    List.of("T杠划船", "t bar row"), "杠铃划船", GuideMatchType.REUSED, null),
            new CommonExercise("坐姿划船", "Seated Cable Row",
                    List.of("绳索坐姿划船", "seated row"), "坐姿划船", GuideMatchType.EXACT, null),
            new CommonExercise("宽距高位下拉", "Wide-Grip Lat Pulldown",
                    List.of("高位下拉", "lat pulldown"), "高位下拉", GuideMatchType.REUSED, null),
            new CommonExercise("引体向上", "Pull-Up",
                    List.of("正手引体向上", "pull up"), "引体向上", GuideMatchType.EXACT, null),
            new CommonExercise("反手引体向上", "Chin-Up",
                    List.of("反手引体", "chin up"), "引体向上", GuideMatchType.REUSED, null),
            new CommonExercise("窄距引体向上", "Close-Grip Pull-Up",
                    List.of("窄距引体", "close grip pull up"), "引体向上", GuideMatchType.REUSED, null),
            new CommonExercise("面拉", "Face Pull",
                    List.of("绳索面拉", "face pull"), "面拉", GuideMatchType.EXACT, null),
            new CommonExercise("山羊挺身", "Back Extension",
                    List.of("罗马椅挺身", "back extension"), null, GuideMatchType.TODO, null),
            new CommonExercise("杠铃耸肩", "Barbell Shrug",
                    List.of("barbell shrug"), null, GuideMatchType.TODO, null),
            new CommonExercise("哑铃耸肩", "Dumbbell Shrug",
                    List.of("dumbbell shrug"), null, GuideMatchType.TODO, null),
            new CommonExercise("站姿杠铃推举", "Standing Barbell Overhead Press",
                    List.of("杠铃推举", "推举", "站姿推举", "overhead press"), "推举", GuideMatchType.REUSED, null),
            new CommonExercise("坐姿杠铃推举", "Seated Barbell Shoulder Press",
                    List.of("坐姿推举"), "推举", GuideMatchType.REUSED, null),
            new CommonExercise("哑铃推肩", "Dumbbell Shoulder Press",
                    List.of("哑铃肩推", "哑铃推举", "dumbbell shoulder press"), "肩推", GuideMatchType.REUSED, null),
            new CommonExercise("阿诺德推肩", "Arnold Press",
                    List.of("阿诺德推举", "arnold press"), "肩推", GuideMatchType.REUSED, null),
            new CommonExercise("史密斯机推举", "Smith Machine Shoulder Press",
                    List.of("史密斯肩推"), "推举", GuideMatchType.REUSED, null),
            new CommonExercise("侧平举", "Lateral Raise",
                    List.of("哑铃侧平举", "lateral raise"), "侧平举", GuideMatchType.EXACT, null),
            new CommonExercise("前平举", "Front Raise",
                    List.of("front raise"), null, GuideMatchType.TODO, null),
            new CommonExercise("俯身飞鸟", "Bent-Over Reverse Fly",
                    List.of("俯身反向飞鸟", "rear delt fly"), null, GuideMatchType.TODO, null),
            new CommonExercise("蝴蝶机反向飞鸟", "Reverse Pec Deck Fly",
                    List.of("反向蝴蝶机飞鸟"), null, GuideMatchType.TODO, null),
            new CommonExercise("绳索侧平举", "Cable Lateral Raise",
                    List.of("cable lateral raise"), "侧平举", GuideMatchType.REUSED, null),
            new CommonExercise("哑铃弯举", "Dumbbell Curl",
                    List.of("二头弯举", "dumbbell curl"), "弯举", GuideMatchType.REUSED, null),
            new CommonExercise("杠铃弯举", "Barbell Curl",
                    List.of("弯举", "barbell curl"), "弯举", GuideMatchType.REUSED, null),
            new CommonExercise("锤式弯举", "Hammer Curl",
                    List.of("哑铃锤式弯举", "hammer curl"), "锤式弯举", GuideMatchType.EXACT, null),
            new CommonExercise("牧师凳弯举", "Preacher Curl",
                    List.of("牧师椅弯举", "preacher curl"), "弯举", GuideMatchType.REUSED, null),
            new CommonExercise("绳索弯举", "Cable Curl",
                    List.of("cable curl"), "弯举", GuideMatchType.REUSED, null),
            new CommonExercise("集中弯举", "Concentration Curl",
                    List.of("concentration curl"), "弯举", GuideMatchType.REUSED, null),
            new CommonExercise("直杆绳索下压", "Straight-Bar Triceps Pushdown",
                    List.of("绳索下压", "三头下压", "triceps pushdown"), "绳索下压", GuideMatchType.REUSED, null),
            new CommonExercise("绳索臂屈伸", "Cable Triceps Extension",
                    List.of("绳索三头臂屈伸"), "臂屈伸", GuideMatchType.REUSED, null),
            new CommonExercise("仰卧杠铃臂屈伸", "Lying Barbell Triceps Extension",
                    List.of("仰卧臂屈伸"), "臂屈伸", GuideMatchType.REUSED, null),
            new CommonExercise("碎颅者", "Skull Crusher",
                    List.of("碎颅", "skull crusher"), "臂屈伸", GuideMatchType.REUSED, null),
            new CommonExercise("双杠臂屈伸 (负重)", "Weighted Dip",
                    List.of("负重双杠臂屈伸", "weighted dip"), "双杠臂屈伸", GuideMatchType.REUSED, null),
            new CommonExercise("窄距卧推(靠近式)", "Close-Grip Bench Press",
                    List.of("窄距卧推", "close grip bench"), "卧推", GuideMatchType.REUSED, null),
            new CommonExercise("杠铃深蹲", "Barbell Back Squat",
                    List.of("深蹲", "颈后深蹲", "back squat"), "深蹲", GuideMatchType.REUSED, null),
            new CommonExercise("自重深蹲", "Bodyweight Squat",
                    List.of("徒手深蹲", "air squat"), "自重深蹲", GuideMatchType.EXACT, null),
            new CommonExercise("前蹲", "Front Squat",
                    List.of("杠铃前蹲", "front squat"), "深蹲", GuideMatchType.REUSED, null),
            new CommonExercise("哈克机深蹲", "Hack Squat",
                    List.of("hack squat"), "深蹲", GuideMatchType.REUSED, null),
            new CommonExercise("史密斯机深蹲", "Smith Machine Squat",
                    List.of("史密斯深蹲"), "深蹲", GuideMatchType.REUSED, null),
            new CommonExercise("哑铃酒杯深蹲", "Dumbbell Goblet Squat",
                    List.of("高脚杯深蹲", "goblet squat"), "深蹲", GuideMatchType.REUSED, null),
            new CommonExercise("哑铃保加利亚蹲", "Dumbbell Bulgarian Split Squat",
                    List.of("保加利亚分腿蹲"), "保加利亚分腿蹲", GuideMatchType.REUSED, null),
            new CommonExercise("杠铃箭步蹲", "Barbell Lunge",
                    List.of("箭步蹲", "弓步蹲", "lunge"), "弓箭步", GuideMatchType.REUSED, null),
            new CommonExercise("腿举", "Leg Press",
                    List.of("leg press"), "腿举", GuideMatchType.EXACT, null),
            new CommonExercise("坐姿腿屈伸", "Seated Leg Extension",
                    List.of("腿屈伸", "leg extension"), null, GuideMatchType.TODO, null),
            new CommonExercise("腿弯举", "Leg Curl",
                    List.of("俯卧腿弯举", "leg curl"), "腿弯举", GuideMatchType.EXACT, null),
            new CommonExercise("坐姿腿弯举", "Seated Leg Curl",
                    List.of("seated leg curl"), "腿弯举", GuideMatchType.REUSED, null),
            new CommonExercise("站姿杠铃提踵", "Standing Barbell Calf Raise",
                    List.of("站姿提踵", "提踵", "calf raise"), "提踵", GuideMatchType.REUSED, null),
            new CommonExercise("坐姿器械提踵", "Seated Machine Calf Raise",
                    List.of("坐姿提踵"), "提踵", GuideMatchType.REUSED, null),
            new CommonExercise("杠铃臀桥", "Barbell Hip Thrust",
                    List.of("杠铃臀推", "杠铃髋推"), null, GuideMatchType.TODO, null),
            new CommonExercise("椅子臀桥", "Glute Bridge",
                    List.of("臀桥", "glute bridge"), null, GuideMatchType.TODO, null),
            new CommonExercise("臀桥行进", "Glute Bridge March",
                    List.of("行进臀桥"), null, GuideMatchType.TODO, null),
            new CommonExercise("壶铃杯式深蹲", "Kettlebell Goblet Squat",
                    List.of("壶铃高脚杯深蹲"), "深蹲", GuideMatchType.REUSED, null),
            new CommonExercise("杠铃保加利亚蹲", "Barbell Bulgarian Split Squat",
                    List.of("杠铃保加利亚分腿蹲"), "保加利亚分腿蹲", GuideMatchType.REUSED, null),
            new CommonExercise("史密斯机保加利亚蹲", "Smith Machine Bulgarian Split Squat",
                    List.of("史密斯保加利亚分腿蹲"), "保加利亚分腿蹲", GuideMatchType.REUSED, null),
            new CommonExercise("俯卧哑铃腿弯举", "Dumbbell Lying Leg Curl",
                    List.of("哑铃腿弯举"), "腿弯举", GuideMatchType.REUSED, null),
            new CommonExercise("箭步走", "Walking Lunge",
                    List.of("行进箭步蹲", "walking lunge"), "弓箭步", GuideMatchType.REUSED, null),
            new CommonExercise("平板支撑", "Plank",
                    List.of("平板", "plank"), "平板支撑", GuideMatchType.EXACT, null),
            new CommonExercise("平板支撑_计时", "Timed Plank",
                    List.of("计时平板支撑", "timed plank"), "平板支撑", GuideMatchType.REUSED, null),
            new CommonExercise("卷腹", "Crunch",
                    List.of("仰卧卷腹", "crunch"), "卷腹", GuideMatchType.EXACT, null),
            new CommonExercise("反向卷腹", "Reverse Crunch",
                    List.of("reverse crunch"), "卷腹", GuideMatchType.REUSED, null),
            new CommonExercise("吊环悬垂举腿提髋", "Ring Hanging Leg Raise",
                    List.of("悬垂举腿", "hanging leg raise"), "悬垂举腿", GuideMatchType.REUSED, null),
            new CommonExercise("俄罗斯转体", "Russian Twist",
                    List.of("russian twist"), null, GuideMatchType.TODO, null),
            new CommonExercise("反向平板支撑", "Reverse Plank",
                    List.of("reverse plank"), "平板支撑", GuideMatchType.REUSED, null),
            new CommonExercise("空中单车", "Bicycle Crunch",
                    List.of("自行车卷腹", "bicycle crunch"), "卷腹", GuideMatchType.REUSED, null),
            new CommonExercise("侧平板抬腿", "Side Plank Leg Lift",
                    List.of("侧平板撑抬腿"), null, GuideMatchType.TODO, null),
            new CommonExercise("仰卧举腿收腹", "Lying Leg Raise",
                    List.of("仰卧举腿", "lying leg raise"), "悬垂举腿", GuideMatchType.REUSED, null),
            new CommonExercise("悬垂直腿上举", "Hanging Straight Leg Raise",
                    List.of("悬垂举腿", "hanging straight leg raise"), "悬垂举腿", GuideMatchType.REUSED, null),
            new CommonExercise("跑步（有氧）", "Running (Cardio)",
                    List.of("跑步", "running"), null, GuideMatchType.TODO, null),
            new CommonExercise("跑步机步行", "Treadmill Walk",
                    List.of("跑步机走路", "treadmill walk"), null, GuideMatchType.TODO, null),
            new CommonExercise("波比跳", "Burpee",
                    List.of("burpee"), "波比跳", GuideMatchType.EXACT, null),
            new CommonExercise("开合跳-Tabata", "Jumping Jack (Tabata)",
                    List.of("开合跳", "jumping jack"), "开合跳", GuideMatchType.REUSED, null),
            new CommonExercise("高抬腿跳", "High Knee Jump",
                    List.of("高抬腿", "high knees"), "高抬腿", GuideMatchType.REUSED, null),
            new CommonExercise("登山者-Tabata", "Mountain Climber (Tabata)",
                    List.of("登山者", "mountain climber"), "登山者", GuideMatchType.REUSED, null),
            new CommonExercise("跳绳", "Jump Rope",
                    List.of("skip rope"), null, GuideMatchType.TODO, null),
            new CommonExercise("壶铃土耳其起立", "Turkish Get-Up",
                    List.of("土耳其起立", "turkish get up"), null, GuideMatchType.TODO, null),
            new CommonExercise("六角杠农夫行走", "Trap Bar Farmer's Carry",
                    List.of("农夫行走", "farmer carry"), null, GuideMatchType.TODO, null),
            new CommonExercise("哑铃农夫行走", "Dumbbell Farmer's Carry",
                    List.of("农夫走"), null, GuideMatchType.TODO, null),
            new CommonExercise("绳索十字夹胸", "Cable Crossover",
                    List.of("绳索十字飞鸟", "cable crossover"), null, GuideMatchType.TODO, null)
            );

    private static final Map<String, CommonExercise> BY_NAME = byName();

    private CommonExercises() {
    }

    private static Map<String, CommonExercise> byName() {
        Map<String, CommonExercise> map = new LinkedHashMap<>();
        for (CommonExercise entry : ALL) {
            CommonExercise previous = map.put(entry.nameZh(), entry);
            if (previous != null) {
                throw new IllegalStateException("常用动作重复：" + entry.nameZh());
            }
        }
        return Map.copyOf(map);
    }

    public static List<CommonExercise> all() {
        return ALL;
    }

    public static CommonExercise byNameZh(String nameZh) {
        return nameZh == null ? null : BY_NAME.get(nameZh.trim());
    }

    public static boolean contains(String nameZh) {
        return byNameZh(nameZh) != null;
    }

    /** 教学待补的常用动作数（诚实计数，供迁移报告与测试）。 */
    public static long todoCount() {
        return ALL.stream().filter(entry -> entry.guideMatchType() == GuideMatchType.TODO).count();
    }

    /**
     * 数据自检：返回问题列表（空表示通过）。
     *
     * @param catalogNames 内置目录中的全部动作名
     * @param guideExists  给定 guideKey 是否存在于 ExerciseGuideLibrary
     */
    public static List<String> validate(Collection<String> catalogNames, Predicate<String> guideExists) {
        List<String> problems = new ArrayList<>();
        if (ALL.size() != EXPECTED_COUNT) {
            problems.add("常用动作数量应为 " + EXPECTED_COUNT + "，实际 " + ALL.size());
        }
        Set<String> names = new LinkedHashSet<>();
        for (CommonExercise entry : ALL) {
            if (!names.add(entry.nameZh())) {
                problems.add("常用动作重复：" + entry.nameZh());
            }
            if (catalogNames != null && !catalogNames.contains(entry.nameZh())) {
                problems.add("常用动作不在内置目录中：" + entry.nameZh());
            }
            if (entry.nameEn() == null || entry.nameEn().isBlank()) {
                problems.add("缺少英文名：" + entry.nameZh());
            }
            if (entry.guideMatchType() != GuideMatchType.TODO) {
                if (guideExists == null || !guideExists.test(entry.guideKey())) {
                    problems.add("教学映射键不存在于 ExerciseGuideLibrary：" + entry.nameZh()
                            + " -> " + entry.guideKey());
                }
            }
        }
        return problems;
    }
}

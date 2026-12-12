package intelligence;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * 一次可比训练会话（同动作 + 追踪类型 + 器械）：进阶引擎与特征服务的统一输入。
 *
 * <p>sourceId 用于证据引用；sessionCompleted=false 表示该会话状态不是 COMPLETED，
 * 调用方可据此排除，而不是把进行中/已放弃的训练当成有效历史。
 */
public record ComparableSession(LocalDate date, String exerciseName, TrackingType trackingType,
                                String equipment, List<SetOutcome> sets, String sourceId,
                                boolean sessionCompleted) {

    public ComparableSession {
        if (date == null) {
            throw new IllegalArgumentException("可比会话日期不能为空");
        }
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("可比会话动作名称不能为空");
        }
        trackingType = trackingType == null ? TrackingType.CUSTOM : trackingType;
        equipment = equipment == null ? "" : equipment.trim();
        sets = sets == null ? List.of() : List.copyOf(sets);
        sourceId = sourceId == null || sourceId.isBlank() ? "session:" + date : sourceId.trim();
    }

    public static ComparableSession of(LocalDate date, String exerciseName, TrackingType trackingType,
                                       String equipment, String sourceId, SetOutcome... sets) {
        return new ComparableSession(date, exerciseName, trackingType, equipment,
                sets == null ? List.of() : List.of(sets), sourceId, true);
    }

    /** 已完成工作组（非热身、次数>0）；未完成/热身组不参与进阶判断。 */
    public List<SetOutcome> workingSets() {
        return sets.stream().filter(SetOutcome::validWorkingSet).toList();
    }

    public int completedWorkingSetCount() {
        return workingSets().size();
    }

    /** 最近一次会话里是否有疼痛/失败信号（触发检查提示）。 */
    public boolean hasPainOrFailure() {
        return sets.stream().anyMatch(set -> set.pain() || set.failed());
    }

    /** 已完成工作组中的最大重量；没有返回 null（0 自重不算负重历史）。 */
    public Double topWorkingWeightKg() {
        Double top = null;
        for (SetOutcome set : workingSets()) {
            if (set.weightKg() > 0 && (top == null || set.weightKg() > top)) {
                top = set.weightKg();
            }
        }
        return top;
    }

    /** 可比档案键：追踪类型 + 器械（未知器械归一为空串）。 */
    public String profileKey() {
        return trackingType.name() + "|" + equipment.trim().toLowerCase(Locale.ROOT);
    }

    /** 是否与指定档案（追踪类型 + 器械）可比。 */
    public boolean comparableWith(TrackingType otherType, String otherEquipment) {
        if (otherType != null && otherType != trackingType) {
            return false;
        }
        String other = otherEquipment == null ? "" : otherEquipment.trim();
        if (equipment.isEmpty() || other.isEmpty()) {
            return true;
        }
        return equipment.equalsIgnoreCase(other);
    }
}

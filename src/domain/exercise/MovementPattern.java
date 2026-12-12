package domain.exercise;

/**
 * 动作模式（EX-01 启发式维度）。
 *
 * <p>用于替代动作候选排序与教学映射；无法可靠判断时为 null，不强行归类。</p>
 */
public enum MovementPattern {
    SQUAT,
    HINGE,
    LUNGE,
    HORIZONTAL_PUSH,
    VERTICAL_PUSH,
    HORIZONTAL_PULL,
    VERTICAL_PULL,
    ISOLATION,
    CORE,
    CARRY,
    CARDIO,
    MOBILITY
}

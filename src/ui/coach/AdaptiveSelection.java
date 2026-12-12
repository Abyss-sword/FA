package ui.coach;

import application.adaptive.DecisionEvent;

import java.util.List;

/**
 * 自适应面板的选择状态：刷新/语言切换后保留用户选中的决策、日程与动作。
 *
 * <p>旧面板每次刷新都会把详情清空、默认回到最近一条；这里把“选择”从渲染中分离出来，
 * 只有目标/决策列表真的消失时才回退到最新一条。</p>
 */
final class AdaptiveSelection {

    private String decisionId;
    private String workoutUuid;
    private String exerciseName;

    String decisionId() {
        return decisionId;
    }

    String workoutUuid() {
        return workoutUuid;
    }

    String exerciseName() {
        return exerciseName;
    }

    /** 选中决策；相同 id 不重置提案草稿。 */
    void selectDecision(String id) {
        String next = id == null || id.isBlank() ? null : id;
        if (next == null ? decisionId == null : next.equals(decisionId)) {
            return;
        }
        decisionId = next;
        workoutUuid = null;
        exerciseName = null;
    }

    /** 保留仍存在的选择；否则回退到列表第一条（列表按时间倒序）。 */
    void ensureDecision(List<DecisionEvent> decisions) {
        if (decisionId != null) {
            for (DecisionEvent event : decisions) {
                if (event != null && decisionId.equals(event.id())) {
                    return;
                }
            }
        }
        selectDecision(decisions == null || decisions.isEmpty() ? null : decisions.get(0).id());
    }

    void selectWorkout(String uuid) {
        String next = uuid == null || uuid.isBlank() ? null : uuid;
        if (next == null ? workoutUuid == null : next.equals(workoutUuid)) {
            return;
        }
        workoutUuid = next;
        exerciseName = null;
    }

    void selectExercise(String name) {
        exerciseName = name == null || name.isBlank() ? null : name;
    }

    void clearDraft() {
        workoutUuid = null;
        exerciseName = null;
    }
}
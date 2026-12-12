package agent.understanding;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 意图与动作实体：覆盖既有任务说法与 holdout 泛化说法。 */
class QueryUnderstandingTest {

    @Test
    @DisplayName("既有说法命中既有意图")
    void existingPhrases() {
        assertTrue(IntentClassifier.classify("最近 28 天训练了几次？").contains(Intent.TRAINING_HISTORY));
        assertTrue(IntentClassifier.classify("卧推最近 28 天做了多少工作组？").contains(Intent.ANALYSIS));
        assertTrue(IntentClassifier.classify("这 28 天胸背腿分别多少训练量？").contains(Intent.MUSCLE_VOLUME));
        assertTrue(IntentClassifier.classify("最近 14 天记录了多少天饮食？").contains(Intent.DIET));
        assertTrue(IntentClassifier.classify("查看四到六个月前的身体数据").contains(Intent.BODY));
        assertTrue(IntentClassifier.classify("未来七天训练日程是什么？").contains(Intent.SCHEDULE));
        assertTrue(IntentClassifier.classify("我的训练时间偏好是什么？").contains(Intent.MEMORY));
        assertTrue(IntentClassifier.classify("用渐进超负荷技能分析我的卧推").contains(Intent.SKILL));
        assertTrue(IntentClassifier.classify("给我卧推的待确认重量调整提案").contains(Intent.PROPOSAL));
        assertTrue(IntentClassifier.classify("查看我的个人档案目标").contains(Intent.PROFILE));
    }

    @Test
    @DisplayName("holdout 泛化说法：没有原始关键词也要命中")
    void holdoutPhrases() {
        assertTrue(IntentClassifier.classify("接下来几天的训练怎么排").contains(Intent.SCHEDULE),
                "“怎么排/接下来几天”应命中日程意图");
        assertTrue(IntentClassifier.classify("我平时习惯什么时候练").contains(Intent.MEMORY),
                "“习惯/平时/什么时候练”应命中记忆意图");
        assertTrue(IntentClassifier.classify("我上次训练是什么时候").contains(Intent.TRAINING_HISTORY));
    }

    @Test
    @DisplayName("空消息不命中任何意图")
    void blankMessage() {
        assertTrue(IntentClassifier.classify("").isEmpty());
        assertTrue(IntentClassifier.classify(null).isEmpty());
    }

    @Test
    @DisplayName("意图可以多选：规划技能同时命中技能与日程")
    void multipleIntents() {
        Set<Intent> intents = IntentClassifier.classify("用专业训练规划技能给我一份计划建议");
        assertTrue(intents.contains(Intent.SKILL));
        assertTrue(intents.contains(Intent.SCHEDULE));
    }

    @Test
    @DisplayName("动作实体只认计划内动作，最长匹配优先")
    void exerciseEntities() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        plan.addExercise(new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("上斜卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("Back Squat", MuscleGroup.LEGS, ExerciseType.WEIGHTED));

        assertEquals("Bench Press", ExerciseEntityExtractor.extract(plan, "卧推最近怎么样"));
        assertEquals("上斜卧推", ExerciseEntityExtractor.extract(plan, "上斜卧推怎么练"));
        assertEquals("Back Squat", ExerciseEntityExtractor.extract(plan, "深蹲重量"));
        assertNull(ExerciseEntityExtractor.extract(plan, "今天状态不错"));
        assertNull(ExerciseEntityExtractor.extract(null, "卧推"));
    }

    @Test
    @DisplayName("QueryUnderstanding 汇总意图/时间/动作")
    void analyzeCombinesLayers() {
        TrainingPlan plan = new TrainingPlan("组合计划");
        plan.addExercise(new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        QueryUnderstanding q = QueryUnderstanding.analyze(
                "接下来几天卧推怎么排", plan, java.time.LocalDate.of(2026, 12, 2));
        assertTrue(q.has(Intent.SCHEDULE));
        assertFalse(q.has(Intent.TRAINING_HISTORY), "“接下来几天怎么排”不是训练历史意图");
        assertEquals("Bench Press", q.exerciseName());
        assertTrue(q.timeRange().isPresent());
        assertFalse(q.timeRange().get().contains(java.time.LocalDate.of(2026, 1, 1)));
    }
}

package storage;

import model.*;
import util.LanguageManager;

/**
 * 内存训练计划存储类
 * 提供示例训练计划数据
 */
public class MemoryTrainingPlanStorage {

    /**
     * 获取示例训练计划
     * 只包含一些示例训练动作，不包含训练记录
     * 用户需要自行添加训练记录
     * 
     * @return 训练计划（包含示例动作，无训练记录）
     */
    public TrainingPlan getDemoPlan() {
        LanguageManager languageManager = LanguageManager.getInstance();
        String defaultPlanName = languageManager.getString("plan.name.default");
        TrainingPlan plan = new TrainingPlan(defaultPlanName);

        // --- 定义常用训练动作 ---
        // 负重动作
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        Exercise deadlift = new Exercise("硬拉", MuscleGroup.BACK, ExerciseType.WEIGHTED);
        Exercise overheadPress = new Exercise("推举", MuscleGroup.SHOULDERS, ExerciseType.WEIGHTED);
        Exercise row = new Exercise("划船", MuscleGroup.BACK, ExerciseType.WEIGHTED);
        Exercise bicepCurl = new Exercise("弯举", MuscleGroup.ARMS, ExerciseType.WEIGHTED);
        Exercise tricepExtension = new Exercise("臂屈伸", MuscleGroup.ARMS, ExerciseType.WEIGHTED);
        Exercise legPress = new Exercise("腿举", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        
        // 自重动作
        Exercise pullUp = new Exercise("引体向上", MuscleGroup.BACK, ExerciseType.BODYWEIGHT);
        Exercise plank = new Exercise("平板支撑", MuscleGroup.CORE, ExerciseType.BODYWEIGHT);
        Exercise pushUp = new Exercise("俯卧撑", MuscleGroup.CHEST, ExerciseType.BODYWEIGHT);
        Exercise dip = new Exercise("双杠臂屈伸", MuscleGroup.ARMS, ExerciseType.BODYWEIGHT);
        Exercise squatBodyweight = new Exercise("自重深蹲", MuscleGroup.LEGS, ExerciseType.BODYWEIGHT);

        plan.addExercise(squat);
        plan.addExercise(bench);
        plan.addExercise(deadlift);
        plan.addExercise(overheadPress);
        plan.addExercise(row);
        plan.addExercise(bicepCurl);
        plan.addExercise(tricepExtension);
        plan.addExercise(legPress);
        plan.addExercise(pullUp);
        plan.addExercise(plank);
        plan.addExercise(pushUp);
        plan.addExercise(dip);
        plan.addExercise(squatBodyweight);

        // 不添加任何训练记录，让用户自行添加
        return plan;
    }
}
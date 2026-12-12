package model;

import java.io.Serializable;

/**
 * 训练动作类
 * 表示一个具体的训练动作及其所属的肌群
 */
public class Exercise implements Serializable {
    private static final long serialVersionUID = 1L;
    private final String name;
    private final MuscleGroup muscleGroup;
    private final ExerciseType exerciseType;

    /**
     * 构造函数
     * @param name 动作名称
     * @param muscleGroup 所属肌群
     * @param exerciseType 动作类型（负重/自重）
     */
    public Exercise(String name, MuscleGroup muscleGroup, ExerciseType exerciseType) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("动作名称不能为空");
        }
        if (muscleGroup == null) {
            throw new IllegalArgumentException("肌群不能为null");
        }
        if (exerciseType == null) {
            throw new IllegalArgumentException("动作类型不能为null");
        }
        this.name = name;
        this.muscleGroup = muscleGroup;
        this.exerciseType = exerciseType;
    }

    /**
     * 获取动作类型
     */
    public ExerciseType getExerciseType() {
        return exerciseType;
    }

    /**
     * 获取动作名称
     */
    public String getName() {
        return name;
    }

    /**
     * 获取所属肌群
     */
    public MuscleGroup getMuscleGroup() {
        return muscleGroup;
    }

    /**
     * 判断是否为负重动作
     */
    public boolean isWeighted() {
        return exerciseType == ExerciseType.WEIGHTED;
    }

    /**
     * 判断是否为自重动作
     */
    public boolean isBodyweight() {
        return exerciseType == ExerciseType.BODYWEIGHT;
    }

    @Override
    public String toString() {
        return name + " (" + muscleGroup.getDescription() + ", " + exerciseType.getDescription() + ")";
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (obj == null || getClass() != obj.getClass()) return false;
        Exercise exercise = (Exercise) obj;
        return name.equals(exercise.name);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }
}
package model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 训练计划模板类
 * 用于创建预设或用户自定义的训练计划模板
 */
public class TrainingPlanTemplate implements Serializable {
    private static final long serialVersionUID = 1L;
    
    private String name;
    private String description;
    private TemplateType type;
    private List<Exercise> exercises;
    
    /**
     * 模板类型枚举
     */
    public enum TemplateType {
        PRESET,    // 预设模板
        CUSTOM     // 用户自定义模板
    }
    
    /**
     * 构造函数
     * @param name 模板名称
     * @param description 模板描述
     * @param type 模板类型
     */
    public TrainingPlanTemplate(String name, String description, TemplateType type) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("模板名称不能为空");
        }
        this.name = name;
        this.description = description != null ? description : "";
        this.type = type != null ? type : TemplateType.CUSTOM;
        this.exercises = new ArrayList<>();
    }
    
    /**
     * 添加练习到模板
     */
    public void addExercise(Exercise exercise) {
        if (exercise != null) {
            exercises.add(exercise);
        }
    }
    
    /**
     * 根据模板创建训练计划
     * @param planName 计划名称
     * @return 新的训练计划
     */
    public TrainingPlan createPlan(String planName) {
        TrainingPlan plan = new TrainingPlan(planName);
        for (Exercise exercise : exercises) {
            plan.addExercise(exercise);
        }
        return plan;
    }
    
    // Getters and Setters
    public String getName() {
        return name;
    }
    
    public void setName(String name) {
        if (name != null && !name.trim().isEmpty()) {
            this.name = name;
        }
    }
    
    public String getDescription() {
        return description;
    }
    
    public void setDescription(String description) {
        this.description = description != null ? description : "";
    }
    
    public TemplateType getType() {
        return type;
    }
    
    public void setType(TemplateType type) {
        this.type = type != null ? type : TemplateType.CUSTOM;
    }
    
    public List<Exercise> getExercises() {
        return new ArrayList<>(exercises);
    }
    
    public void setExercises(List<Exercise> exercises) {
        this.exercises = exercises != null ? new ArrayList<>(exercises) : new ArrayList<>();
    }
    
    @Override
    public String toString() {
        return name;
    }
}


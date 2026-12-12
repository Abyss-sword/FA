package service;

import util.AppLog;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingPlanTemplate;
import storage.TemplateStorage;
import util.LanguageManager;

import java.util.ArrayList;
import java.util.List;

/**
 * 模板管理器
 * 负责创建预设模板和管理用户自定义模板
 */
public class TemplateManager {
    private final TemplateStorage templateStorage;
    private final LanguageManager languageManager;
    
    public TemplateManager() {
        this.templateStorage = new TemplateStorage();
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 获取所有预设模板
     */
    public List<TrainingPlanTemplate> getPresetTemplates() {
        List<TrainingPlanTemplate> templates = new ArrayList<>();
        
        // 增肌模板
        templates.add(createMuscleGainTemplate());
        
        // 减脂模板
        templates.add(createFatLossTemplate());
        
        // 力量提升模板
        templates.add(createStrengthTemplate());
        
        // 全身训练模板
        templates.add(createFullBodyTemplate());
        
        // 上肢训练模板
        templates.add(createUpperBodyTemplate());
        
        // 下肢训练模板
        templates.add(createLowerBodyTemplate());
        
        return templates;
    }
    
    /**
     * 获取所有用户自定义模板
     */
    public List<TrainingPlanTemplate> getCustomTemplates() {
        try {
            return templateStorage.loadAllTemplates();
        } catch (Exception e) {
            AppLog.warn("加载自定义模板失败: " + e.getMessage());
            return new ArrayList<>();
        }
    }
    
    /**
     * 保存用户自定义模板
     */
    public boolean saveCustomTemplate(TrainingPlanTemplate template) {
        try {
            template.setType(TrainingPlanTemplate.TemplateType.CUSTOM);
            templateStorage.saveTemplate(template);
            return true;
        } catch (Exception e) {
            AppLog.warn("保存自定义模板失败: " + e.getMessage());
            return false;
        }
    }
    
    /**
     * 更新用户自定义模板
     */
    public boolean updateCustomTemplate(String oldTemplateName, TrainingPlanTemplate newTemplate) {
        try {
            // 如果名称改变，需要删除旧模板
            if (!oldTemplateName.equals(newTemplate.getName())) {
                templateStorage.deleteTemplate(oldTemplateName);
            }
            newTemplate.setType(TrainingPlanTemplate.TemplateType.CUSTOM);
            templateStorage.saveTemplate(newTemplate);
            return true;
        } catch (Exception e) {
            AppLog.warn("更新自定义模板失败: " + e.getMessage());
            return false;
        }
    }
    
    /**
     * 获取自定义模板（通过名称）
     */
    public TrainingPlanTemplate getCustomTemplate(String templateName) {
        try {
            return templateStorage.loadTemplate(templateName);
        } catch (Exception e) {
            AppLog.warn("加载自定义模板失败: " + e.getMessage());
            return null;
        }
    }
    
    /**
     * 删除用户自定义模板
     */
    public boolean deleteCustomTemplate(String templateName) {
        try {
            return templateStorage.deleteTemplate(templateName);
        } catch (Exception e) {
            AppLog.warn("删除自定义模板失败: " + e.getMessage());
            return false;
        }
    }
    
    /**
     * 从训练计划创建自定义模板
     */
    public TrainingPlanTemplate createTemplateFromPlan(TrainingPlan plan, String templateName, String description) {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
            templateName, 
            description, 
            TrainingPlanTemplate.TemplateType.CUSTOM
        );
        template.setExercises(plan.getExercises());
        return template;
    }
    
    // 预设模板创建方法
    
    /**
     * 创建增肌模板
     */
    private TrainingPlanTemplate createMuscleGainTemplate() {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
            languageManager.getString("template.muscle.gain.name"),
            languageManager.getString("template.muscle.gain.description"),
            TrainingPlanTemplate.TemplateType.PRESET
        );
        
        template.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("硬拉", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("杠铃划船", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("肩推", MuscleGroup.SHOULDERS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("引体向上", MuscleGroup.BACK, ExerciseType.BODYWEIGHT));
        template.addExercise(new Exercise("弯举", MuscleGroup.ARMS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("臂屈伸", MuscleGroup.ARMS, ExerciseType.WEIGHTED));
        
        return template;
    }
    
    /**
     * 创建减脂模板
     */
    private TrainingPlanTemplate createFatLossTemplate() {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
            languageManager.getString("template.fat.loss.name"),
            languageManager.getString("template.fat.loss.description"),
            TrainingPlanTemplate.TemplateType.PRESET
        );
        
        template.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("俯卧撑", MuscleGroup.CHEST, ExerciseType.BODYWEIGHT));
        template.addExercise(new Exercise("平板支撑", MuscleGroup.CORE, ExerciseType.BODYWEIGHT));
        template.addExercise(new Exercise("开合跳", MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT));
        template.addExercise(new Exercise("波比跳", MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT));
        template.addExercise(new Exercise("高抬腿", MuscleGroup.LEGS, ExerciseType.BODYWEIGHT));
        template.addExercise(new Exercise("登山者", MuscleGroup.CORE, ExerciseType.BODYWEIGHT));
        
        return template;
    }
    
    /**
     * 创建力量提升模板
     */
    private TrainingPlanTemplate createStrengthTemplate() {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
            languageManager.getString("template.strength.name"),
            languageManager.getString("template.strength.description"),
            TrainingPlanTemplate.TemplateType.PRESET
        );
        
        template.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("硬拉", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("肩推", MuscleGroup.SHOULDERS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("杠铃划船", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        
        return template;
    }
    
    /**
     * 创建全身训练模板
     */
    private TrainingPlanTemplate createFullBodyTemplate() {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
            languageManager.getString("template.full.body.name"),
            languageManager.getString("template.full.body.description"),
            TrainingPlanTemplate.TemplateType.PRESET
        );
        
        template.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("划船", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("肩推", MuscleGroup.SHOULDERS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("卷腹", MuscleGroup.CORE, ExerciseType.BODYWEIGHT));
        template.addExercise(new Exercise("平板支撑", MuscleGroup.CORE, ExerciseType.BODYWEIGHT));
        
        return template;
    }
    
    /**
     * 创建上肢训练模板
     */
    private TrainingPlanTemplate createUpperBodyTemplate() {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
            languageManager.getString("template.upper.body.name"),
            languageManager.getString("template.upper.body.description"),
            TrainingPlanTemplate.TemplateType.PRESET
        );
        
        template.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("引体向上", MuscleGroup.BACK, ExerciseType.BODYWEIGHT));
        template.addExercise(new Exercise("肩推", MuscleGroup.SHOULDERS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("杠铃划船", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("弯举", MuscleGroup.ARMS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("臂屈伸", MuscleGroup.ARMS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("侧平举", MuscleGroup.SHOULDERS, ExerciseType.WEIGHTED));
        
        return template;
    }
    
    /**
     * 创建下肢训练模板
     */
    private TrainingPlanTemplate createLowerBodyTemplate() {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
            languageManager.getString("template.lower.body.name"),
            languageManager.getString("template.lower.body.description"),
            TrainingPlanTemplate.TemplateType.PRESET
        );
        
        template.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("硬拉", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("腿举", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("腿弯举", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("提踵", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("弓箭步", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        
        return template;
    }
}


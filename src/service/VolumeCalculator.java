package service;

import model.TrainingPlan;
import model.TrainingSession;

/**
 * 训练量计算服务
 * 提供训练量和平均训练量的计算功能
 */
public class VolumeCalculator {
    
    /**
     * 计算单次训练会话的训练量
     * 训练量 = 所有记录的体积之和（每组的重量 × 次数）
     */
    public double calculateSessionVolume(TrainingSession session) {
        if (session == null || session.getRecords().isEmpty()) {
            return 0.0;
        }
        return session.getRecords().stream()
                .mapToDouble(r -> r.getVolume())
                .sum();
    }

    /**
     * 计算训练计划的平均训练量
     */
    public double calculateAverageSessionVolume(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return 0.0;
        }
        return plan.getSessions().stream()
                .mapToDouble(this::calculateSessionVolume)
                .average()
                .orElse(0.0);
    }
}
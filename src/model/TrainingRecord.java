package model;

import java.io.Serializable;

import java.util.ArrayList;
import java.util.List;

/**
 * 训练记录类
 * 表示一次具体的训练动作记录，包含多组训练数据
 * 每组可以单独设置重量和次数
 */
public class TrainingRecord implements Serializable {
    private final Exercise exercise;
    private final List<TrainingSet> sets;  // 训练组列表
    private double rpe;  // Rate of Perceived Exertion (主观疲劳度 1-10)
    private double velocity;  // 动作速度（历史字段；休息秒数请用 restSeconds）
    /** 该动作各组之间的休息秒数，0 表示未记录。 */
    private int restSeconds;
    /** 记录持久稳定 ID（schema v13）；旧数据为 null，读取时使用确定性 fallback。 */
    private String uuid;

    /**
     * 构造函数（新方式：使用训练组列表）
     * @param exercise 训练动作
     * @param sets 训练组列表，不能为空
     * @param rpe 主观疲劳度 (1-10)
     * @param velocity 动作速度
     */
    public TrainingRecord(Exercise exercise, List<TrainingSet> sets, double rpe, double velocity) {
        if (exercise == null) {
            throw new IllegalArgumentException("训练动作不能为null");
        }
        if (sets == null || sets.isEmpty()) {
            throw new IllegalArgumentException("训练组列表不能为空");
        }
        if (rpe < 0 || rpe > 10) {
            throw new IllegalArgumentException("RPE值应在0-10之间");
        }
        
        this.exercise = exercise;
        this.sets = new ArrayList<>(sets);
        this.rpe = rpe;
        this.velocity = velocity;
    }

    /**
     * 构造函数（兼容旧版本：单一重量和次数，创建多组相同数据）
     * @param exercise 训练动作
     * @param weight 重量(kg)
     * @param reps 次数
     * @param sets 组数
     * @param rpe 主观疲劳度 (1-10)
     * @param velocity 动作速度
     */
    public TrainingRecord(Exercise exercise, int weight, int reps, int sets, double rpe, double velocity) {
        this(exercise, (double) weight, reps, sets, rpe, velocity);
    }

    /** 小数重量版本（如 2.5kg 增量）。 */
    public TrainingRecord(Exercise exercise, double weight, int reps, int sets, double rpe, double velocity) {
        if (exercise == null) {
            throw new IllegalArgumentException("训练动作不能为null");
        }
        if (weight < 0) {
            throw new IllegalArgumentException("重量不能小于0");
        }
        if (reps <= 0) {
            throw new IllegalArgumentException("次数必须大于0");
        }
        if (sets <= 0) {
            throw new IllegalArgumentException("组数必须大于0");
        }
        if (rpe < 0 || rpe > 10) {
            throw new IllegalArgumentException("RPE值应在0-10之间");
        }
        
        this.exercise = exercise;
        this.sets = new ArrayList<>();
        // 创建多组相同的数据
        for (int i = 0; i < sets; i++) {
            this.sets.add(new TrainingSet(weight, reps));
        }
        this.rpe = rpe;
        this.velocity = velocity;
    }

    /** 计划编辑用：允许暂时没有组数据，避免编辑空组计划时抛异常。 */
    public static TrainingRecord forPlanning(Exercise exercise, List<TrainingSet> sets) {
        if (sets == null || sets.isEmpty()) {
            TrainingRecord record = new TrainingRecord(exercise, List.of(new TrainingSet(0, 1)), 0.0, 0.0);
            record.sets.clear();
            return record;
        }
        return new TrainingRecord(exercise, sets, 0.0, 0.0);
    }

    public String getUuid() {
        return uuid;
    }

    public void setUuid(String uuid) {
        this.uuid = uuid == null || uuid.isBlank() ? null : uuid.trim();
    }

    public Exercise getExercise() {
        return exercise;
    }

    /**
     * 获取所有训练组（返回副本以防止外部修改）
     */
    public List<TrainingSet> getSets() {
        return new ArrayList<>(sets);
    }

    /**
     * 获取组数
     * @return 训练组数量
     */
    public int getSetCount() {
        return sets.size();
    }

    /**
     * 添加一组训练
     */
    public void addSet(TrainingSet set) {
        if (set == null) {
            throw new IllegalArgumentException("训练组不能为null");
        }
        sets.add(set);
    }

    /**
     * 获取第一组的重量（用于向后兼容）
     * @deprecated 建议使用 getSets() 获取所有组的数据
     */
    @Deprecated
    public double getWeight() {
        return sets.isEmpty() ? 0 : sets.get(0).getWeight();
    }

    /**
     * 获取第一组的次数（用于向后兼容）
     * @deprecated 建议使用 getSets() 获取所有组的数据
     */
    @Deprecated
    public int getReps() {
        return sets.isEmpty() ? 0 : sets.get(0).getReps();
    }

    /**
     * 获取主观疲劳度 (RPE: Rate of Perceived Exertion)
     * 范围：1-10，数值越大表示越疲劳
     */
    public double getRpe() {
        return rpe;
    }

    public double getVelocity() {
        return velocity;
    }

    /**
     * 设置主观疲劳度
     * @param rpe RPE值 (0-10)
     */
    public void setRpe(double rpe) {
        if (rpe < 0 || rpe > 10) {
            throw new IllegalArgumentException("RPE值应在0-10之间");
        }
        this.rpe = rpe;
    }

    public void setVelocity(double velocity) {
        this.velocity = velocity;
    }

    public int getRestSeconds() {
        return restSeconds;
    }

    public void setRestSeconds(int restSeconds) {
        if (restSeconds < 0) {
            throw new IllegalArgumentException("休息时间不能小于0");
        }
        this.restSeconds = restSeconds;
    }

    /**
     * 计算该训练记录的训练量
     * 训练量 = 所有组的（重量 × 次数）之和
     */
    public double getVolume() {
        return sets.stream()
                .mapToDouble(TrainingSet::getVolume)
                .sum();
    }
}
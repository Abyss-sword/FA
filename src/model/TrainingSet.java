package model;

import java.io.Serializable;

/**
 * 训练组类
 * 表示一组训练，包含该组的重量和次数
 */
public class TrainingSet implements Serializable {
    /**
     * 固化 2.0 版本的默认 serialVersionUID：新增 clientId/state/revision/completedAt 后，
     * 回收站里旧格式的序列化数据仍可反序列化，不会被判为不兼容类。
     */
    private static final long serialVersionUID = -8970137606361857501L;

    /** 组已完成。 */
    public static final String STATE_COMPLETED = "COMPLETED";
    /** 组被跳过（用户主动跳过，不计入统计）。 */
    public static final String STATE_SKIPPED = "SKIPPED";
    /** 组已计划、尚未执行。 */
    public static final String STATE_PLANNED = "PLANNED";

    private double weight;  // 重量(kg)，支持 2.5kg 等小数增量
    private int reps;       // 次数
    private boolean warmup;
    /** 本组 RPE，未记录时为 null。 */
    private Double rpe;
    /** 本组 RIR（剩余次数），未记录时为 null。 */
    private Double rir;
    /** 本组之后的休息秒数，0 表示未记录。 */
    private int restSeconds;
    private boolean failed;
    /** 客户端生成的稳定标识（M1 幂等保存用）；旧数据为 null。 */
    private String clientId;
    /** 组持久稳定 ID（schema v8，区别于仅用于幂等的 clientId）；旧数据为 null。 */
    private String uuid;
    /** 组状态：见 STATE_* 常量；旧数据默认为 COMPLETED。 */
    private String state = STATE_COMPLETED;
    /** 乐观锁版本号，从 1 开始；旧数据按 1 处理。 */
    private int revision = 1;
    /** 完成时间（ISO-8601 文本），未完成或旧数据为 null。 */
    private String completedAt;

    /**
     * 构造函数
     * @param weight 重量(kg)，不能小于 0（0 表示自重）
     * @param reps 次数，必须大于 0
     */
    public TrainingSet(double weight, int reps) {
        if (weight < 0) {
            throw new IllegalArgumentException("重量不能小于0");
        }
        if (reps <= 0) {
            throw new IllegalArgumentException("次数必须大于0");
        }
        this.weight = weight;
        this.reps = reps;
    }

    /** 兼容旧调用：整数重量按 kg 处理。 */
    public TrainingSet(int weight, int reps) {
        this((double) weight, reps);
    }

    /**
     * 获取重量
     */
    public double getWeight() {
        return weight;
    }

    /**
     * 设置重量
     */
    public void setWeight(double weight) {
        if (weight < 0) {
            throw new IllegalArgumentException("重量不能小于0");
        }
        this.weight = weight;
    }

    /**
     * 获取次数
     */
    public int getReps() {
        return reps;
    }

    /**
     * 设置次数
     */
    public void setReps(int reps) {
        if (reps <= 0) {
            throw new IllegalArgumentException("次数必须大于0");
        }
        this.reps = reps;
    }

    /**
     * 计算该组的训练量
     * 训练量 = 重量 × 次数
     */
    public double getVolume() {
        return weight * reps;
    }

    public boolean isWarmup() {
        return warmup;
    }

    public void setWarmup(boolean warmup) {
        this.warmup = warmup;
    }

    public Double getRpe() {
        return rpe;
    }

    public void setRpe(Double rpe) {
        if (rpe != null && (rpe < 0 || rpe > 10)) {
            throw new IllegalArgumentException("RPE值应在0-10之间");
        }
        this.rpe = rpe;
    }

    public Double getRir() {
        return rir;
    }

    public void setRir(Double rir) {
        if (rir != null && (rir < 0 || rir > 10)) {
            throw new IllegalArgumentException("RIR值应在0-10之间");
        }
        this.rir = rir;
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

    public boolean isFailed() {
        return failed;
    }

    public void setFailed(boolean failed) {
        this.failed = failed;
    }

    /** 客户端稳定标识；旧数据为 null。 */
    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = normalize(clientId);
    }

    /** 组持久稳定 ID（schema v8）；uuid 是长期身份，clientId 只用于幂等。 */
    public String getUuid() {
        return uuid;
    }

    public void setUuid(String uuid) {
        this.uuid = normalize(uuid);
    }

    /** 组状态；旧数据/空值按 {@link #STATE_COMPLETED} 处理。 */
    public String getState() {
        return state == null || state.isBlank() ? STATE_COMPLETED : state;
    }

    public void setState(String state) {
        this.state = state == null || state.isBlank() ? STATE_COMPLETED : state.trim();
    }

    /** 乐观锁版本号；旧数据/非法值按 1 处理。 */
    public int getRevision() {
        return revision < 1 ? 1 : revision;
    }

    public void setRevision(int revision) {
        if (revision < 1) {
            throw new IllegalArgumentException("revision 不能小于1");
        }
        this.revision = revision;
    }

    /** 完成时间（ISO-8601 文本），可空。 */
    public String getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(String completedAt) {
        this.completedAt = normalize(completedAt);
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

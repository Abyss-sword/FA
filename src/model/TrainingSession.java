package model;

import java.io.Serializable;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 训练会话类
 * 表示某一天的训练记录集合
 */
public class TrainingSession implements Serializable {
    /**
     * 固化 2.0 版本的默认 serialVersionUID：新增 clientId/status/时间线/zoneId/revision 后，
     * 回收站里旧格式的序列化数据仍可反序列化。
     */
    private static final long serialVersionUID = -1114879048830822547L;

    /** 会话已完成；旧数据默认状态。 */
    public static final String STATUS_COMPLETED = "COMPLETED";
    /** 会话进行中。 */
    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    /** 会话已放弃（未完成就退出）。 */
    public static final String STATUS_ABANDONED = "ABANDONED";
    /** 会话已取消（明确取消，不计执行）。 */
    public static final String STATUS_CANCELLED = "CANCELLED";

    private final LocalDate date;
    private String title = "";
    private final List<TrainingRecord> records = new ArrayList<>();
    /** 客户端生成的稳定标识（M1 幂等保存用）；旧数据为 null。 */
    private String clientId;
    /** 会话持久稳定 ID（schema v8，区别于仅用于幂等的 clientId）；旧数据为 null。 */
    private String uuid;
    /** 所属档案 ID（schema v8）；旧对象为 null，存储层写入默认档案。 */
    private String profileId;
    /** 会话状态：见 STATUS_* 常量；旧数据默认为 COMPLETED。 */
    private String status = STATUS_COMPLETED;
    /** 本地开始时间（ISO-8601 文本），旧数据为 null。 */
    private String localStartedAt;
    /** 结束时间（ISO-8601 文本），旧数据为 null。 */
    private String endedAt;
    /** IANA 时区 ID（如 Asia/Shanghai），旧数据为 null。 */
    private String zoneId;
    /** 乐观锁版本号，从 1 开始；旧数据按 1 处理。 */
    private int revision = 1;
    /** 来源日程稳定 UUID（schema v19）；普通会话为 null。 */
    private String sourceWorkoutUuid;
    /** 来源日程处方 revision（schema v19）；0 表示未知/普通会话。 */
    private int sourcePrescriptionRevision = 0;
    /** 来源日程的计划日期（schema v20）；null 表示无日程或历史未知。 */
    private LocalDate sourcePlannedDate;

    /**
     * 构造函数
     * @param date 训练日期
     */
    public TrainingSession(LocalDate date) {
        this(date, "");
    }

    public TrainingSession(LocalDate date, String title) {
        if (date == null) {
            throw new IllegalArgumentException("训练日期不能为null");
        }
        this.date = date;
        this.title = title == null ? "" : title.trim();
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title == null ? "" : title.trim();
    }

    /**
     * 获取训练日期
     */
    public LocalDate getDate() {
        return date;
    }

    /**
     * 获取所有训练记录（返回副本以防止外部修改）
     */
    public List<TrainingRecord> getRecords() {
        return new ArrayList<>(records);
    }

    /**
     * 添加训练记录
     */
    public void addRecord(TrainingRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("训练记录不能为null");
        }
        records.add(record);
    }

    /**
     * 删除训练记录
     * @param record 要删除的训练记录
     * @return 如果成功删除返回true，如果记录不存在返回false
     */
    public boolean removeRecord(TrainingRecord record) {
        if (record == null) {
            return false;
        }
        return records.remove(record);
    }

    /**
     * 检查是否为空会话（没有任何训练记录）
     * @return 如果为空返回true
     */
    public boolean isEmpty() {
        return records.isEmpty();
    }

    /**
     * 判断是否为高强度训练日
     * 如果存在重量超过80kg的训练记录，则为高强度训练日
     */
    public boolean isHeavyDay() {
        return records.stream().anyMatch(r -> {
            // 检查所有组，如果有任何一组的重量超过80kg，则为高强度训练日
            return r.getSets().stream().anyMatch(set -> set.getWeight() > 80);
        });
    }

    /**
     * 计算总训练量
     * 训练量 = 所有记录的体积之和（每组的重量 × 次数）
     */
    public double getTotalVolume() {
        return records.stream()
                .mapToDouble(TrainingRecord::getVolume)
                .sum();
    }

    /**
     * 计算平均训练强度
     * 强度 = 所有记录的 (重量 × 次数) 的平均值
     * 使用每组数据的平均值
     */
    public double getAverageIntensity() {
        if (records.isEmpty()) {
            return 0.0;
        }
        double totalIntensity = 0.0;
        int count = 0;
        for (TrainingRecord record : records) {
            for (TrainingSet set : record.getSets()) {
                totalIntensity += set.getWeight() * set.getReps();
                count++;
            }
        }
        return count > 0 ? totalIntensity / count : 0.0;
    }

    /** 客户端稳定标识；旧数据为 null。 */
    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = normalize(clientId);
    }

    /** 会话持久稳定 ID（schema v8）；与 clientId 的区别：uuid 是长期身份，clientId 只用于幂等。 */
    public String getUuid() {
        return uuid;
    }

    public void setUuid(String uuid) {
        this.uuid = normalize(uuid);
    }

    /** 所属档案 ID（schema v8）；null 表示由存储层写入默认档案。 */
    public String getProfileId() {
        return profileId;
    }

    public void setProfileId(String profileId) {
        this.profileId = normalize(profileId);
    }

    /** 会话状态；旧数据/空值按 {@link #STATUS_COMPLETED} 处理。 */
    public String getStatus() {
        return status == null || status.isBlank() ? STATUS_COMPLETED : status;
    }

    public void setStatus(String status) {
        this.status = status == null || status.isBlank() ? STATUS_COMPLETED : status.trim();
    }

    /** 本地开始时间（ISO-8601 文本），可空。 */
    public String getLocalStartedAt() {
        return localStartedAt;
    }

    public void setLocalStartedAt(String localStartedAt) {
        this.localStartedAt = normalize(localStartedAt);
    }

    /** 结束时间（ISO-8601 文本），可空。 */
    public String getEndedAt() {
        return endedAt;
    }

    public void setEndedAt(String endedAt) {
        this.endedAt = normalize(endedAt);
    }

    /** IANA 时区 ID，可空。 */
    public String getZoneId() {
        return zoneId;
    }

    public void setZoneId(String zoneId) {
        this.zoneId = normalize(zoneId);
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

    /** 来源日程稳定 UUID；普通手工会话为空。 */
    public String getSourceWorkoutUuid() {
        return sourceWorkoutUuid;
    }

    public void setSourceWorkoutUuid(String sourceWorkoutUuid) {
        this.sourceWorkoutUuid = normalize(sourceWorkoutUuid);
    }

    /** 来源日程处方 revision；0 表示未知。 */
    public int getSourcePrescriptionRevision() {
        return sourcePrescriptionRevision;
    }

    public void setSourcePrescriptionRevision(int sourcePrescriptionRevision) {
        this.sourcePrescriptionRevision = Math.max(0, sourcePrescriptionRevision);
    }

    /** 来源日程的计划日期；与实际训练日期分开保存，普通会话/历史未知为 null。 */
    public LocalDate getSourcePlannedDate() {
        return sourcePlannedDate;
    }

    public void setSourcePlannedDate(LocalDate sourcePlannedDate) {
        this.sourcePlannedDate = sourcePlannedDate;
    }

    /**
     * 编辑复制：保留会话自身身份（uuid/clientId/profileId）、来源日程与处方 revision、
     * 计划日期、实际时间线、状态与乐观锁版本，只替换日期/标题/记录。
     *
     * <p>日期变更必须通过本方法生成新对象，再由存储层按原始身份原位更新；
     * 不能用「按日期找会话再合并」替代会话身份。</p>
     *
     * @param newDate    编辑后的训练日期
     * @param newTitle   编辑后的标题
     * @param newRecords 编辑后的训练记录（组级 uuid/clientId/state/revision/completedAt 由调用方保留）
     */
    public TrainingSession copyForEdit(LocalDate newDate, String newTitle, List<TrainingRecord> newRecords) {
        TrainingSession copy = new TrainingSession(newDate, newTitle);
        copy.clientId = this.clientId;
        copy.uuid = this.uuid;
        copy.profileId = this.profileId;
        copy.status = getStatus();
        copy.localStartedAt = this.localStartedAt;
        copy.endedAt = this.endedAt;
        copy.zoneId = this.zoneId;
        copy.revision = getRevision();
        copy.sourceWorkoutUuid = this.sourceWorkoutUuid;
        copy.sourcePrescriptionRevision = getSourcePrescriptionRevision();
        copy.sourcePlannedDate = this.sourcePlannedDate;
        if (newRecords != null) {
            for (TrainingRecord record : newRecords) {
                copy.addRecord(record);
            }
        }
        return copy;
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

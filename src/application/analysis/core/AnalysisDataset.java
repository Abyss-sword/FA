package application.analysis.core;

import model.BodyMeasurement;
import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 3.3-A 统一分析数据契约：只读、可追溯、带稳定 ID/版本/组状态/来源。
 *
 * <p>本对象不改变算法公式；它只决定“哪些数据可以进入专业分析”。有效工作组必须同时满足：
 * 会话完成、组完成、非热身。跳过/未完成/热身保留在明细中，但不计入有效统计。</p>
 *
 * <p>3.3 硬化（A 数据安全）：本类不再实现 {@link java.io.Serializable}，跨进程快照改由
 * {@link DatasetSnapshotCodec} 的受控 JSON 编解码承担；末尾追加计划版本、身体测量与饮食三个组件，
 * 旧的 12 参数构造器保留以兼容既有调用方（追加组件默认为空）。</p>
 */
public record AnalysisDataset(String datasetVersion, String planName, String planUuid,
                              Instant generatedAt, List<ExerciseInfo> exercises,
                              List<SessionInfo> sessions, List<RecordInfo> records,
                              List<SetInfo> sets, Counts counts,
                              LocalDate firstDate, LocalDate lastDate, int historyDays,
                              PlanInfo planInfo, List<MeasurementInfo> measurements,
                              List<DietInfo> diets) {

    /** 计划身份与最新计划版本（plan_version）；版本缺失时 versionNumber=null，不是 0。 */
    public record PlanInfo(String planUuid, String planName, String versionId, Integer versionNumber,
                           String versionCreatedAt) {
        public PlanInfo {
            planUuid = planUuid == null ? "" : planUuid.trim();
            planName = planName == null ? "" : planName;
            versionId = versionId == null ? "" : versionId.trim();
            versionCreatedAt = versionCreatedAt == null ? "" : versionCreatedAt;
        }

        public static PlanInfo empty() {
            return new PlanInfo("", "", "", null, "");
        }

        /** 是否带有可用版本；没有版本时分析必须显式降级，不能当作 v0。 */
        public boolean hasVersion() {
            return !versionId.isBlank() || (versionNumber != null && versionNumber > 0);
        }
    }

    /** 动作的稳定身份：{@code id} 为分析口径键，{@code catalogExerciseId} 为动作库稳定 ID（未知为空）。 */
    public record ExerciseInfo(String id, String name, String muscleGroup, String exerciseType,
                               String source, String catalogExerciseId) {
        public ExerciseInfo {
            id = id == null || id.isBlank() ? "exercise:" + name : id;
            name = name == null ? "" : name;
            muscleGroup = muscleGroup == null ? "UNKNOWN" : muscleGroup;
            exerciseType = exerciseType == null ? "UNKNOWN" : exerciseType;
            source = source == null ? AnalysisRules.SOURCE_LOCAL : source;
            catalogExerciseId = catalogExerciseId == null ? "" : catalogExerciseId.trim();
        }

        /** 兼容旧调用（无动作库 ID）。 */
        public ExerciseInfo(String id, String name, String muscleGroup, String exerciseType, String source) {
            this(id, name, muscleGroup, exerciseType, source, "");
        }

        /** 优先用动作库稳定 ID 分组/比较；未知时回退分析键。 */
        public String stableId() {
            return catalogExerciseId.isBlank() ? id : catalogExerciseId;
        }
    }

    public record SessionInfo(String id, String clientId, LocalDate date, String title, String status,
                              int revision, String startedAt, String endedAt, String zoneId, String source,
                              String sourceWorkoutUuid, int sourcePrescriptionRevision) {
        /** 兼容 v18 快照（无稳定来源关联）。 */
        public SessionInfo(String id, String clientId, LocalDate date, String title, String status,
                           int revision, String startedAt, String endedAt, String zoneId, String source) {
            this(id, clientId, date, title, status, revision, startedAt, endedAt, zoneId, source,
                    "", 0);
        }

        public SessionInfo {
            id = id == null || id.isBlank() ? "session:missing" : id;
            clientId = clientId == null ? "" : clientId;
            date = date == null ? LocalDate.MIN : date;
            title = title == null ? "" : title;
            status = status == null || status.isBlank() ? TrainingSession.STATUS_COMPLETED : status;
            startedAt = startedAt == null ? "" : startedAt;
            endedAt = endedAt == null ? "" : endedAt;
            zoneId = zoneId == null ? "" : zoneId;
            source = source == null ? AnalysisRules.SOURCE_LOCAL : source;
            sourceWorkoutUuid = sourceWorkoutUuid == null ? "" : sourceWorkoutUuid.trim();
            sourcePrescriptionRevision = Math.max(0, sourcePrescriptionRevision);
        }
    }

    public record RecordInfo(String id, String sessionId, String exerciseId,
                             double recordRpe, double velocity, int restSeconds) {
        public RecordInfo {
            id = id == null || id.isBlank() ? "record:missing" : id;
            sessionId = sessionId == null ? "" : sessionId;
            exerciseId = exerciseId == null ? "" : exerciseId;
        }
    }

    public record SetInfo(String id, String sessionId, String recordId, String exerciseId,
                          String exerciseName, LocalDate date, int setIndex, double weightKg, int reps,
                          boolean warmup, String state, Double rawRpe, Double effectiveRpe,
                          Double rir, int restSeconds, boolean failed, int revision,
                          String completedAt, boolean effective, double volumeKg, String source) {
        public SetInfo {
            id = id == null || id.isBlank() ? "set:missing" : id;
            sessionId = sessionId == null ? "" : sessionId;
            recordId = recordId == null ? "" : recordId;
            exerciseId = exerciseId == null ? "" : exerciseId;
            exerciseName = exerciseName == null ? "" : exerciseName;
            date = date == null ? LocalDate.MIN : date;
            warmup = warmup;
            state = state == null ? TrainingSet.STATE_PLANNED : state;
            source = source == null ? AnalysisRules.SOURCE_LOCAL : source;
        }
    }

    /** 汇总口径；跳过/未完成/热身分别计数，不混入有效组。 */
    public record Counts(int totalSets, int effectiveWorkingSets, int warmupSets, int skippedSets,
                         int pendingSets, int effectiveSessions, int distinctTrainingDays,
                         int effectiveExercises, double effectiveVolumeKg, int rpeSamples,
                         Double averageRpe) {
        public int excludedSets() {
            return totalSets - effectiveWorkingSets;
        }
    }

    /** 单条身体测量；kind 为稳定英文名（如 body_weight_kg / waist_cm），不是界面文案。 */
    public record MeasurementInfo(String id, String kind, LocalDate date, Double value, String unit) {
        public MeasurementInfo {
            kind = kind == null || kind.isBlank() ? "UNKNOWN" : kind;
            date = date == null ? LocalDate.MIN : date;
            unit = unit == null ? "" : unit;
            id = id == null || id.isBlank() ? "measure:" + kind + ":" + date : id;
        }
    }

    /** 单条饮食记录（provenance 保留来源，缺失为空串，不伪造“完整”）。 */
    public record DietInfo(String id, LocalDate date, String meal, String name, String provenance,
                           double calories, double proteinG, double carbsG, double fatG) {
        public DietInfo {
            id = id == null || id.isBlank() ? "diet:" + date + ":" + name : id;
            date = date == null ? LocalDate.MIN : date;
            meal = meal == null ? "" : meal;
            name = name == null ? "" : name;
            provenance = provenance == null ? "" : provenance;
        }
    }

    public AnalysisDataset {
        datasetVersion = datasetVersion == null || datasetVersion.isBlank() ? "unknown" : datasetVersion;
        planName = planName == null ? "" : planName;
        planUuid = planUuid == null ? "" : planUuid;
        generatedAt = generatedAt == null ? Instant.EPOCH : generatedAt;
        exercises = exercises == null ? List.of() : List.copyOf(exercises);
        sessions = sessions == null ? List.of() : List.copyOf(sessions);
        records = records == null ? List.of() : List.copyOf(records);
        sets = sets == null ? List.of() : List.copyOf(sets);
        counts = counts == null ? new Counts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null) : counts;
        historyDays = Math.max(0, historyDays);
        planInfo = planInfo == null ? PlanInfo.empty() : planInfo;
        if (planInfo.planName().isBlank() && planInfo.planUuid().isBlank()
                && (!planName.isBlank() || !planUuid.isBlank())) {
            planInfo = new PlanInfo(planUuid, planName, planInfo.versionId(),
                    planInfo.versionNumber(), planInfo.versionCreatedAt());
        }
        measurements = measurements == null ? List.of() : List.copyOf(measurements);
        diets = diets == null ? List.of() : List.copyOf(diets);
    }

    /** 兼容旧调用：无计划版本/身体测量/饮食；计划身份写入 planInfo，快照可校验身份一致。 */
    public AnalysisDataset(String datasetVersion, String planName, String planUuid, Instant generatedAt,
                           List<ExerciseInfo> exercises, List<SessionInfo> sessions,
                           List<RecordInfo> records, List<SetInfo> sets, Counts counts,
                           LocalDate firstDate, LocalDate lastDate, int historyDays) {
        this(datasetVersion, planName, planUuid, generatedAt, exercises, sessions, records, sets,
                counts, firstDate, lastDate, historyDays,
                new PlanInfo(planUuid, planName, "", null, ""), List.of(), List.of());
    }

    public boolean empty() {
        return sets.isEmpty();
    }

    /** 按日期窗裁剪并重算汇总；稳定 ID/来源/版本保持不变，计划身份保留，身体/饮食按日期裁剪。 */
    public AnalysisDataset window(LocalDate from, LocalDate to) {
        List<SetInfo> filteredSets = sets.stream()
                .filter(item -> (from == null || !item.date().isBefore(from))
                        && (to == null || !item.date().isAfter(to)))
                .toList();
        List<SessionInfo> filteredSessions = sessions.stream()
                .filter(item -> (from == null || !item.date().isBefore(from))
                        && (to == null || !item.date().isAfter(to)))
                .toList();
        Set<String> sessionIds = new LinkedHashSet<>();
        for (SetInfo set : filteredSets) {
            sessionIds.add(set.sessionId());
        }
        List<RecordInfo> filteredRecords = records.stream()
                .filter(item -> sessionIds.contains(item.sessionId()))
                .toList();
        List<MeasurementInfo> filteredMeasurements = measurements.stream()
                .filter(item -> (from == null || !item.date().isBefore(from))
                        && (to == null || !item.date().isAfter(to)))
                .toList();
        List<DietInfo> filteredDiets = diets.stream()
                .filter(item -> (from == null || !item.date().isBefore(from))
                        && (to == null || !item.date().isAfter(to)))
                .toList();
        DatasetStats stats = DatasetStats.of(filteredSets, filteredSessions);
        String windowVersion = datasetVersion + ":window:" + (from == null ? "ALL" : from)
                + ".." + (to == null ? "ALL" : to);
        return new AnalysisDataset(windowVersion, planName, planUuid, generatedAt, exercises,
                filteredSessions, filteredRecords, filteredSets, stats.counts(),
                stats.firstDate(), stats.lastDate(), stats.historyDays(), planInfo,
                filteredMeasurements, filteredDiets);
    }

    /** 只含有效组的计划副本；供既有专业服务逐步迁移，不修改原计划。 */
    public TrainingPlan effectivePlan() {
        return effectivePlan(null);
    }

    /** 只含有效组的计划副本，并复制原计划的身体测量（进度/身体服务需要）。饮食不进入 TrainingPlan。 */
    public TrainingPlan effectivePlan(TrainingPlan source) {
        TrainingPlan effective = new TrainingPlan(planName);
        effective.setUuid(planUuid);
        Map<String, Exercise> exerciseByInfo = new LinkedHashMap<>();
        for (ExerciseInfo info : exercises) {
            Exercise exercise = new Exercise(info.name(), muscleGroup(info.muscleGroup()),
                    exerciseType(info.exerciseType()));
            effective.addExercise(exercise);
            exerciseByInfo.put(info.id(), exercise);
        }
        Map<String, RecordInfo> recordById = records.stream()
                .collect(java.util.stream.Collectors.toMap(RecordInfo::id, item -> item, (a, b) -> a,
                        LinkedHashMap::new));
        Map<String, List<SetInfo>> setsByRecord = new LinkedHashMap<>();
        for (SetInfo set : sets) {
            if (set.effective()) {
                setsByRecord.computeIfAbsent(set.recordId(), key -> new ArrayList<>()).add(set);
            }
        }
        for (SessionInfo sessionInfo : sessions) {
            TrainingSession session = new TrainingSession(sessionInfo.date(), sessionInfo.title());
            session.setUuid(sessionInfo.id().startsWith("session:") ? null : sessionInfo.id());
            session.setClientId(sessionInfo.clientId());
            session.setStatus(TrainingSession.STATUS_COMPLETED);
            session.setRevision(sessionInfo.revision());
            session.setLocalStartedAt(sessionInfo.startedAt());
            session.setEndedAt(sessionInfo.endedAt());
            session.setZoneId(sessionInfo.zoneId());
            for (Map.Entry<String, List<SetInfo>> entry : setsByRecord.entrySet()) {
                RecordInfo recordInfo = recordById.get(entry.getKey());
                if (recordInfo == null || !recordInfo.sessionId().equals(sessionInfo.id())) {
                    continue;
                }
                SetInfo first = entry.getValue().get(0);
                Exercise exercise = exerciseByInfo.get(first.exerciseId());
                if (exercise == null) {
                    continue;
                }
                List<TrainingSet> values = new ArrayList<>();
                for (SetInfo info : entry.getValue()) {
                    if (info.sessionId().equals(sessionInfo.id())) {
                        values.add(toTrainingSet(info));
                    }
                }
                if (!values.isEmpty()) {
                    double recordRpe = recordInfo.recordRpe();
                    session.addRecord(new TrainingRecord(exercise, values, recordRpe, recordInfo.velocity()));
                }
            }
            if (!session.isEmpty()) {
                effective.addSession(session);
            }
        }
        if (source != null) {
            for (BodyMeasurement measurement : source.getBodyDataManager().getAllMeasurements()) {
                effective.getBodyDataManager().addMeasurement(measurement);
            }
        }
        return effective;
    }

    private static TrainingSet toTrainingSet(SetInfo info) {
        TrainingSet set = new TrainingSet(info.weightKg(), info.reps());
        set.setState(TrainingSet.STATE_COMPLETED);
        set.setUuid(info.id());
        set.setRpe(info.rawRpe());
        set.setRir(info.rir());
        set.setRestSeconds(info.restSeconds());
        set.setFailed(info.failed());
        set.setRevision(info.revision());
        set.setCompletedAt(info.completedAt());
        return set;
    }

    private static model.MuscleGroup muscleGroup(String value) {
        try {
            return model.MuscleGroup.valueOf(value);
        } catch (RuntimeException e) {
            return model.MuscleGroup.FULL_BODY;
        }
    }

    private static model.ExerciseType exerciseType(String value) {
        try {
            return model.ExerciseType.valueOf(value);
        } catch (RuntimeException e) {
            return model.ExerciseType.WEIGHTED;
        }
    }
}

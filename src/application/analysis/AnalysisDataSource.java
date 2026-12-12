package application.analysis;

import intelligence.ExerciseMetaPort;
import model.BodyMeasurement;
import model.TrainingPlan;

import java.time.LocalDate;
import java.util.List;

/**
 * 分析数据源（只读端口）：把数据库查询从视图计算中隔离，便于测试替换与后台聚合。
 *
 * <p>实现约定：</p>
 * <ul>
 *   <li>只读，不写任何表；不抛 UI 依赖；</li>
 *   <li>{@link #loadTrainingPlan(String)} 返回含全部会话/记录/组的计划（按 DB 当前状态），
 *       分析服务据此保证“删改记录后结果变化”；</li>
 *   <li>{@link #fingerprint(String, String)} 每次查询前调用，轻量聚合；</li>
 *   <li>未知/缺失一律返回空列表或 null，不伪造数据。</li>
 * </ul>
 */
public interface AnalysisDataSource {

    /** 动作元数据端口（EX-01 多对多肌群/追踪类型）；用于复用 M2 MetricService 口径。 */
    ExerciseMetaPort exerciseMetaPort();

    /** 按计划名加载训练计划（含全部训练会话/记录/组）；计划不存在时返回空计划（不抛异常）。 */
    TrainingPlan loadTrainingPlan(String planName);

    /** 全部身体测量记录（按日期降序或升序均可，分析层会排序）。 */
    List<BodyMeasurement> loadBodyMeasurements();

    /** 计划日程（v8 planned_workout，含处方快照与旧动作表）；planName 为空时返回全部。 */
    List<PlannedWorkoutRecord> loadPlannedWorkouts(String planName);

    /** 计划版本元数据（不含快照正文）；planUuid 为空返回空列表。 */
    List<PlanVersionRecord> loadPlanVersions(String planUuid);

    /** 训练周期；planUuid 为空返回空列表。 */
    List<CycleRecord> loadCycles(String planUuid);

    /** 全部建议记录（按创建时间升序/降序均可，分析层会解析时间）。 */
    List<RecommendationRecord> loadRecommendations();

    /** 全部动作提案记录。 */
    List<ProposalRecord> loadProposals();

    /** 相关表的数据指纹（缓存失效依据）；planName/planUuid 可空（空表示不限定计划）。 */
    AnalysisFingerprint fingerprint(String planName, String planUuid);

    /** 计划日程记录（planned_workout 行 + 旧动作表镜像）。 */
    record PlannedWorkoutRecord(String uuid, String planName, LocalDate date, String name, String focus,
                                String planVersionId, String prescriptionJson, String state, int revision,
                                List<PlannedExerciseRecord> legacyExercises) {
        public PlannedWorkoutRecord {
            if (date == null) {
                throw new IllegalArgumentException("计划日程日期不能为空");
            }
            planName = planName == null ? "" : planName;
            name = name == null ? "" : name;
            focus = focus == null ? "" : focus;
            planVersionId = planVersionId == null || planVersionId.isBlank() ? null : planVersionId.trim();
            prescriptionJson = prescriptionJson == null || prescriptionJson.isBlank()
                    ? null : prescriptionJson.trim();
            state = state == null || state.isBlank() ? "PLANNED" : state.trim();
            legacyExercises = legacyExercises == null ? List.of() : List.copyOf(legacyExercises);
            uuid = uuid == null ? "" : uuid;
        }

        /** 是否有可解析的日程处方快照。 */
        public boolean hasPrescription() {
            return prescriptionJson != null;
        }
    }

    /** 旧 planned_workout_exercise 行镜像。 */
    record PlannedExerciseRecord(String name, int sets, int reps, Double weight) {
        public PlannedExerciseRecord {
            name = name == null ? "" : name;
            sets = Math.max(0, sets);
            reps = Math.max(0, reps);
        }
    }

    /** 计划版本元数据。 */
    record PlanVersionRecord(String id, int version, String createdAt, String reason, boolean published) {
        public PlanVersionRecord {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("计划版本 id 不能为空");
            }
            createdAt = createdAt == null ? "" : createdAt;
            reason = reason == null ? "" : reason;
        }
    }

    /** 训练周期记录。 */
    record CycleRecord(String id, String name, int weeks, LocalDate startDate, String status) {
        public CycleRecord {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("周期 id 不能为空");
            }
            name = name == null ? "" : name;
            weeks = Math.max(0, weeks);
            status = status == null ? "" : status;
        }
    }

    /** 建议记录（recommendation 表）。 */
    record RecommendationRecord(String id, String type, String decision, String status, String confidence,
                                String algorithmVersion, String createdAt, String proposalId) {
        public RecommendationRecord {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("建议 id 不能为空");
            }
            type = type == null ? "" : type;
            decision = decision == null ? "" : decision;
            status = status == null ? "" : status;
            confidence = confidence == null ? "" : confidence;
            algorithmVersion = algorithmVersion == null ? "" : algorithmVersion;
            createdAt = createdAt == null ? "" : createdAt;
            proposalId = proposalId == null || proposalId.isBlank() ? null : proposalId.trim();
        }
    }

    /** 动作提案记录（action_proposal 表）。 */
    record ProposalRecord(String id, String kind, String state, String createdAt, String appliedEntity,
                          String appliedEntityId) {
        public ProposalRecord {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("提案 id 不能为空");
            }
            kind = kind == null ? "" : kind;
            state = state == null ? "" : state;
            createdAt = createdAt == null ? "" : createdAt;
            appliedEntity = appliedEntity == null ? "" : appliedEntity;
            appliedEntityId = appliedEntityId == null ? "" : appliedEntityId;
        }
    }
}

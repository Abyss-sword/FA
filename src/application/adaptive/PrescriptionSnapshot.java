package application.adaptive;

import storage.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Optional;

/**
 * 提案应用时固化的处方快照；后续日程修改不得改变本次干预的评价标准。
 */
public record PrescriptionSnapshot(String id, String decisionId, String proposalId,
                                   String workoutUuid, String workoutDate, long workoutRevision,
                                   String exerciseName, String exerciseId, double targetWeightKg,
                                   int plannedSets, int repsMin, int repsMax, String createdAt,
                                   String payloadJson) {

    public PrescriptionSnapshot {
        id = id == null ? "" : id;
        decisionId = decisionId == null ? "" : decisionId;
        proposalId = proposalId == null ? "" : proposalId;
        workoutUuid = workoutUuid == null ? "" : workoutUuid;
        workoutDate = workoutDate == null ? "" : workoutDate;
        exerciseName = exerciseName == null ? "" : exerciseName;
        exerciseId = exerciseId == null ? "" : exerciseId;
        createdAt = createdAt == null ? "" : createdAt;
        payloadJson = payloadJson == null ? "" : payloadJson;
        plannedSets = Math.max(0, plannedSets);
        repsMin = Math.max(0, repsMin);
        repsMax = Math.max(repsMin, repsMax);
    }

    private static String normalizeDateText(String text) {
        if (text == null || text.isBlank()) return "";
        String value = text.trim();
        try {
            if (value.matches("\\d{9,13}")) {
                long number = Long.parseLong(value);
                java.time.Instant instant = value.length() >= 13
                        ? java.time.Instant.ofEpochMilli(number)
                        : java.time.Instant.ofEpochSecond(number);
                return instant.atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString();
            }
            return java.time.LocalDate.parse(value.substring(0, Math.min(10, value.length()))).toString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    public static final class Store {
        private Store() {
        }

        /**
         * 与 ProposalService.apply 同一事务固化；缺少有效组数/次数直接抛错，让应用事务回滚。
         * 绝不默认 1 组 1 次。
         */
        public static PrescriptionSnapshot freeze(Connection connection, String decisionId,
                                                  String proposalId, String workoutUuid,
                                                  String exerciseName, double targetWeight,
                                                  long appliedRevision) {
            if (connection == null || decisionId == null || decisionId.isBlank()
                    || workoutUuid == null || workoutUuid.isBlank()) {
                return null;
            }
            try {
                java.util.Optional<PrescriptionSnapshot> existing = find(connection, decisionId);
                if (existing.isPresent()) return existing.get();
            } catch (Exception e) {
                throw new IllegalStateException("读取已有处方快照失败", e);
            }
            try {
                String workoutDate = "";
                String prescriptionJson = "";
                long dbRevision = appliedRevision;
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT CAST(workout_date AS TEXT) AS workout_date_text,"
                                + " prescription_json, revision FROM planned_workout WHERE uuid=?")) {
                    ps.setString(1, workoutUuid);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new IllegalStateException("应用后的日程不存在，无法固化处方快照");
                        }
                        workoutDate = normalizeDateText(rs.getString("workout_date_text"));
                        prescriptionJson = rs.getString("prescription_json");
                        dbRevision = rs.getLong("revision");
                    }
                }
                int sets = 0;
                int repsMin = 0;
                int repsMax = 0;
                if (prescriptionJson != null && !prescriptionJson.isBlank()) {
                    application.planning.PlanSnapshotCodec.WorkoutPrescription workout =
                            application.planning.PlanSnapshotCodec.decodeWorkout(prescriptionJson);
                    for (application.planning.PlanSnapshotCodec.ExercisePrescription exercise
                            : workout.exercises()) {
                        if (!exerciseName.equalsIgnoreCase(exercise.name())) continue;
                        for (application.planning.PlanSnapshotCodec.SetPrescription set
                                : exercise.plannedSets()) {
                            if (set.reps() == null || set.reps() <= 0) continue;
                            sets++;
                            repsMin = repsMin == 0 ? set.reps() : Math.min(repsMin, set.reps());
                            repsMax = Math.max(repsMax, set.reps());
                        }
                        break;
                    }
                }
                if (sets == 0) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "SELECT e.sets, e.reps FROM planned_workout_exercise e"
                                    + " JOIN planned_workout w ON w.id=e.workout_id"
                                    + " WHERE w.uuid=? AND e.name=?")) {
                        ps.setString(1, workoutUuid);
                        ps.setString(2, exerciseName);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                int reps = rs.getInt("reps");
                                if (reps <= 0) continue;
                                sets += Math.max(1, rs.getInt("sets"));
                                repsMin = repsMin == 0 ? reps : Math.min(repsMin, reps);
                                repsMax = Math.max(repsMax, reps);
                            }
                        }
                    }
                }
                if (sets <= 0 || repsMin <= 0 || repsMax <= 0) {
                    throw new IllegalStateException("处方缺少有效组数/次数，拒绝生成执行目标");
                }
                String exerciseId = exerciseId(connection, exerciseName);
                if (exerciseId.isBlank()) {
                    exerciseId = storage.ExerciseIdLookup.resolveOrCreate(connection,
                            new model.Exercise(exerciseName, model.MuscleGroup.OTHERS,
                                    model.ExerciseType.BODYWEIGHT));
                }
                String id = "prescription:" + java.util.UUID.randomUUID();
                String createdAt = Instant.now().toString();
                String payloadJson = "";
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT payload_json FROM action_proposal WHERE id=?")) {
                    ps.setString(1, proposalId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) payloadJson = rs.getString(1);
                    }
                }
                PrescriptionSnapshot snapshot = new PrescriptionSnapshot(id, decisionId, proposalId,
                        workoutUuid, workoutDate, dbRevision, exerciseName, exerciseId,
                        targetWeight, sets, repsMin, repsMax, createdAt, payloadJson);
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT OR IGNORE INTO adaptive_prescription_snapshot"
                                + "(id, decision_id, proposal_id, workout_uuid, workout_date,"
                                + " workout_revision, exercise_name, exercise_id, target_weight_kg,"
                                + " planned_sets, target_reps_min, target_reps_max, created_at, payload_json)"
                                + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                    ps.setString(1, snapshot.id());
                    ps.setString(2, snapshot.decisionId());
                    ps.setString(3, snapshot.proposalId());
                    ps.setString(4, snapshot.workoutUuid());
                    ps.setString(5, snapshot.workoutDate());
                    ps.setLong(6, snapshot.workoutRevision());
                    ps.setString(7, snapshot.exerciseName());
                    ps.setString(8, snapshot.exerciseId());
                    ps.setDouble(9, snapshot.targetWeightKg());
                    ps.setInt(10, snapshot.plannedSets());
                    ps.setInt(11, snapshot.repsMin());
                    ps.setInt(12, snapshot.repsMax());
                    ps.setString(13, snapshot.createdAt());
                    ps.setString(14, snapshot.payloadJson());
                    ps.executeUpdate();
                }
                return find(connection, decisionId).orElseThrow(
                        () -> new IllegalStateException("处方快照写入后不可回读"));
            } catch (IllegalStateException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("冻结处方快照失败", e);
            }
        }

        public static Optional<PrescriptionSnapshot> find(String decisionId) {
            if (decisionId == null || decisionId.isBlank()) return Optional.empty();
            try (Connection connection = Database.getConnection()) {
                return find(connection, decisionId);
            } catch (Exception e) {
                return Optional.empty();
            }
        }

        private static Optional<PrescriptionSnapshot> find(Connection connection, String decisionId)
                throws Exception {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT * FROM adaptive_prescription_snapshot WHERE decision_id=? LIMIT 1")) {
                ps.setString(1, decisionId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    return Optional.of(new PrescriptionSnapshot(rs.getString("id"),
                            rs.getString("decision_id"), rs.getString("proposal_id"),
                            rs.getString("workout_uuid"), rs.getString("workout_date"),
                            rs.getLong("workout_revision"), rs.getString("exercise_name"),
                            rs.getString("exercise_id"), rs.getDouble("target_weight_kg"),
                            rs.getInt("planned_sets"), rs.getInt("target_reps_min"),
                            rs.getInt("target_reps_max"), rs.getString("created_at"),
                            rs.getString("payload_json")));
                }
            }
        }

        private static String exerciseId(Connection connection, String exerciseName)
                throws Exception {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT exercise_id FROM exercise WHERE name_zh=? OR name_en=? LIMIT 1")) {
                ps.setString(1, exerciseName);
                ps.setString(2, exerciseName);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() && rs.getString(1) != null ? rs.getString(1) : "";
                }
            } catch (Exception ignored) {
                return "";
            }
        }
    }
}

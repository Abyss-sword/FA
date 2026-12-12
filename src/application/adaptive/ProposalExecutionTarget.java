package application.adaptive;

import storage.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 干预执行目标只能来自提案应用时固化的处方快照；后续日程修改不得改变评价标准。
 */
public final class ProposalExecutionTarget {

    public record Target(String snapshotId, String proposalId, String workoutUuid,
                         String planName, String workoutName, LocalDate scheduledDate,
                         long appliedRevision, String exerciseName, String exerciseId,
                         double targetWeightKg, int plannedSets, int repsMin, int repsMax,
                         Instant appliedAt, boolean workoutExists, LocalDate currentScheduledDate) {
        public Target {
            snapshotId = snapshotId == null ? "" : snapshotId;
            proposalId = proposalId == null ? "" : proposalId;
            workoutUuid = workoutUuid == null ? "" : workoutUuid;
            planName = planName == null ? "" : planName;
            workoutName = workoutName == null ? "" : workoutName;
            exerciseName = exerciseName == null ? "" : exerciseName;
            exerciseId = exerciseId == null ? "" : exerciseId;
            repsMin = Math.max(0, repsMin);
            repsMax = Math.max(repsMin, repsMax);
        }

        public boolean complete() {
            return !snapshotId.isBlank() && !workoutUuid.isBlank() && scheduledDate != null
                    && !exerciseName.isBlank() && targetWeightKg > 0 && plannedSets > 0
                    && appliedAt != null;
        }
    }

    private ProposalExecutionTarget() {
    }

    public static Target resolve(String decisionId) {
        if (decisionId == null || decisionId.isBlank()) return null;
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT s.*, CAST(s.workout_date AS TEXT) AS workout_date_text,"
                             + " w.plan_name, w.name AS workout_name,"
                             + " CAST(w.workout_date AS TEXT) AS current_workout_date_text,"
                             + " w.uuid AS current_uuid,"
                             + " CAST(p.resolved_at AS TEXT) AS resolved_at_text,"
                             + " CAST(p.created_at AS TEXT) AS created_at_text"
                             + " FROM adaptive_prescription_snapshot s"
                             + " LEFT JOIN planned_workout w ON w.uuid=s.workout_uuid"
                             + " LEFT JOIN action_proposal p ON p.id=s.proposal_id"
                             + " WHERE s.decision_id=? LIMIT 1")) {
            ps.setString(1, decisionId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                String dateText = rs.getString("workout_date_text");
                LocalDate date = dateText == null || dateText.isBlank()
                        ? null : LocalDate.parse(dateText.substring(0, 10));
                String applied = rs.getString("resolved_at_text");
                if (applied == null || applied.isBlank()) applied = rs.getString("created_at_text");
                return new Target(rs.getString("id"), rs.getString("proposal_id"),
                        rs.getString("workout_uuid"), rs.getString("plan_name"),
                        rs.getString("workout_name"),
                        date,
                        rs.getLong("workout_revision"), rs.getString("exercise_name"),
                        rs.getString("exercise_id"), rs.getDouble("target_weight_kg"),
                        rs.getInt("planned_sets"), rs.getInt("target_reps_min"),
                        rs.getInt("target_reps_max"), parseInstant(applied),
                        rs.getString("current_uuid") != null,
                        parseDate(rs.getString("current_workout_date_text")));
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) return null;
        String value = text.trim();
        try {
            if (value.matches("\\d{9,13}")) {
                long number = Long.parseLong(value);
                java.time.Instant instant = value.length() >= 13
                        ? java.time.Instant.ofEpochMilli(number)
                        : java.time.Instant.ofEpochSecond(number);
                return instant.atZone(java.time.ZoneId.systemDefault()).toLocalDate();
            }
            return LocalDate.parse(value.substring(0, Math.min(10, value.length())));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Instant parseInstant(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            return Instant.parse(text.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }
}

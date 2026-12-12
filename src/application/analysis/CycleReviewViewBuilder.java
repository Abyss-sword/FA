package application.analysis;

import application.planning.PlanSnapshotCodec;
import intelligence.DataCompleteness;
import model.MuscleGroup;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CYCLE_REVIEW 视图（周期复盘）：计划快照 vs 实际、进阶决策与用户采纳结果。
 *
 * <p>诚实性规则：</p>
 * <ul>
 *   <li>计划组来自日程处方快照（planned_workout.prescription_json）；旧数据退回
 *       planned_workout_exercise；两者都没有时标记“计划组未知”，绝不按 0 处理；</li>
 *   <li>完成组只来自真实完成记录；没有会话记录时标记“未记录”，不推断为跳过；</li>
 *   <li>“改期”在 v9 没有历史表：状态 CANCELED 只能说明“已取消或改期”，不能区分；</li>
 *   <li>未采纳建议（忽略/过期/待处理）不归因为失败，也不推断建议无效；</li>
 *   <li>实际会话只按日期匹配计划日程（training_session 无 planned_workout 外键），同日多会话合并；</li>
 *   <li>缺计划快照/版本/历史时显式告警，不补造计划。</li>
 * </ul>
 */
final class CycleReviewViewBuilder {

    private CycleReviewViewBuilder() {
    }

    static AnalysisSupport.ViewBuildResult build(AnalysisContext ctx) {
        List<AnalysisDataSource.PlannedWorkoutRecord> planned = ctx.plannedInWindow();
        List<TrainingSession> sessions = ctx.sessionsInWindow();
        if (ctx.filter().hasMuscleGroup()) {
            ctx.warn("CYCLE_REVIEW 不支持肌群过滤（计划/实际组按动作统计），已忽略：" + ctx.filter().muscleGroup().getDescription());
        }
        if (planned.isEmpty()) {
            if (sessions.isEmpty()) {
                ctx.warn("窗口内没有计划日程快照（planned_workout），也没有完成训练：无法复盘（不生成虚构计划）。");
            } else {
                ctx.warn("窗口内没有计划日程快照（planned_workout）：无法做计划 vs 实际复盘；历史会话仍可在力量/负荷视图查看。");
            }
        }
        if (ctx.planVersions().isEmpty()) {
            if (ctx.planUuid() == null || ctx.planUuid().isBlank()) {
                ctx.warn("当前计划没有稳定 uuid（旧数据）：计划版本/周期无法关联，复盘只按日期对照。");
            } else {
                ctx.warn("该计划没有 plan_version 快照：计划版本信息缺失，版本过滤不可用。");
            }
        }
        List<AnalysisSeries> series = new ArrayList<>();
        List<AnalysisPoint> plannedPoints = new ArrayList<>();
        List<AnalysisPoint> completedPoints = new ArrayList<>();
        List<AnalysisPoint> skippedPoints = new ArrayList<>();
        List<AnalysisPoint> ratioPoints = new ArrayList<>();
        List<AnalysisSection.Row> dayRows = new ArrayList<>();
        int unknownPlanDays = 0;
        for (AnalysisDataSource.PlannedWorkoutRecord record : planned) {
            PlannedDay day = plannedDay(ctx, record);
            if (day.plannedSets == null) {
                unknownPlanDays++;
            }
            ActualDay actual = actualDay(ctx, record.date());
            List<String> sources = new ArrayList<>();
            sources.add(plannedSource(record));
            sources.addAll(actual.sessionSources);
            if (day.plannedSets != null) {
                plannedPoints.add(AnalysisPoint.aggregate(record.date(), day.plannedSets, "sets",
                        day.plannedSets, Math.max(1, day.plannedExercises),
                        List.of(plannedSource(record))));
            }
            if (actual.recorded) {
                completedPoints.add(AnalysisPoint.aggregate(record.date(), actual.completedSets, "sets",
                        actual.completedSets, Math.max(1, actual.completedSets), sources));
            }
            Integer skipped = skippedSets(record, day, actual);
            // 只输出确有跳过的日期；0 跳过不生成点，避免把“没跳过”画成记录。
            if (skipped != null && skipped > 0) {
                skippedPoints.add(AnalysisPoint.aggregate(record.date(), skipped, "sets", skipped,
                        Math.max(1, skipped), sources));
            }
            if (actual.recorded && day.plannedSets != null && day.plannedSets > 0) {
                double ratio = AnalysisSupport.round2((double) actual.completedSets / day.plannedSets);
                ratioPoints.add(AnalysisPoint.aggregate(record.date(), ratio, "ratio", ratio, 1, sources));
            }
            dayRows.add(dayRow(ctx, record, day, actual));
        }
        series.add(cycleSeries("cycle.planned_sets", "计划组", "sets", plannedPoints, ctx,
                "计划组来自日程处方快照；缺快照/旧动作表时标记未知，不按 0 处理。"));
        series.add(cycleSeries("cycle.completed_sets", "完成组", "sets", completedPoints, ctx,
                "只统计真实完成记录；没有会话记录时该日不生成完成点（未记录不等于 0 组）。"));
        series.add(cycleSeries("cycle.skipped_sets", "跳过/未完成组", "sets", skippedPoints, ctx,
                "跳过组 = 明确 SKIPPED 的计划组，或计划组-完成组的正差；无记录时未知，不推断为跳过。"));
        series.add(cycleSeries("cycle.completion_ratio", "完成率", "ratio", ratioPoints, ctx,
                "完成率 = 当日完成组 / 计划组；仅在有完成记录且计划组已知时计算。"));
        if (unknownPlanDays > 0) {
            ctx.warn("有 " + unknownPlanDays + " 条日程缺少处方快照与旧动作表：计划组标记为未知，不按 0 处理。");
        }
        List<AnalysisSection> sections = new ArrayList<>();
        sections.add(summarySection(ctx, planned, sessions, unknownPlanDays));
        if (!dayRows.isEmpty()) {
            sections.add(new AnalysisSection("cycle.rows", "计划 vs 实际",
                    "实际会话按日期匹配日程；同日多会话合并；改期/取消无法从 v9 状态区分。",
                    dayRows, DataCompleteness.FULL));
        }
        sections.add(planVersionSection(ctx));
        sections.add(cycleSection(ctx));
        sections.add(progressionSection(ctx));
        sections.add(methodSection(ctx));
        int workingSets = AnalysisSupport.countWorkingSets(sessions);
        AnalysisSourceCoverage coverage = new AnalysisSourceCoverage(0, sessions.size(), workingSets,
                planned.size(), ctx.planVersions().size(), ctx.cycles().size(),
                ctx.recommendationsInWindow().size(), ctx.proposals().size());
        return new AnalysisSupport.ViewBuildResult(series, sections, coverage);
    }

    // ------------------------------------------------------------------
    // 计划/实际日
    // ------------------------------------------------------------------

    /** 单日计划：plannedSets 为 null 表示未知（不要当 0）。 */
    private record PlannedDay(Integer plannedSets, int plannedExercises, int warmupSets, String sourceNote) {
    }

    /** 单日实际：recorded=false 表示没有完成记录（未知，不是 0）。 */
    private record ActualDay(boolean recorded, int completedSets, int recordedSessions,
                             List<String> sessionSources, List<String> exerciseSummary) {
    }

    private static PlannedDay plannedDay(AnalysisContext ctx, AnalysisDataSource.PlannedWorkoutRecord record) {
        if (record.prescriptionJson() != null) {
            try {
                PlanSnapshotCodec.WorkoutPrescription prescription = PlanSnapshotCodec.decodeWorkout(record.prescriptionJson());
                int workingSets = 0;
                int warmupSets = 0;
                int exercises = 0;
                for (PlanSnapshotCodec.ExercisePrescription exercise : prescription.exercises()) {
                    if (!ctx.filter().matchesExercise(exercise.name())) {
                        continue;
                    }
                    boolean counted = false;
                    for (PlanSnapshotCodec.SetPrescription set : exercise.plannedSets()) {
                        if (Boolean.TRUE.equals(set.warmup())) {
                            warmupSets++;
                            continue;
                        }
                        workingSets++;
                        counted = true;
                    }
                    if (counted) {
                        exercises++;
                    }
                }
                return new PlannedDay(workingSets, exercises, warmupSets, "处方快照");
            } catch (RuntimeException e) {
                ctx.warn("日程 " + record.date() + " 的处方快照无法解析：退回旧动作表或标记未知（" + e.getMessage() + "）。");
            }
        }
        int workingSets = 0;
        int exercises = 0;
        for (AnalysisDataSource.PlannedExerciseRecord exercise : record.legacyExercises()) {
            if (!ctx.filter().matchesExercise(exercise.name())) {
                continue;
            }
            workingSets += exercise.sets();
            exercises++;
        }
        if (workingSets == 0 && exercises == 0) {
            return new PlannedDay(null, 0, 0, "未知（无处方快照/旧动作表）");
        }
        return new PlannedDay(workingSets, exercises, 0, "旧动作表");
    }

    private static String plannedSource(AnalysisDataSource.PlannedWorkoutRecord record) {
        return AnalysisSourceIds.plannedWorkout(record.uuid(), record.date());
    }

    private static ActualDay actualDay(AnalysisContext ctx, LocalDate date) {
        List<TrainingSession> sessions = AnalysisSupport.sessionsOnDate(ctx.completedSessions(), date);
        int completedSets = 0;
        int recordedSessions = 0;
        List<String> sources = new ArrayList<>();
        Map<String, Integer> byExercise = new LinkedHashMap<>();
        for (TrainingSession session : sessions) {
            boolean recorded = false;
            for (TrainingRecord record : session.getRecords()) {
                if (record == null || record.getExercise() == null) {
                    continue;
                }
                if (!ctx.filter().matchesExercise(record.getExercise().getName())) {
                    continue;
                }
                for (TrainingSet set : record.getSets()) {
                    if (AnalysisSupport.isCompletedWorkingSet(set)) {
                        completedSets++;
                        recorded = true;
                        byExercise.merge(record.getExercise().getName(), 1, Integer::sum);
                    }
                }
            }
            if (recorded) {
                recordedSessions++;
                sources.add(AnalysisSourceIds.session(session));
            }
        }
        List<String> summary = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : byExercise.entrySet()) {
            summary.add(entry.getKey() + " " + entry.getValue() + " 组");
        }
        return new ActualDay(recordedSessions > 0, completedSets, recordedSessions,
                AnalysisSupport.distinctSources(sources), summary);
    }

    private static Integer skippedSets(AnalysisDataSource.PlannedWorkoutRecord record, PlannedDay day,
                                       ActualDay actual) {
        if ("SKIPPED".equals(record.state())) {
            return day.plannedSets == null ? null : day.plannedSets;
        }
        if ("CANCELED".equals(record.state())) {
            return null;
        }
        if (day.plannedSets == null || !actual.recorded) {
            return null;
        }
        int skipped = day.plannedSets - actual.completedSets;
        return Math.max(0, skipped);
    }

    private static AnalysisSection.Row dayRow(AnalysisContext ctx, AnalysisDataSource.PlannedWorkoutRecord record,
                                              PlannedDay day, ActualDay actual) {
        StringBuilder text = new StringBuilder();
        text.append("状态 ").append(stateText(record.state()));
        text.append("；计划组 ").append(day.plannedSets == null ? "未知" : day.plannedSets + " 组");
        if (day.warmupSets() > 0) {
            text.append("（含热身 ").append(day.warmupSets()).append(" 组，不计入）");
        }
        text.append("；完成组 ").append(actual.recorded() ? actual.completedSets + " 组" : "未记录");
        if (actual.recorded()) {
            text.append("（会话 ").append(actual.recordedSessions()).append(" 次");
            if (!actual.exerciseSummary().isEmpty()) {
                text.append("：").append(String.join("、", actual.exerciseSummary()));
            }
            text.append("）");
        }
        if (day.plannedSets != null && actual.recorded()) {
            int extra = Math.max(0, actual.completedSets() - day.plannedSets);
            if (extra > 0) {
                text.append("；额外组 ").append(extra).append(" 组");
            }
        }
        if (day.plannedSets() != null && day.plannedSets() > 0 && actual.recorded()) {
            text.append("；完成率 ").append(AnalysisSupport.round2((double) actual.completedSets() / day.plannedSets()));
        }
        if (day.sourceNote() != null && !day.sourceNote().isBlank()) {
            text.append("；计划来源 ").append(day.sourceNote());
        }
        if (record.planVersionId() == null) {
            text.append("；无计划版本快照");
        }
        List<String> sources = new ArrayList<>();
        sources.add(plannedSource(record));
        sources.addAll(actual.sessionSources());
        return AnalysisSection.Row.dated(record.date(), "cycle.day." + record.uuid(),
                (record.name() == null || record.name().isBlank() ? record.date().toString() : record.name())
                        + " 计划 vs 实际",
                text.toString(), "", AnalysisSupport.distinctSources(sources));
    }

    private static String stateText(String state) {
        if (state == null) {
            return "未知";
        }
        return switch (state.toUpperCase(java.util.Locale.ROOT)) {
            case "PLANNED" -> "计划中";
            case "COMPLETED" -> "已完成";
            case "SKIPPED" -> "已跳过（手动标记）";
            case "CANCELED" -> "已取消或改期（v9 无改期历史，两者不可区分）";
            default -> state;
        };
    }

    // ------------------------------------------------------------------
    // 序列 / 明细区
    // ------------------------------------------------------------------

    private static AnalysisSeries cycleSeries(String id, String label, String unit,
                                              List<AnalysisPoint> points, AnalysisContext ctx, String note) {
        if (points.isEmpty()) {
            return AnalysisSupport.emptySeries(id, label, unit, AnalysisSupport.ALGORITHM_VERSION,
                    "cycle", note, AnalysisSupport.TRAINING_CADENCE);
        }
        List<AnalysisPoint> sorted = new ArrayList<>(points);
        sorted.sort(java.util.Comparator.comparing(AnalysisPoint::date));
        return new AnalysisSeries(id, label, unit, sorted, List.of(), DataCompleteness.FULL,
                AnalysisSupport.ALGORITHM_VERSION, "cycle", note, AnalysisSupport.TRAINING_CADENCE);
    }

    private static AnalysisSection summarySection(AnalysisContext ctx,
                                                  List<AnalysisDataSource.PlannedWorkoutRecord> planned,
                                                  List<TrainingSession> sessions, int unknownPlanDays) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("window", "时间窗口径", ctx.window().label()));
        rows.add(AnalysisSection.Row.text("planned", "计划日程", planned.size() + " 条"));
        rows.add(AnalysisSection.Row.text("sessions", "完成训练会话", sessions.size() + " 次"));
        rows.add(AnalysisSection.Row.text("unknown_plan", "计划组未知的日程", unknownPlanDays + " 条"));
        rows.add(AnalysisSection.Row.text("filter", "过滤条件", ctx.filter().describe()));
        rows.add(AnalysisSection.Row.text("versions", "计划版本", ctx.planVersions().size() + " 个"));
        rows.add(AnalysisSection.Row.text("cycles", "训练周期", ctx.cycles().size() + " 个"));
        return new AnalysisSection("cycle.summary", "周期复盘汇总",
                "计划来自日程处方快照；实际只来自完成记录；缺快照/历史显式标记，不补造。",
                rows, planned.isEmpty() ? DataCompleteness.INSUFFICIENT : DataCompleteness.FULL);
    }

    private static AnalysisSection planVersionSection(AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        for (AnalysisDataSource.PlanVersionRecord version : ctx.planVersions()) {
            Instant created = AnalysisSupport.parseInstantOrNull(version.createdAt(), ctx.zone());
            LocalDate date = AnalysisSupport.localDateOf(created, ctx.zone());
            String value = "原因 " + (version.reason().isBlank() ? "未记录" : version.reason())
                    + "；发布状态 " + (version.published() ? "已发布" : "未发布")
                    + "；创建时间 " + (version.createdAt().isBlank() ? "未记录" : version.createdAt());
            rows.add(AnalysisSection.Row.dated(date, "plan_version." + version.id(),
                    "计划版本 v" + version.version(), value, "",
                    List.of(AnalysisSourceIds.planVersion(version.id()))));
        }
        if (rows.isEmpty()) {
            rows.add(AnalysisSection.Row.text("none", "计划版本", "无计划版本快照（旧数据或尚未发布）"));
        }
        return new AnalysisSection("cycle.plan_versions", "计划版本快照",
                "计划版本发布后不可变；日程通过 plan_version_id 引用快照。",
                rows, ctx.planVersions().isEmpty() ? DataCompleteness.INSUFFICIENT : DataCompleteness.FULL);
    }

    private static AnalysisSection cycleSection(AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        for (AnalysisDataSource.CycleRecord cycle : ctx.cycles()) {
            String value = cycle.weeks() + " 周；状态 " + cycle.status()
                    + "；开始 " + (cycle.startDate() == null ? "未记录" : cycle.startDate());
            rows.add(AnalysisSection.Row.dated(cycle.startDate(), "cycle." + cycle.id(),
                    cycle.name().isBlank() ? "训练周期" : cycle.name(), value, "",
                    List.of(AnalysisSourceIds.cycle(cycle.id()))));
        }
        if (rows.isEmpty()) {
            rows.add(AnalysisSection.Row.text("none", "训练周期", "窗口内没有训练周期记录"));
        }
        return new AnalysisSection("cycle.cycles", "训练周期",
                "周期记录计划、版本、周数与开始日期；具体日程在 planned_workout。",
                rows, ctx.cycles().isEmpty() ? DataCompleteness.INSUFFICIENT : DataCompleteness.FULL);
    }

    private static AnalysisSection progressionSection(AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        for (AnalysisDataSource.RecommendationRecord recommendation : ctx.recommendationsInWindow()) {
            Instant created = AnalysisSupport.parseInstantOrNull(recommendation.createdAt(), ctx.zone());
            LocalDate date = AnalysisSupport.localDateOf(created, ctx.zone());
            AnalysisDataSource.ProposalRecord proposal = ctx.proposalById(recommendation.proposalId());
            String value = "决策 " + (recommendation.decision().isBlank() ? "未记录" : recommendation.decision())
                    + "；置信 " + (recommendation.confidence().isBlank() ? "未记录" : recommendation.confidence())
                    + "；采纳 " + adoptionText(recommendation, proposal);
            List<String> sources = new ArrayList<>();
            sources.add(AnalysisSourceIds.recommendation(recommendation.id()));
            if (proposal != null) {
                sources.add(AnalysisSourceIds.proposal(proposal.id()));
            }
            rows.add(AnalysisSection.Row.dated(date, "recommendation." + recommendation.id(),
                    "进阶决策与采纳", value, "", sources));
        }
        if (rows.isEmpty()) {
            rows.add(AnalysisSection.Row.text("none", "进阶决策", "窗口内没有进阶建议记录（不推断为“没有建议”）"));
        }
        return new AnalysisSection("cycle.progression", "进阶决策与用户采纳",
                "未采纳/忽略/过期的建议不归因为失败，也不推断建议无效；采纳不等于效果已发生。",
                rows, rows.isEmpty() ? DataCompleteness.INSUFFICIENT : DataCompleteness.FULL);
    }

    private static String adoptionText(AnalysisDataSource.RecommendationRecord recommendation,
                                        AnalysisDataSource.ProposalRecord proposal) {
        if (proposal != null) {
            String state = proposal.state() == null ? "" : proposal.state().toUpperCase(java.util.Locale.ROOT);
            if ("REJECTED".equals(state)) {
                return "提案被拒绝（未采纳；不作为失败归因）";
            }
            if ("CONFLICT".equals(state)) {
                return "提案冲突未应用（未采纳；不作为失败归因）";
            }
            if ("APPLIED".equals(state)) {
                return "已采纳并应用（" + proposal.appliedEntity() + "，" + proposal.appliedEntityId() + "）";
            }
        }
        String status = recommendation.status() == null ? "" : recommendation.status().toUpperCase(java.util.Locale.ROOT);
        return switch (status) {
            case "ACTIVE" -> "待处理（未采纳；不作为失败归因）";
            case "DISMISSED" -> "用户忽略（未采纳；不作为失败归因，也不推断建议无效）";
            case "ACCEPTED" -> "已采纳（提案" + (proposal == null ? "缺失" : "状态 " + proposal.state())
                    + "；未应用时也不作为失败归因）";
            case "EXPIRED" -> "已过期未处理（未采纳；不作为失败归因）";
            default -> "状态 " + (status.isBlank() ? "未记录" : status) + "（未知状态，不推断结果）";
        };
    }

    private static AnalysisSection methodSection(AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("match", "计划 vs 实际匹配",
                "训练会话没有 planned_workout 外键，只能按计划日期与会话日期对照；同日多会话合并统计。"));
        rows.add(AnalysisSection.Row.text("reschedule", "改期",
                "v9 没有改期历史表：CANCELED 只能表示取消或改期，两者不可区分；不推断原因。"));
        rows.add(AnalysisSection.Row.text("skipped", "跳过",
                "明确标记 SKIPPED 的计划组，以及有完成记录时计划组-完成组的正差；没有记录时未知，不推断为跳过。"));
        rows.add(AnalysisSection.Row.text("adoption", "建议采纳",
                "未采纳/忽略/过期的建议不作为失败归因，也不推断建议无效；采纳也只是用户动作，不等于效果。"));
        rows.add(AnalysisSection.Row.text("algorithm", "算法版本", AnalysisSupport.ALGORITHM_VERSION));
        return new AnalysisSection("cycle.method", "口径与方法", "", rows, DataCompleteness.FULL);
    }
}

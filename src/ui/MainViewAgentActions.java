package ui;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;
import service.PlannedWorkoutStore;
import service.PlanGenerator;
import service.WeeklyPlanStore;
import storage.DatabaseTrainingPlanStorage;
import storage.DietStorage;
import storage.TrainingSessionStorage;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * MainView 中拆出的 AI 操作执行器：把模型动作落到计划/饮食/训练/日程，
 * 通过回调刷新界面，避免主窗口继续膨胀。
 */
public final class MainViewAgentActions implements AiAgentHandler {

    private final TrainingPlan plan;
    private final DatabaseTrainingPlanStorage databaseStorage;
    private final TrainingSessionStorage sessionStorage;
    private final LanguageManager languageManager;
    private final Runnable refreshPlan;
    private final Runnable refreshData;
    private final Runnable afterPlanCreated;
    private final Consumer<String> featureOpener;

    public MainViewAgentActions(TrainingPlan plan,
                                DatabaseTrainingPlanStorage databaseStorage,
                                TrainingSessionStorage sessionStorage, LanguageManager languageManager,
                                Runnable refreshPlan, Runnable refreshData,
                                Runnable afterPlanCreated, Consumer<String> featureOpener) {
        this.plan = plan;
        this.databaseStorage = databaseStorage;
        this.sessionStorage = sessionStorage;
        this.languageManager = languageManager;
        this.refreshPlan = refreshPlan;
        this.refreshData = refreshData;
        this.afterPlanCreated = afterPlanCreated;
        this.featureOpener = featureOpener;
    }


        @Override
        public String createWeekPlan(String goal, int daysPerWeek, String experience,
                                     java.time.LocalDate startDate,
                                     java.util.List<service.PlannedWorkoutStore.PlannedWorkout> customPlan) {
            if (customPlan == null || customPlan.isEmpty()) {
                return languageManager.getString("ai.chat.agent.schedule.kept");
            }
            java.util.List<service.PlannedWorkoutStore.PlannedWorkout> schedule =
                    service.PlanScheduleBuilder.keepKnownExercises(plan, customPlan);
            if (schedule.isEmpty()) {
                return languageManager.getString("ai.chat.agent.schedule.unknown");
            }
            service.PlannedWorkoutStore.save(plan.getName(), schedule);
            service.WeeklyPlanStore.save(plan.getName(), service.PlannedWorkoutStore.toMarkdown(schedule));
            refreshPlan.run();
            refreshData.run();
            javafx.application.Platform.runLater(afterPlanCreated::run);
            return String.format(languageManager.getString("ai.chat.agent.schedule.done"),
                    schedule.size(), schedule.get(0).date());
        }

        @Override
        public String recordDiet(java.time.LocalDate date, String food,
                                 double calories, double protein, double carbs, double fat) {
            try {
                new storage.DietStorage().addEntry(model.DietEntry.newEntry(
                        date == null ? java.time.LocalDate.now() : date,
                        food == null || food.isBlank() ? languageManager.getString("ai.chat.agent.food.unknown") : food,
                        Math.max(0, calories), Math.max(0, protein),
                        Math.max(0, carbs), Math.max(0, fat)));
                return String.format(languageManager.getString("ai.chat.agent.diet.done"),
                        food, Math.round(calories));
            } catch (RuntimeException ex) {
                return languageManager.getString("ai.chat.agent.failed") + " " + ex.getMessage();
            }
        }

        @Override
        public String planDiet(java.time.LocalDate date, String meal, String food,
                               double calories, double protein, double carbs, double fat) {
            try {
                java.time.LocalDate target = date == null ? java.time.LocalDate.now() : date;
                service.DietPlanStore.add(target, meal, food,
                        Math.max(0, calories), Math.max(0, protein),
                        Math.max(0, carbs), Math.max(0, fat));
                String mealKey = "diet.meal." + meal;
                String mealLabel = languageManager.getString(mealKey);
                if (mealLabel == null || mealLabel.equals(mealKey)) {
                    mealLabel = meal == null ? "" : meal;
                }
                return String.format(languageManager.getString("ai.chat.agent.diet.plan.done"),
                        target, mealLabel, food, Math.round(calories));
            } catch (RuntimeException ex) {
                return languageManager.getString("ai.chat.agent.failed") + " " + ex.getMessage();
            }
        }

        @Override
        public String recordTraining(java.time.LocalDate date, String exerciseName,
                                     java.util.List<model.TrainingSet> sets, double rpe) {
            if (sets == null || sets.isEmpty()) {
                return languageManager.getString("ai.chat.agent.failed") + " no sets";
            }
            java.time.LocalDate targetDate = date == null ? java.time.LocalDate.now() : date;
            model.Exercise exercise = plan.getExerciseByName(exerciseName);
            if (exercise == null) {
                exercise = new model.Exercise(exerciseName, model.MuscleGroup.OTHERS, model.ExerciseType.BODYWEIGHT);
            }
            // 只追加到同日「自由会话」（无来源日程）；日期不是会话身份，同日可并存多条不同来源会话。
            model.TrainingSession session = null;
            for (model.TrainingSession candidate : plan.getSessionsByDate(targetDate)) {
                if (candidate.getSourceWorkoutUuid() == null
                        || candidate.getSourceWorkoutUuid().isBlank()) {
                    session = candidate;
                    break;
                }
            }
            boolean created = false;
            if (session == null) {
                session = new model.TrainingSession(targetDate);
                // 新建自由会话带稳定 clientId：重复保存/崩溃恢复按身份幂等，不按日期猜测。
                session.setClientId(java.util.UUID.randomUUID().toString());
                plan.addSession(session);
                created = true;
            }
            model.TrainingRecord record = new model.TrainingRecord(exercise, sets, rpe, 0);
            session.addRecord(record);
            try {
                if (created) {
                    sessionStorage.saveSessionIdempotent(plan, session);
                } else {
                    // 已有自由会话按自身身份原位更新，绝不按日期覆盖同日其他来源会话。
                    sessionStorage.updateSessionByIdentity(plan, session, session);
                }
            } catch (Exception ex) {
                session.removeRecord(record);
                if (created) {
                    plan.removeSession(session);
                }
                return languageManager.getString("ai.chat.agent.failed") + " " + ex.getMessage();
            }
            refreshData.run();
            refreshPlan.run();
            return String.format(languageManager.getString("ai.chat.agent.training.done"),
                    exerciseName, sets.size());
        }

        @Override
        public String openFeature(String feature) {
            featureOpener.accept(feature);
            return String.format(languageManager.getString("ai.chat.agent.open.done"), feature);
        }

        @Override
        public void refresh() {
            refreshData.run();
            refreshPlan.run();
        }

}

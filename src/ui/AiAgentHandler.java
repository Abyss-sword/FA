package ui;

import model.TrainingSet;
import service.PlannedWorkoutStore;

import java.time.LocalDate;
import java.util.List;

/**
 * AI 对话可执行的应用操作回调（由 MainView 实现）。
 * 所有方法在 JavaFX 线程调用，返回给用户看的执行结果文本。
 */
public interface AiAgentHandler {

    String createWeekPlan(String goal, int daysPerWeek, String experience, LocalDate startDate,
                          List<PlannedWorkoutStore.PlannedWorkout> customPlan);

    String recordDiet(LocalDate date, String food, double calories,
                      double protein, double carbs, double fat);

    String planDiet(LocalDate date, String meal, String food, double calories,
                    double protein, double carbs, double fat);

    String recordTraining(LocalDate date, String exercise, List<TrainingSet> sets, double rpe);

    String openFeature(String feature);

    /** AI 操作/撤销后刷新主界面数据。 */
    void refresh();
}

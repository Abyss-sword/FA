package ui;

import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

/**
 * 训练计划表格行数据模型
 * 用于在表格中显示计划信息
 */
public class TrainingPlanRow {
    private final StringProperty planName;
    private final IntegerProperty exerciseCount;
    private final IntegerProperty sessionCount;
    
    public TrainingPlanRow(String planName, int exerciseCount, int sessionCount) {
        this.planName = new SimpleStringProperty(planName);
        this.exerciseCount = new SimpleIntegerProperty(exerciseCount);
        this.sessionCount = new SimpleIntegerProperty(sessionCount);
    }
    
    public String getPlanName() { return planName.get(); }
    public int getExerciseCount() { return exerciseCount.get(); }
    public int getSessionCount() { return sessionCount.get(); }
    
    public StringProperty planNameProperty() { return planName; }
    public IntegerProperty exerciseCountProperty() { return exerciseCount; }
    public IntegerProperty sessionCountProperty() { return sessionCount; }
}

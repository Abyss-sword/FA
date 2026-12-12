package ui;

import javafx.beans.property.*;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import model.Exercise;
import model.TrainingSet;

import java.util.ArrayList;
import java.util.List;

/**
 * 训练动作记录数据模型（用于多动作输入对话框）
 */
public class ExerciseRecordData {
    private final ObjectProperty<Exercise> exercise = new SimpleObjectProperty<>();
    private final ObservableList<SetInputRow> sets;
    private final DoubleProperty rpe = new SimpleDoubleProperty(0.0);
    /** 编辑已有记录时对应的 TrainingRecord uuid；新增动作为 null。 */
    private String sourceRecordUuid;

    public ExerciseRecordData(Exercise exercise, double rpe) {
        this.exercise.set(exercise);
        this.rpe.set(rpe);
        this.sets = FXCollections.observableArrayList();
    }

    public Exercise getExercise() {
        return exercise.get();
    }

    public void setExercise(Exercise exercise) {
        this.exercise.set(exercise);
    }

    public ObjectProperty<Exercise> exerciseProperty() {
        return exercise;
    }

    public ObservableList<SetInputRow> getSets() {
        return sets;
    }

    public double getRpe() {
        return rpe.get();
    }

    public void setRpe(double rpe) {
        this.rpe.set(rpe);
    }

    /** 编辑已有记录时对应的原始记录 uuid；保存时用于保留记录身份。 */
    public String getSourceRecordUuid() {
        return sourceRecordUuid;
    }

    public void setSourceRecordUuid(String sourceRecordUuid) {
        this.sourceRecordUuid = sourceRecordUuid;
    }

    public DoubleProperty rpeProperty() {
        return rpe;
    }

    /**
     * 转换为TrainingRecord所需的List<TrainingSet>
     */
    public List<TrainingSet> toTrainingSets() {
        List<TrainingSet> trainingSets = new ArrayList<>();
        for (SetInputRow row : sets) {
            trainingSets.add(new TrainingSet(row.getWeight(), row.getReps()));
        }
        return trainingSets;
    }
}


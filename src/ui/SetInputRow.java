package ui;

import javafx.beans.property.DoubleProperty;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

import model.TrainingSet;

import java.util.Locale;

/**
 * 训练组输入行数据模型（用于对话框中的 TableView）。
 *
 * <p>编辑已有记录时，行上会带上原始 {@link TrainingSet}，用于在保存时保留
 * 组级稳定证据（uuid / clientId / state / revision / completedAt）。</p>
 */
public class SetInputRow {
    private final DoubleProperty weight = new SimpleDoubleProperty(0);
    private final IntegerProperty reps = new SimpleIntegerProperty(0);
    private final StringProperty displayText = new SimpleStringProperty("");
    private final BooleanProperty completed = new SimpleBooleanProperty(true);
    private final BooleanProperty warmup = new SimpleBooleanProperty(false);
    private final DoubleProperty rpe = new SimpleDoubleProperty(0);
    private final DoubleProperty rir = new SimpleDoubleProperty(0);
    private final IntegerProperty restSeconds = new SimpleIntegerProperty(0);

    public SetInputRow(double weight, int reps) {
        this.weight.set(weight);
        this.reps.set(reps);
        updateDisplayText();
        this.weight.addListener((obs, oldVal, newVal) -> updateDisplayText());
        this.reps.addListener((obs, oldVal, newVal) -> updateDisplayText());
    }

    /** 兼容旧调用：整数重量。 */
    public SetInputRow(int weight, int reps) {
        this((double) weight, reps);
    }

    private void updateDisplayText() {
        displayText.set(formatWeight(weight.get()) + " kg × " + reps.get() + " 次");
    }

    private static String formatWeight(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    public double getWeight() {
        return weight.get();
    }

    public void setWeight(double weight) {
        this.weight.set(weight);
    }

    public DoubleProperty weightProperty() {
        return weight;
    }

    public int getReps() {
        return reps.get();
    }

    public void setReps(int reps) {
        this.reps.set(reps);
    }

    public IntegerProperty repsProperty() {
        return reps;
    }

    public String getDisplayText() {
        return displayText.get();
    }

    public StringProperty displayTextProperty() {
        return displayText;
    }

    public boolean isCompleted() {
        return completed.get();
    }

    public void setCompleted(boolean completed) {
        this.completed.set(completed);
    }

    public BooleanProperty completedProperty() {
        return completed;
    }

    public boolean isWarmup() {
        return warmup.get();
    }

    public void setWarmup(boolean warmup) {
        this.warmup.set(warmup);
    }

    public BooleanProperty warmupProperty() {
        return warmup;
    }

    public double getRpe() {
        return rpe.get();
    }

    public void setRpe(double rpe) {
        this.rpe.set(rpe);
    }

    public DoubleProperty rpeProperty() {
        return rpe;
    }

    public double getRir() {
        return rir.get();
    }

    public void setRir(double rir) {
        this.rir.set(rir);
    }

    public DoubleProperty rirProperty() {
        return rir;
    }

    public int getRestSeconds() {
        return restSeconds.get();
    }

    public void setRestSeconds(int restSeconds) {
        this.restSeconds.set(Math.max(0, restSeconds));
    }

    public IntegerProperty restSecondsProperty() {
        return restSeconds;
    }

    /** 编辑已有记录时对应的原始组；新增行为 null。 */
    public TrainingSet getSourceSet() {
        return sourceSet;
    }

    public void setSourceSet(TrainingSet sourceSet) {
        this.sourceSet = sourceSet;
    }

    private TrainingSet sourceSet;
}

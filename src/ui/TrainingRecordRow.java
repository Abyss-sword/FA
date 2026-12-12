package ui;

import javafx.beans.property.*;
import model.TrainingSession;

/**
 * 训练记录表格行数据模型
 * 现在按会话（Session）显示，而不是按单个记录
 */
public class TrainingRecordRow {
    private final StringProperty title;
    private final StringProperty dateStr;
    private final StringProperty exerciseNames;  // 所有动作名称（去重后）
    private final DoubleProperty rpe;  // 平均RPE或第一个记录的RPE
    private final DoubleProperty volume;  // 总训练量
    
    // 存储原始对象引用
    private final TrainingSession session;
    private final int prCount;

    public TrainingRecordRow(String title, String dateStr, String exerciseNames, double rpe, double volume,
                             TrainingSession session, int prCount) {
        this.title = new SimpleStringProperty(title == null ? "" : title);
        this.dateStr = new SimpleStringProperty(dateStr);
        this.exerciseNames = new SimpleStringProperty(exerciseNames);
        this.rpe = new SimpleDoubleProperty(rpe);
        this.volume = new SimpleDoubleProperty(volume);
        this.session = session;
        this.prCount = prCount;
    }

    public String getTitle() { return title.get(); }

    public StringProperty titleProperty() { return title; }

    public String getDateStr() { return dateStr.get(); }
    public String getExerciseNames() { return exerciseNames.get(); }
    public double getRpe() { return rpe.get(); }
    public double getVolume() { return volume.get(); }

    /** 该会话产生的个人纪录次数（0 表示没有新纪录）。 */
    public int getPrCount() { return prCount; }
    
    /**
     * 获取关联的训练会话
     */
    public TrainingSession getSession() {
        return session;
    }

    public StringProperty dateStrProperty() { return dateStr; }
    public StringProperty exerciseNamesProperty() { return exerciseNames; }
    public DoubleProperty rpeProperty() { return rpe; }
    public DoubleProperty volumeProperty() { return volume; }
}
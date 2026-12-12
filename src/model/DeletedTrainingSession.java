package model;

import java.io.Serializable;

/** 回收站中的训练会话快照。 */
public record DeletedTrainingSession(String planName, TrainingSession session) implements Serializable {
}

package model;

import java.io.Serializable;

/** 回收站中的身体数据快照。 */
public record DeletedBodyData(BodyMeasurement measurement) implements Serializable {
}

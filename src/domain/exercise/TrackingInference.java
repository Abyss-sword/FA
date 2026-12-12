package domain.exercise;

import intelligence.TrackingType;

/** 追踪类型推断结果，附带可审计的依据说明（写入迁移报告/调试日志，不伪造确定结论）。 */
public record TrackingInference(TrackingType trackingType, String reason) {

    public TrackingInference {
        trackingType = trackingType == null ? TrackingType.CUSTOM : trackingType;
        reason = reason == null ? "" : reason;
    }
}

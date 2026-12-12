package intelligence;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/**
 * 训练负荷分量（ALG-03）：工作组、可比负重吨位、时长×会话 RPE 分开输出，不合成单一“负荷分”。
 *
 * <p>sRPE 只在真实时长与会话 RPE 都存在时计算；缺失时 value=null 并带 DURATION_UNKNOWN/
 * SESSION_RPE_MISSING 标记，不用估算值凑数。
 */
public record LoadComponents(Metric workingSets, Metric comparableTonnage, Metric srpeLoad,
                             MetricWindow window, DataCompleteness completeness,
                             Set<String> qualityFlags) {

    public LoadComponents {
        if (workingSets == null || comparableTonnage == null || srpeLoad == null) {
            throw new IllegalArgumentException("负荷分量指标不能为空");
        }
        completeness = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
        qualityFlags = qualityFlags == null || qualityFlags.isEmpty()
                ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(qualityFlags));
    }
}

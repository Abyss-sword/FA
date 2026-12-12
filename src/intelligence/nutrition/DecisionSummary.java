package intelligence.nutrition;

import intelligence.JsonText;

import java.util.List;

/**
 * 周报中的历史决策汇总：只统计状态，不做因果归因。
 *
 * @param accepted 已采纳数
 * @param rejected 已拒绝数
 * @param deferred 稍后处理数
 * @param pending  仍待处理数
 * @param expired  已过期数
 * @param total    总条数
 * @param nonAttributionNote 非归因说明
 */
public record DecisionSummary(int accepted, int rejected, int deferred, int pending, int expired, int total,
                               String nonAttributionNote) {

    public DecisionSummary {
        accepted = Math.max(0, accepted);
        rejected = Math.max(0, rejected);
        deferred = Math.max(0, deferred);
        pending = Math.max(0, pending);
        expired = Math.max(0, expired);
        total = Math.max(0, total);
        nonAttributionNote = nonAttributionNote == null || nonAttributionNote.isBlank()
                ? NutritionFlags.NON_ATTRIBUTION_NOTE : nonAttributionNote.trim();
    }

    /** 从决策列表汇总。 */
    public static DecisionSummary of(List<DecisionRecord> decisions) {
        int accepted = 0;
        int rejected = 0;
        int deferred = 0;
        int pending = 0;
        int expired = 0;
        if (decisions != null) {
            for (DecisionRecord decision : decisions) {
                if (decision == null) {
                    continue;
                }
                switch (decision.status()) {
                    case ACCEPTED -> accepted++;
                    case REJECTED -> rejected++;
                    case DEFERRED -> deferred++;
                    case PENDING -> pending++;
                    case EXPIRED -> expired++;
                }
            }
        }
        return new DecisionSummary(accepted, rejected, deferred, pending, expired,
                accepted + rejected + deferred + pending + expired, NutritionFlags.NON_ATTRIBUTION_NOTE);
    }

    /** 是否没有决策记录。 */
    public boolean isEmpty() {
        return total == 0;
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .number("accepted", accepted)
                .number("rejected", rejected)
                .number("deferred", deferred)
                .number("pending", pending)
                .number("expired", expired)
                .number("total", total)
                .string("nonAttributionNote", nonAttributionNote)
                .build();
    }
}

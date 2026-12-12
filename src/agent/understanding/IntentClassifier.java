package agent.understanding;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * 规则化意图识别：把散落在运行时的关键词判断收敛到一个可测试模块。
 *
 * <p>只做“命中哪些意图”，不决定调用顺序、权限与预算；运行时仍按自己的路由顺序执行。
 * 规则保持与既有行为兼容，并补充少量语义变体（如“接下来几天怎么排”“平时习惯什么时候练”）。</p>
 */
public final class IntentClassifier {

    private IntentClassifier() {
    }

    public static Set<Intent> classify(String message) {
        EnumSet<Intent> intents = EnumSet.noneOf(Intent.class);
        if (message == null || message.isBlank()) {
            return intents;
        }
        String text = message.toLowerCase(Locale.ROOT);

        if (containsAny(text, "今天", "今日", "状态")) {
            intents.add(Intent.TODAY_SUMMARY);
        }
        if (containsAny(text, "周报", "周小结", "本周小结", "这周练得", "本周训练总结")) {
            intents.add(Intent.WEEKLY_REVIEW);
        }
        if (containsAny(text, "训练历史", "训练记录", "训练了几次", "练了几回", "练了几次",
                "训练次数", "上次训练", "上次练", "最近一次", "最近训练", "训练安排",
                "最近.*训练", "四周")) {
            intents.add(Intent.TRAINING_HISTORY);
        }
        if (containsAny(text, "分析", "趋势", "工作组", "多少组", "做了多少", "训练窗口",
                "窗口内", "e1rm", "容量")) {
            intents.add(Intent.ANALYSIS);
        }
        if (containsAny(text, "肌群", "训练量", "胸背腿", "剂量", "部位", "训练容量")) {
            intents.add(Intent.MUSCLE_VOLUME);
        }
        if (containsAny(text, "饮食", "热量", "卡路里", "宏量", "蛋白", "吃了", "营养记录",
                "碳水", "脂肪摄入", "餐次")) {
            intents.add(Intent.DIET);
        }
        if (containsAny(text, "体重", "体脂", "身体数据", "身体指标", "身材", "体成分")) {
            intents.add(Intent.BODY);
        }
        if (containsAny(text, "日程", "安排", "下周", "未来七天", "未来一周", "未来", "顺延",
                "冲突", "计划", "怎么排", "排期", "接下来几天", "接下来", "这几天", "训练顺序")) {
            intents.add(Intent.SCHEDULE);
        }
        if (containsAny(text, "记忆", "偏好", "习惯", "平时", "上次说", "记住", "忘记",
                "什么时候练", "作息")) {
            intents.add(Intent.MEMORY);
        }
        if (containsAny(text, "技能", "专业", "渐进超负荷", "周期复盘", "营养分析", "训练规划")) {
            intents.add(Intent.SKILL);
        }
        if (containsAny(text, "提案", "待确认", "调整重量", "怎么调整", "重量调整")) {
            intents.add(Intent.PROPOSAL);
        }
        if (containsAny(text, "档案", "个人目标", "我的目标", "个人资料")) {
            intents.add(Intent.PROFILE);
        }
        return intents;
    }

    /** 关键词/正则命中：包含 {@code .*} 的模式按正则处理，其余按字面包含。 */
    static boolean containsAny(String text, String... patterns) {
        for (String pattern : patterns) {
            if (pattern.contains(".*")) {
                if (java.util.regex.Pattern.compile(pattern).matcher(text).find()) {
                    return true;
                }
            } else if (text.contains(pattern)) {
                return true;
            }
        }
        return false;
    }
}

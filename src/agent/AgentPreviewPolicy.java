package agent;

import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 外发预览授权闸门：fail-closed。
 *
 * <p>预览构建失败、返回空、用户取消或确认回调抛异常时，一律不得发送；只有用户明确确认且
 * 构建成功时，才把同一个 {@link ContextBuilder.BuiltContext#text()} 返回给调用方写入
 * {@link AgentRequest#prebuiltContext()}，保证预览内容与实际外发上下文一致。</p>
 */
public final class AgentPreviewPolicy {

    /** 授权结果：text 非空=获授权；failed=true 表示构建/确认出错（必须阻止并反馈）。 */
    public record Decision(String text, boolean failed) {
        public Decision {
            text = text == null || text.isBlank() ? null : text;
        }

        public boolean authorized() {
            return text != null;
        }
    }

    private AgentPreviewPolicy() {
    }

    /** 未开启预览时不构建、不授权（返回空文本且 failed=false）。 */
    public static Decision authorize(boolean previewEnabled,
                                     Supplier<ContextBuilder.BuiltContext> builder,
                                     Predicate<ContextBuilder.BuiltContext> userConfirm) {
        if (!previewEnabled) {
            return new Decision(null, false);
        }
        try {
            ContextBuilder.BuiltContext built = builder == null ? null : builder.get();
            if (built == null || built.text() == null || built.text().isBlank()) {
                return new Decision(null, true);
            }
            boolean confirmed = userConfirm != null && userConfirm.test(built);
            return confirmed ? new Decision(built.text(), false) : new Decision(null, false);
        } catch (RuntimeException failure) {
            return new Decision(null, true);
        }
    }
}

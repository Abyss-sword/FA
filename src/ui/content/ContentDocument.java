package ui.content;

import java.util.ArrayList;
import java.util.List;

/**
 * 3.2.1 统一内容模型：报告、指南、动作教学、欢迎页与 AI 长文本共用同一套块。
 *
 * <p>只描述“内容是什么”，不关心渲染细节；渲染由 {@link ContentRenderer} 负责，
 * 以保证阅读字号、行高、最大宽度、表格与证据区一致。</p>
 */
public final class ContentDocument {

    public enum CalloutKind {
        INFO, TIP, WARNING, SUCCESS
    }

    public sealed interface Block permits Heading, Paragraph, BulletList, NumberedList,
            Table, Callout, Quote, Evidence, Divider {
    }

    public record Heading(int level, String text) implements Block {
    }

    public record Paragraph(String text) implements Block {
    }

    public record BulletList(List<String> items) implements Block {
    }

    public record NumberedList(List<String> items) implements Block {
    }

    public record Table(List<String> headers, List<List<String>> rows, int numericColumns) implements Block {
    }

    public record Callout(CalloutKind kind, String title, String text) implements Block {
    }

    public record Quote(String text, String source) implements Block {
    }

    public record Evidence(List<String> items) implements Block {
    }

    public record Divider() implements Block {
    }

    private final String title;
    private final String subtitle;
    private final List<Block> blocks;

    private ContentDocument(String title, String subtitle, List<Block> blocks) {
        this.title = title;
        this.subtitle = subtitle;
        this.blocks = List.copyOf(blocks);
    }

    public String title() {
        return title;
    }

    public String subtitle() {
        return subtitle;
    }

    public List<Block> blocks() {
        return blocks;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 简单构造器；title/subtitle 可为 null。 */
    public static final class Builder {
        private String title;
        private String subtitle;
        private final List<Block> blocks = new ArrayList<>();

        public Builder title(String title) {
            this.title = title;
            return this;
        }

        public Builder subtitle(String subtitle) {
            this.subtitle = subtitle;
            return this;
        }

        public Builder add(Block block) {
            if (block != null) {
                blocks.add(block);
            }
            return this;
        }

        public Builder paragraph(String text) {
            return add(new Paragraph(text));
        }

        public Builder heading(int level, String text) {
            return add(new Heading(level, text));
        }

        public Builder bullets(String... items) {
            return add(new BulletList(List.of(items)));
        }

        public ContentDocument build() {
            return new ContentDocument(title, subtitle, blocks);
        }
    }
}

package ui.content;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;

/**
 * 3.2.1 内容渲染器：阅读型 15.5px / 1.85、最大 760px，表格与证据区统一。
 *
 * <p>不使用 WebView；正文、列表、表格、提示框、证据都是原生 JavaFX 节点，
 * 以便主题、缩放与键盘导航一致。</p>
 */
public final class ContentRenderer {

    public static final double READING_WIDTH = 760;

    private ContentRenderer() {
    }

    public static Node render(ContentDocument document) {
        VBox root = new VBox(12);
        root.getStyleClass().add("content-reader");
        root.setMaxWidth(READING_WIDTH);
        if (document == null) {
            return root;
        }
        if (document.title() != null && !document.title().isBlank()) {
            Label title = new Label(document.title());
            title.getStyleClass().add("content-title");
            title.setWrapText(true);
            root.getChildren().add(title);
        }
        if (document.subtitle() != null && !document.subtitle().isBlank()) {
            Label subtitle = new Label(document.subtitle());
            subtitle.getStyleClass().add("content-subtitle");
            subtitle.setWrapText(true);
            root.getChildren().add(subtitle);
        }
        for (ContentDocument.Block block : document.blocks()) {
            Node node = renderBlock(block);
            if (node != null) {
                root.getChildren().add(node);
            }
        }
        return root;
    }

    public static Node renderBlock(ContentDocument.Block block) {
        if (block instanceof ContentDocument.Heading heading) {
            Label label = new Label(heading.text());
            label.getStyleClass().add(heading.level() <= 2 ? "content-h2" : "content-h3");
            label.setWrapText(true);
            return label;
        }
        if (block instanceof ContentDocument.Paragraph paragraph) {
            Label label = new Label(paragraph.text());
            label.getStyleClass().add("content-p");
            label.setWrapText(true);
            return label;
        }
        if (block instanceof ContentDocument.BulletList list) {
            return listNode(list.items(), false);
        }
        if (block instanceof ContentDocument.NumberedList list) {
            return listNode(list.items(), true);
        }
        if (block instanceof ContentDocument.Table table) {
            return tableNode(table);
        }
        if (block instanceof ContentDocument.Callout callout) {
            return calloutNode(callout);
        }
        if (block instanceof ContentDocument.Quote quote) {
            VBox box = new VBox(4);
            box.getStyleClass().add("content-quote");
            Label text = new Label(quote.text());
            text.getStyleClass().add("content-p");
            text.setWrapText(true);
            box.getChildren().add(text);
            if (quote.source() != null && !quote.source().isBlank()) {
                Label source = new Label(quote.source());
                source.getStyleClass().add("content-subtitle");
                box.getChildren().add(source);
            }
            return box;
        }
        if (block instanceof ContentDocument.Evidence evidence) {
            VBox box = new VBox(4);
            box.getStyleClass().add("content-evidence");
            Label title = new Label("数据依据");
            title.getStyleClass().add("content-evidence-title");
            box.getChildren().add(title);
            for (String item : evidence.items()) {
                Label line = new Label(item);
                line.getStyleClass().add("content-evidence-line");
                line.setWrapText(true);
                box.getChildren().add(line);
            }
            return box;
        }
        if (block instanceof ContentDocument.Divider) {
            Region line = new Region();
            line.getStyleClass().add("content-divider");
            line.setMinHeight(1);
            line.setPrefHeight(1);
            line.setMaxWidth(Double.MAX_VALUE);
            return line;
        }
        return null;
    }

    private static Node listNode(List<String> items, boolean numbered) {
        VBox box = new VBox(4);
        box.getStyleClass().add("content-list");
        int index = 1;
        for (String item : items) {
            HBox row = new HBox(8);
            row.setAlignment(Pos.TOP_LEFT);
            Label bullet = new Label(numbered ? index + "." : "•");
            bullet.getStyleClass().add("content-list-bullet");
            bullet.setMinWidth(numbered ? 22 : 14);
            Label text = new Label(item);
            text.getStyleClass().add("content-p");
            text.setWrapText(true);
            text.setMaxWidth(READING_WIDTH - 30);
            HBox.setHgrow(text, Priority.ALWAYS);
            row.getChildren().addAll(bullet, text);
            box.getChildren().add(row);
            index++;
        }
        return box;
    }

    private static Node tableNode(ContentDocument.Table table) {
        GridPane grid = new GridPane();
        grid.getStyleClass().add("content-table");
        int columns = Math.max(table.headers().size(),
                table.rows().stream().mapToInt(List::size).max().orElse(0));
        if (columns == 0) {
            return grid;
        }
        List<ColumnConstraints> constraints = new ArrayList<>();
        for (int i = 0; i < columns; i++) {
            ColumnConstraints constraint = new ColumnConstraints();
            constraint.setHgrow(Priority.ALWAYS);
            constraint.setPercentWidth(100.0 / columns);
            constraints.add(constraint);
        }
        grid.getColumnConstraints().setAll(constraints);
        for (int column = 0; column < table.headers().size(); column++) {
            Label header = new Label(table.headers().get(column));
            header.getStyleClass().add("content-th");
            header.setMaxWidth(Double.MAX_VALUE);
            if (isNumeric(column, table)) {
                header.setAlignment(Pos.CENTER_RIGHT);
            }
            GridPane.setHgrow(header, Priority.ALWAYS);
            grid.add(header, column, 0);
        }
        for (int rowIndex = 0; rowIndex < table.rows().size(); rowIndex++) {
            List<String> row = table.rows().get(rowIndex);
            for (int column = 0; column < row.size(); column++) {
                Label cell = new Label(row.get(column));
                cell.getStyleClass().add("content-td");
                cell.setMaxWidth(Double.MAX_VALUE);
                cell.setWrapText(true);
                if (isNumeric(column, table)) {
                    cell.setAlignment(Pos.CENTER_RIGHT);
                }
                GridPane.setHgrow(cell, Priority.ALWAYS);
                grid.add(cell, column, rowIndex + 1);
            }
        }
        VBox wrapper = new VBox(grid);
        wrapper.setPadding(new Insets(2, 0, 2, 0));
        return wrapper;
    }

    private static boolean isNumeric(int column, ContentDocument.Table table) {
        return column >= table.headers().size() - Math.max(0, table.numericColumns());
    }

    private static Node calloutNode(ContentDocument.Callout callout) {
        VBox box = new VBox(4);
        box.getStyleClass().add("content-callout");
        String kind = switch (callout.kind()) {
            case INFO -> "content-callout-info";
            case TIP -> "content-callout-tip";
            case WARNING -> "content-callout-warning";
            case SUCCESS -> "content-callout-success";
        };
        box.getStyleClass().add(kind);
        if (callout.title() != null && !callout.title().isBlank()) {
            Label title = new Label(callout.title());
            title.getStyleClass().add("content-callout-title");
            title.setWrapText(true);
            box.getChildren().add(title);
        }
        Label text = new Label(callout.text());
        text.getStyleClass().add("content-p");
        text.setWrapText(true);
        box.getChildren().add(text);
        return box;
    }
}

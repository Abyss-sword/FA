package ui.chart;

import java.time.LocalDate;
import java.util.List;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import model.FatigueRecord;
import util.LanguageManager;

/**
 * 疲劳热力图视图
 * 使用 GridPane + Label 实现热力图效果
 */
public class FatigueHeatmapView {
    
        
    // 疲劳分数阈值
    private static final double LOW_FATIGUE_THRESHOLD = 30.0;
    private static final double MODERATE_FATIGUE_THRESHOLD = 60.0;
    
    // 颜色定义
    private static final Color LOW_FATIGUE_COLOR = Color.rgb(76, 175, 80);      // 绿色（恢复好）
    private static final Color MODERATE_FATIGUE_COLOR = Color.rgb(255, 235, 59); // 黄色（中等疲劳）
    private static final Color HIGH_FATIGUE_COLOR = Color.rgb(244, 67, 54);     // 红色（高疲劳）
    
    // 单元格大小
    private static final double CELL_SIZE = 30.0;
    private static final double CELL_SPACING = 2.0;
    
    private final LanguageManager languageManager;
    
    public FatigueHeatmapView() {
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 创建疲劳热力图
     * @param fatigueRecords 疲劳记录列表
     * @return JavaFX Node（VBox 包含标题和热力图）
     */
    public Node createChart(List<FatigueRecord> fatigueRecords) {
        VBox container = new VBox(10);
        container.setPadding(new Insets(10));
        container.getStyleClass().add("fatigue-heatmap-container");
        
        Label title = new Label(languageManager.getString("chart.title.fatigue.heatmap"));
        title.getStyleClass().add("label-16-bold");
        
        GridPane heatmap = createHeatmapGrid(fatigueRecords);
        heatmap.getStyleClass().add("fatigue-heatmap-grid");
        
        // 创建图例
        HBox legend = createLegend();
        
        container.getChildren().addAll(title, heatmap, legend);
        
        return container;
    }
    
    /**
     * 创建图例
     */
    private HBox createLegend() {
        HBox legend = new HBox(15);
        legend.setAlignment(Pos.CENTER);
        legend.setPadding(new Insets(10, 0, 0, 0));
        legend.getStyleClass().add("fatigue-heatmap-legend");
        
        // 低疲劳（绿色）
        HBox lowFatigueItem = createLegendItem(
            LOW_FATIGUE_COLOR,
            languageManager.getString("fatigue.level.low") + " (< " + (int)LOW_FATIGUE_THRESHOLD + ")"
        );
        
        // 中等疲劳（黄色）
        HBox moderateFatigueItem = createLegendItem(
            MODERATE_FATIGUE_COLOR,
            languageManager.getString("fatigue.level.medium") + " (" + (int)LOW_FATIGUE_THRESHOLD + "-" + (int)MODERATE_FATIGUE_THRESHOLD + ")"
        );
        
        // 高疲劳（红色）
        HBox highFatigueItem = createLegendItem(
            HIGH_FATIGUE_COLOR,
            languageManager.getString("fatigue.level.high") + " (≥ " + (int)MODERATE_FATIGUE_THRESHOLD + ")"
        );
        
        legend.getChildren().addAll(lowFatigueItem, moderateFatigueItem, highFatigueItem);
        
        return legend;
    }
    
    /**
     * 创建图例项
     */
    private HBox createLegendItem(Color color, String labelText) {
        HBox item = new HBox(8);
        item.setAlignment(Pos.CENTER_LEFT);
        
        // 颜色块
        Label colorBlock = new Label();
        colorBlock.setMinSize(20, 20);
        colorBlock.setMaxSize(20, 20);
        colorBlock.setPrefSize(20, 20);
        colorBlock.getStyleClass().add("fatigue-heatmap-legend-color");
        String colorHex = toHexString(color);
        colorBlock.setStyle(String.format(
            "-fx-background-color: %s !important; -fx-background-radius: 3px;",
            colorHex
        ));
        
        // 文字标签
        Label label = new Label(labelText);
        label.getStyleClass().add("fatigue-heatmap-legend-label");
        
        item.getChildren().addAll(colorBlock, label);
        
        return item;
    }
    
    /**
     * 创建热力图网格
     */
    private GridPane createHeatmapGrid(List<FatigueRecord> fatigueRecords) {
        GridPane grid = new GridPane();
        grid.setHgap(CELL_SPACING);
        grid.setVgap(CELL_SPACING);
        grid.setAlignment(Pos.CENTER);
        
        if (fatigueRecords == null || fatigueRecords.isEmpty()) {
            Label emptyLabel = new Label(languageManager.getString("chart.label.no.data"));
            grid.add(emptyLabel, 0, 0);
            return grid;
        }
        
        // 计算网格布局（每周 7 天）
        int weekCount = (fatigueRecords.size() + 6) / 7;
        int maxColumns = 7;
        
        int row = 0;
        int col = 0;
        
        for (FatigueRecord record : fatigueRecords) {
            Label cell = createHeatmapCell(record);
            grid.add(cell, col, row);
            
            col++;
            if (col >= maxColumns) {
                col = 0;
                row++;
            }
        }
        
        return grid;
    }
    
    /**
     * 创建热力图单元格
     */
    private Label createHeatmapCell(FatigueRecord record) {
        Label cell = new Label();
        cell.setMinSize(CELL_SIZE, CELL_SIZE);
        cell.setMaxSize(CELL_SIZE, CELL_SIZE);
        cell.setPrefSize(CELL_SIZE, CELL_SIZE);
        cell.setAlignment(Pos.CENTER);
        cell.getStyleClass().add("fatigue-heatmap-cell");
        
        double fatigueScore = record.getFatigueScore();
        Color cellColor = getColorForFatigue(fatigueScore);
        
        // 设置背景颜色（使用 !important 确保不被 CSS 覆盖）
        String colorHex = toHexString(cellColor);
        cell.setStyle(String.format(
            "-fx-background-color: %s !important; -fx-background-radius: 3px; -fx-text-fill: transparent;",
            colorHex
        ));
        
        // 添加 Tooltip
        Tooltip tooltip = new Tooltip();
        tooltip.setText(String.format(languageManager.getString("chart.tooltip.fatigue"),
            util.DateFormats.shortDate(record.getDate()),
            fatigueScore));
        Tooltip.install(cell, tooltip);
        
        return cell;
    }
    
    /**
     * 根据疲劳分数获取颜色
     */
    private Color getColorForFatigue(double fatigueScore) {
        if (fatigueScore < LOW_FATIGUE_THRESHOLD) {
            return LOW_FATIGUE_COLOR;
        } else if (fatigueScore < MODERATE_FATIGUE_THRESHOLD) {
            return MODERATE_FATIGUE_COLOR;
        } else {
            return HIGH_FATIGUE_COLOR;
        }
    }
    
    /**
     * 将 Color 转换为十六进制字符串
     */
    private String toHexString(Color color) {
        return String.format("#%02X%02X%02X",
            (int) (color.getRed() * 255),
            (int) (color.getGreen() * 255),
            (int) (color.getBlue() * 255));
    }
}


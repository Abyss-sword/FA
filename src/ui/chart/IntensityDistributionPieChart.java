package ui.chart;

import java.util.Map;
import javafx.scene.Node;
import javafx.scene.chart.PieChart;
import javafx.scene.paint.Color;
import service.StatisticsService.IntensityCategory;
import util.LanguageManager;

/**
 * 强度分布饼图
 * 展示轻/中/重训练强度占比
 */
public class IntensityDistributionPieChart {
    
    // 颜色定义
    private static final Color LIGHT_COLOR = Color.rgb(76, 175, 80);    // 绿色
    private static final Color MODERATE_COLOR = Color.rgb(255, 152, 0); // 橙色
    private static final Color HEAVY_COLOR = Color.rgb(244, 67, 54);     // 红色
    
    private final LanguageManager languageManager;
    
    public IntensityDistributionPieChart() {
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 创建强度分布饼图
     * @param distribution 强度分布映射
     * @return JavaFX Node（PieChart）
     */
    public Node createChart(Map<IntensityCategory, Integer> distribution) {
        PieChart pieChart = new PieChart();
        pieChart.setTitle(languageManager.getString("chart.title.intensity.distribution"));
        pieChart.setLabelsVisible(true);
        pieChart.setLegendVisible(true);
        pieChart.setAnimated(false);
        
        if (distribution == null || distribution.isEmpty()) {
            pieChart.setPrefSize(600, 400);
            return pieChart;
        }
        
        // 计算总数
        int total = distribution.values().stream()
                .mapToInt(Integer::intValue)
                .sum();
        
        if (total == 0) {
            pieChart.setPrefSize(600, 400);
            return pieChart;
        }
        
        // 创建饼图数据
        int lightCount = distribution.getOrDefault(IntensityCategory.LIGHT, 0);
        int moderateCount = distribution.getOrDefault(IntensityCategory.MODERATE, 0);
        int heavyCount = distribution.getOrDefault(IntensityCategory.HEAVY, 0);
        
        double lightPercentage = (lightCount * 100.0) / total;
        double moderatePercentage = (moderateCount * 100.0) / total;
        double heavyPercentage = (heavyCount * 100.0) / total;
        
        String lightLabel = languageManager.getString("intensity.zone.light");
        String moderateLabel = languageManager.getString("intensity.zone.medium");
        String heavyLabel = languageManager.getString("intensity.zone.heavy");
        
        PieChart.Data lightData = new PieChart.Data(
            String.format("%s (%.1f%%)", lightLabel, lightPercentage), 
            lightCount
        );
        PieChart.Data moderateData = new PieChart.Data(
            String.format("%s (%.1f%%)", moderateLabel, moderatePercentage), 
            moderateCount
        );
        PieChart.Data heavyData = new PieChart.Data(
            String.format("%s (%.1f%%)", heavyLabel, heavyPercentage), 
            heavyCount
        );
        
        pieChart.getData().add(lightData);
        pieChart.getData().add(moderateData);
        pieChart.getData().add(heavyData);
        
        // 设置颜色
        lightData.getNode().setStyle("-fx-pie-color: " + toHexString(LIGHT_COLOR) + ";");
        moderateData.getNode().setStyle("-fx-pie-color: " + toHexString(MODERATE_COLOR) + ";");
        heavyData.getNode().setStyle("-fx-pie-color: " + toHexString(HEAVY_COLOR) + ";");
        
        pieChart.setPrefSize(600, 400);
        
        return pieChart;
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


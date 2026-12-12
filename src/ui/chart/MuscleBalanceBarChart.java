package ui.chart;

import java.util.Map;
import javafx.scene.Node;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import model.MuscleGroup;
import util.LanguageManager;

/**
 * 肌肉群平衡柱状图
 * 用于分析肌群是否失衡
 */
public class MuscleBalanceBarChart {
    
    private final LanguageManager languageManager;
    
    public MuscleBalanceBarChart() {
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 创建肌肉群平衡柱状图
     * @param volumeMap 肌肉群训练量映射
     * @return JavaFX Node（BarChart）
     */
    public Node createChart(Map<MuscleGroup, Double> volumeMap) {
        CategoryAxis xAxis = new CategoryAxis();
        xAxis.setLabel(languageManager.getString("chart.label.muscle.group"));
        
        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel(languageManager.getString("chart.label.volume"));
        yAxis.setAutoRanging(true);
        
        BarChart<String, Number> barChart = new BarChart<>(xAxis, yAxis);
        barChart.setTitle(languageManager.getString("chart.title.muscle.balance"));
        barChart.setLegendVisible(false);
        barChart.setAnimated(false);
        
        if (volumeMap == null || volumeMap.isEmpty()) {
            barChart.setTitle(languageManager.getString("chart.title.muscle.balance.empty"));
            barChart.setPrefSize(800, 400);
            return barChart;
        }
        
        // 创建数据系列
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        series.setName(languageManager.getString("chart.label.volume"));
        
        // 添加数据
        for (Map.Entry<MuscleGroup, Double> entry : volumeMap.entrySet()) {
            MuscleGroup group = entry.getKey();
            Double volume = entry.getValue();
            
            if (volume > 0) {  // 只显示有训练量的肌肉群
                String groupName = group.getDescription();
                XYChart.Data<String, Number> data = new XYChart.Data<>(groupName, volume);
                series.getData().add(data);
            }
        }
        
        if (series.getData().isEmpty()) {
            barChart.setPrefSize(800, 400);
            return barChart;
        }
        
        barChart.getData().add(series);
        barChart.setPrefSize(800, 400);
        
        return barChart;
    }
}


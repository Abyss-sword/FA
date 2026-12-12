package ui.dashboard;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import model.FatigueRecord;
import model.TrainingPlan;
import service.ChartDataService;
import service.StatisticsService.IntensityCategory;
import service.StatisticsService.RollingAverageData;
import ui.chart.FatigueHeatmapView;
import ui.chart.IntensityDistributionPieChart;
import ui.chart.MuscleBalanceBarChart;
import ui.chart.ProgressRollingAverageChart;
import ui.chart.VolumeTrendChart;
import util.LanguageManager;
import java.util.List;
import java.util.Map;

/**
 * 数据分析仪表板
 * 组合所有图表组件，提供完整的训练分析视图
 */
public class AnalyticsDashboard {
    
    private final ChartDataService chartDataService;
    private final VolumeTrendChart volumeTrendChart;
    private final IntensityDistributionPieChart intensityChart;
    private final MuscleBalanceBarChart muscleBalanceChart;
    private final ProgressRollingAverageChart rollingAverageChart;
    private final FatigueHeatmapView fatigueHeatmap;
    private final LanguageManager languageManager;
    
    public AnalyticsDashboard() {
        this.chartDataService = new ChartDataService();
        this.volumeTrendChart = new VolumeTrendChart();
        this.intensityChart = new IntensityDistributionPieChart();
        this.muscleBalanceChart = new MuscleBalanceBarChart();
        this.rollingAverageChart = new ProgressRollingAverageChart();
        this.fatigueHeatmap = new FatigueHeatmapView();
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 创建完整的分析仪表板
     * @param plan 训练计划
     * @return JavaFX Node（包含所有图表的滚动面板）
     */
    public Node createDashboard(TrainingPlan plan) {
        VBox mainContainer = new VBox(20);
        mainContainer.setPadding(new Insets(20));
        
        // 第一行：训练量趋势 + 强度分布
        HBox row1 = createRow1(plan);
        mainContainer.getChildren().add(row1);
        
        // 第二行：肌肉平衡 + 进度滚动平均
        HBox row2 = createRow2(plan);
        mainContainer.getChildren().add(row2);
        
        // 第三行：疲劳热力图
        Node fatigueNode = createRow3(plan);
        mainContainer.getChildren().add(fatigueNode);
        
        // 创建滚动面板
        ScrollPane scrollPane = new ScrollPane(mainContainer);
        scrollPane.setFitToWidth(true);
        scrollPane.setFitToHeight(false); // 设置为 false 以启用垂直滚动
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.setPannable(false); // 禁用拖拽，使用滚动条
        
        return scrollPane;
    }
    
    /**
     * 创建第一行：训练量趋势 + 强度分布
     */
    private HBox createRow1(TrainingPlan plan) {
        HBox row = new HBox(20);
        row.setAlignment(Pos.CENTER);
        
        // 训练量趋势图
        List<ChartDataService.VolumeDataPoint> volumeData = chartDataService.getVolumeTrendData(plan);
        Node volumeChart = volumeTrendChart.createChart(volumeData);
        TitledPane volumePane = createTitledPane(languageManager.getString("chart.title.volume.trend"), volumeChart);
        
        // 强度分布图
        Map<IntensityCategory, Integer> intensityData = chartDataService.getIntensityDistributionData(plan);
        Node intensityChartNode = intensityChart.createChart(intensityData);
        TitledPane intensityPane = createTitledPane(languageManager.getString("chart.title.intensity.distribution"), intensityChartNode);
        
        row.getChildren().addAll(volumePane, intensityPane);
        
        return row;
    }
    
    /**
     * 创建第二行：肌肉平衡 + 进度滚动平均
     */
    private HBox createRow2(TrainingPlan plan) {
        HBox row = new HBox(20);
        row.setAlignment(Pos.CENTER);
        
        // 肌肉平衡图
        Map<model.MuscleGroup, Double> muscleData = chartDataService.getMuscleBalanceData(plan);
        Node muscleChart = muscleBalanceChart.createChart(muscleData);
        TitledPane musclePane = createTitledPane(languageManager.getString("chart.title.muscle.balance"), muscleChart);
        
        // 滚动平均图
        List<RollingAverageData> rollingData = chartDataService.getRollingAverageData(plan);
        Node rollingChart = rollingAverageChart.createChart(rollingData);
        TitledPane rollingPane = createTitledPane(languageManager.getString("chart.title.progress.rolling"), rollingChart);
        
        row.getChildren().addAll(musclePane, rollingPane);
        
        return row;
    }
    
    /**
     * 创建第三行：疲劳热力图
     */
    private Node createRow3(TrainingPlan plan) {
        List<FatigueRecord> fatigueData = chartDataService.getFatigueData(plan);
        Node fatigueChart = fatigueHeatmap.createChart(fatigueData);
        return createTitledPane(languageManager.getString("chart.title.fatigue.heatmap"), fatigueChart);
    }
    
    /**
     * 创建带标题的面板
     */
    private TitledPane createTitledPane(String title, Node content) {
        TitledPane pane = new TitledPane(title, content);
        pane.setCollapsible(false);
        pane.setExpanded(true);
        pane.getStyleClass().add("label-14");
        return pane;
    }
}


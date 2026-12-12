package ui;

import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javafx.scene.Node;
import javafx.scene.web.WebView;
import util.LanguageManager;
import util.ReportHtmlConverter;
import util.UIStyleManager;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 分析结果面板（从 MainView 抽出的独立组件）。
 *
 * <p>负责：
 * <ul>
 *   <li>展示报告 HTML 的 WebView；</li>
 *   <li>在后台线程生成报告文本，完成后回到 FX 线程转 HTML 并显示（不阻塞界面）；</li>
 *   <li>保存当前报告内容与类型，供“导出当前报告”使用；</li>
 *   <li>报告类型的中文/英文名称（用于导出文件名）。</li>
 * </ul>
 */
public final class AnalysisResultPane {

    private final WebView webView = new WebView();
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private String currentHtmlReport = "";
    private String currentReportType = "";
    /** 报告渲染完成回调（隐藏加载态；不参与业务判断）。 */
    private Runnable onReportRendered;

    public AnalysisResultPane() {
        webView.getEngine().getLoadWorker().stateProperty().addListener((obs, oldState, newState) -> {
            if (newState == Worker.State.SUCCEEDED) {
                fitHeightToContent();
            }
        });
        webView.widthProperty().addListener((obs, oldWidth, newWidth) -> fitHeightToContent());
    }

    /** 报告不再在 WebView 内部滚动：按正文高度撑开，交给外层页面滚动。 */
    private void fitHeightToContent() {
        Platform.runLater(() -> {
            try {
                Object result = webView.getEngine().executeScript(
                        "(function(){var b=document.body;var d=document.documentElement;"
                                + "return Math.max(b?b.scrollHeight:0,d?d.scrollHeight:0);})()");
                if (result instanceof Number number) {
                    double height = Math.max(220, number.doubleValue() + 4);
                    if (Math.abs(webView.getPrefHeight() - height) > 2) {
                        webView.setPrefHeight(height);
                        webView.setMinHeight(height);
                        webView.setMaxHeight(height);
                    }
                }
            } catch (Exception ignored) {
                // WebView 尚未加载完成时忽略
            }
        });
    }

    /** WebView 节点，供宿主放入布局。 */
    public Node getView() {
        return webView;
    }

    /** 应用 WebView 外观配置（禁用右键菜单、1.0 缩放、初始空白页跟随主题）。 */
    public void configureWebView() {
        webView.setContextMenuEnabled(false);
        webView.setZoom(1.0);
        loadHtml(initialHtml());
    }

    /**
     * 后台生成报告并显示。
     *
     * @param generator 报告文本生成器（在后台线程执行）
     * @param reportType 报告类型（用于导出文件名）
     * @param onError 失败回调（接收错误信息）
     */
    public void showReportAsync(Supplier<String> generator, String reportType, Consumer<String> onError) {
        loadHtml(loadingHtml());
        Task<String> task = new Task<>() {
            @Override
            protected String call() {
                return generator.get();
            }
        };
        task.setOnSucceeded(event -> {
            String reportText = task.getValue();
            String htmlReport;
            try {
                htmlReport = ReportHtmlConverter.convertToHtml(reportText);
            } catch (Throwable conversionError) {
                // 旧包/精简包可能缺少转换器，仍然让用户能读到报告纯文本
                util.AppLog.error("报告 HTML 转换失败，回退为纯文本视图", conversionError);
                htmlReport = plainReportHtml(reportText);
            }
            currentHtmlReport = htmlReport;
            currentReportType = reportType;
            loadHtml(themedHtml(htmlReport));
            if (onReportRendered != null) {
                Platform.runLater(onReportRendered);
            }
        });
        task.setOnFailed(event -> {
            Throwable error = task.getException();
            onError.accept(error == null ? "" : error.getMessage());
        });
        Thread thread = new Thread(task, "fitness-analyzer-report");
        thread.setDaemon(true);
        thread.start();
    }

    /** 注册报告渲染完成回调（可选）；只用于 UI 状态收敛。 */
    public void setOnReportRendered(Runnable onReportRendered) {
        this.onReportRendered = onReportRendered;
    }

    /** 直接渲染一份已有报告文本（存档查看使用，与当前报告同一套版式）。 */
    public void showReportText(String textReport) {
        String htmlReport;
        try {
            htmlReport = ReportHtmlConverter.convertToHtml(textReport);
        } catch (Throwable conversionError) {
            util.AppLog.error("存档报告 HTML 转换失败，回退为纯文本视图", conversionError);
            htmlReport = plainReportHtml(textReport);
        }
        currentHtmlReport = htmlReport;
        currentReportType = "archive";
        loadHtml(themedHtml(htmlReport));
    }

    /** 主题切换后重新给当前报告/占位页上色（夜间模式为深色）。 */
    public void applyTheme() {
        if (hasReport()) {
            webView.getEngine().loadContent(themedHtml(currentHtmlReport));
        } else {
            webView.getEngine().loadContent(initialHtml(), "text/html; charset=UTF-8");
        }
    }

    /**
     * 3.2.1：用 UTF-8 临时文件加载报告，避开 WebView loadContent 的默认编码陷阱。
     * 文件只写入本地数据目录的 cache/report，随下次加载覆盖，不联网。
     */
    private void loadHtml(String html) {
        try {
            Path dir = util.StoragePaths.dataDir().resolve("cache").resolve("report");
            Files.createDirectories(dir);
            Path file = dir.resolve("report-preview.html");
            Files.writeString(file, html == null ? "" : html, StandardCharsets.UTF_8);
            webView.getEngine().load(file.toUri().toString());
        } catch (Exception failure) {
            util.AppLog.warn("报告预览文件写入失败，回退到 loadContent：" + failure.getMessage());
            webView.getEngine().loadContent(html == null ? "" : html);
        }
    }

    private String injectHead(String html, String extra) {
        int headEnd = html.toLowerCase().lastIndexOf("</head>");
        if (headEnd >= 0) {
            return html.substring(0, headEnd) + extra + html.substring(headEnd);
        }
        return extra + html;
    }

    private boolean isNightMode() {
        return UIStyleManager.getInstance().getCurrentStyle() != UIStyleManager.UIStyle.DAY_MODE;
    }

    private record Palette(String bg, String text, String muted, String card, String border,
                           String accent) {
    }

    private Palette palette() {
        return switch (UIStyleManager.getInstance().getCurrentStyle()) {
            case COOL_TONE -> new Palette("#223247", "#f4f8ff", "#bccbde", "#2b3e55", "#4a617d", "#9ac5ff");
            case WARM_TONE -> new Palette("#33271e", "#fff7ee", "#d8c5ae", "#403126", "#6a5540", "#f7c183");
            case NIGHT_MODE -> new Palette("#12161b", "#eef2f7", "#95a1b2", "#1a2027", "#2b343f", "#7bdcb5");
            default -> new Palette("#f1ede6", "#2a251f", "#69635a", "#fbf8f2", "#dcd4c7", "#326b55");
        };
    }

    /** 空白初始页：白天白底、夜间深色底，避免 WebView 默认白屏。 */
    private String initialHtml() {
        Palette p = palette();
        return "<html><head><style>html,body{margin:0;padding:0;background:" + p.bg()
                + ";color:" + p.text() + ";}</style></head><body></body></html>";
    }

    private String loadingHtml() {
        Palette p = palette();
        return "<html><head><style>html,body{background:" + p.bg() + ";color:" + p.muted()
                + ";font-family:'Microsoft YaHei UI','Segoe UI Variable','Segoe UI',sans-serif;}"
                + "p{padding:24px;}</style></head><body><p>"
                + languageManager.getString("analysis.working") + "</p></body></html>";
    }

    /** 夜间模式给报告 HTML 注入深色覆盖样式；白天原样返回。 */
    private String themedHtml(String html) {
        if (html == null || html.isEmpty()) {
            return "";
        }
        String noScroll = "<style>html,body{overflow:hidden !important;}</style>";
        if (!isNightMode()) {
            return injectHead(html, noScroll);
        }
        Palette p = palette();
        String darkStyle = "<style>"
                + "html,body{overflow:hidden !important;}"
                + "html,body{background:" + p.bg() + " !important;color:" + p.text() + " !important;}"
                + "body{background-image:none !important;}"
                + ".report-container{background:" + p.card() + " !important;color:" + p.text()
                + " !important;box-shadow:none !important;}"
                + ".report-container *{color:" + p.text() + " !important;}"
                + ".report-container .report-section{background:" + p.card() + " !important;border-color:"
                + p.border() + " !important;}"
                + ".report-container .report-title{color:" + p.text() + " !important;}"
                + ".report-container .report-header{border-color:" + p.border() + " !important;}"
                + ".report-container .report-eyebrow{color:" + p.accent() + " !important;}"
                + ".report-container .meta-chip{background:" + p.card() + " !important;border-color:"
                + p.border() + " !important;color:" + p.text() + " !important;}"
                + ".report-container .info-line{border-color:" + p.border() + " !important;}"
                + ".report-container .term{background:" + p.card() + " !important;border-color:"
                + p.border() + " !important;color:" + p.accent() + " !important;}"
                + ".report-container .term-link{color:" + p.accent() + " !important;border-color:"
                + p.accent() + " !important;background:" + p.card() + " !important;}"
                + ".report-container .term-panel{background:" + p.card() + " !important;border-color:"
                + p.border() + " !important;color:" + p.text() + " !important;}"
                + ".report-container .section-title{color:" + p.text() + " !important;background:"
                + p.bg() + " !important;border-color:" + p.border() + " !important;"
                + "border-left:5px solid " + p.accent() + " !important;}"
                + ".report-container .section-content{background:" + p.card() + " !important;}"
                + ".report-container table,.report-container th,.report-container td{background:transparent !important;border-color:"
                + p.border() + " !important;}"
                + ".report-container pre,.report-container code{background:" + p.card() + " !important;color:"
                + p.text() + " !important;}"
                + ".report-container .highlight,.report-container .warning,.report-container .success,"
                + ".report-container .info,.report-container .advice-item,.report-container .text-block,"
                + ".report-container .metric-item,.report-container .metric-value{background:"
                + p.card() + " !important;color:" + p.text() + " !important;border-color:" + p.border() + " !important;}"
                + ".report-container .info,.report-container .advice-item,.report-container .text-block{padding:14px 16px;"
                + "border-radius:8px;}"
                + "</style>";
        int headEnd = html.toLowerCase().lastIndexOf("</head>");
        if (headEnd >= 0) {
            return html.substring(0, headEnd) + darkStyle + html.substring(headEnd);
        }
        return html.replaceFirst("(?i)<body[^>]*>", "<head>" + darkStyle + "</head><body>");
    }

    /** 转换器不可用时的纯文本报告回退；保证深色主题下仍可阅读。 */
    private String plainReportHtml(String text) {
        Palette p = palette();
        String escaped = text == null ? "" : text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
        return "<html><head><style>"
                + "html,body{margin:0;padding:0;background:" + p.bg() + ";color:" + p.text() + ";"
                + "font-family:'Microsoft YaHei UI','Segoe UI Variable','Segoe UI',sans-serif;}"
                + ".wrap{padding:24px;max-width:960px;}"
                + "pre{white-space:pre-wrap;word-break:break-word;font-size:13px;line-height:1.75;"
                + "background:" + p.card() + ";border:1px solid " + p.border() + ";border-radius:10px;padding:18px;}"
                + "</style></head><body><div class='wrap'><pre>" + escaped + "</pre></div></body></html>";
    }

    /** 是否已有可导出的报告。 */
    public boolean hasReport() {
        return currentHtmlReport != null && !currentHtmlReport.trim().isEmpty();
    }

    /** 当前报告 HTML 内容。 */
    public String getCurrentHtmlReport() {
        return currentHtmlReport;
    }

    /** 当前报告类型对应的本地化名称（用于导出文件名）。 */
    public String getReportTypeName() {
        return switch (currentReportType) {
            case "full_report" -> languageManager.getString("btn.full.report").replaceAll("[📊]", "").trim();
            case "score" -> languageManager.getString("btn.plan.score").replaceAll("[⭐]", "").trim();
            case "fatigue" -> languageManager.getString("btn.fatigue.assessment").replaceAll("[😴]", "").trim();
            case "progress" -> languageManager.getString("btn.progress.analysis").replaceAll("[📈]", "").trim();
            case "suggestion" -> languageManager.getString("btn.training.suggestion").replaceAll("[💡]", "").trim();
            case "risk" -> languageManager.getString("btn.injury.risk").replaceAll("[⚠️]", "").trim();
            case "intensity" -> languageManager.getString("btn.intensity.analysis").replaceAll("[💪]", "").trim();
            case "weekly_summary" -> languageManager.getString("button.weekly.summary");
            case "ai_analysis" -> languageManager.getString("button.ai.analysis");
            default -> "Report";
        };
    }
}

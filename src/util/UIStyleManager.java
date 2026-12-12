package util;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Scene;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * UI风格管理器
 * 管理应用的主题风格切换
 */
public class UIStyleManager {
    
    private static UIStyleManager instance;
    
    /**
     * UI风格枚举
     */
    public enum UIStyle {
        COOL_TONE("cool-tone", "ui.style.cool.tone"),
        WARM_TONE("warm-tone", "ui.style.warm.tone"),
        DAY_MODE("day-mode", "ui.style.day.mode"),
        NIGHT_MODE("night-mode", "ui.style.night.mode");
        
        private final String cssFileName;
        private final String displayKey;
        
        UIStyle(String cssFileName, String displayKey) {
            this.cssFileName = cssFileName;
            this.displayKey = displayKey;
        }
        
        public String getCssFileName() {
            return cssFileName;
        }
        
        public String getDisplayKey() {
            return displayKey;
        }

        public String getThemeClass() {
            return switch (this) {
                case COOL_TONE -> "theme-cool";
                case WARM_TONE -> "theme-warm";
                case DAY_MODE -> "theme-day";
                case NIGHT_MODE -> "theme-night";
            };
        }
    }
    
    private final ObjectProperty<UIStyle> currentStyle = new SimpleObjectProperty<>(UIStyle.DAY_MODE);
    private Scene mainScene;
    private static final String STYLE_PREF_FILE = "ui_style_pref.properties";
    
    /**
     * 获取主场景（用于对话框等获取样式）
     */
    public Scene getMainScene() {
        return mainScene;
    }
    
    private UIStyleManager() {
        // 加载保存的风格偏好
        loadStylePreference();
    }
    
    /**
     * 获取单例实例
     */
    public static UIStyleManager getInstance() {
        if (instance == null) {
            instance = new UIStyleManager();
        }
        return instance;
    }
    
    /**
     * 设置主场景（用于应用样式）
     */
    public void setMainScene(Scene scene) {
        this.mainScene = scene;
        // 应用当前风格
        applyStyle(currentStyle.get());
    }
    
    /**
     * 获取当前风格
     */
    public UIStyle getCurrentStyle() {
        return currentStyle.get();
    }
    
    /**
     * 设置当前风格
     */
    public void setCurrentStyle(UIStyle style) {
        if (style != null && style != currentStyle.get()) {
            currentStyle.set(style);
            applyStyle(style);
            saveStylePreference(style);
        }
    }
    
    /**
     * 获取当前风格属性（用于绑定）
     */
    public ObjectProperty<UIStyle> currentStyleProperty() {
        return currentStyle;
    }
    
    /**
     * 应用指定风格
     */
    private void applyStyle(UIStyle style) {
        if (mainScene == null) {
            return;
        }

        // 夜间模式通过根节点 style class 限定样式作用域（替代大量 !important）
        javafx.scene.Parent styleRoot = mainScene.getRoot();
        if (styleRoot != null) {
            styleRoot.getStyleClass().remove("night-mode");
            // 2026 视觉系统：每套主题只改 token，保留各自冷暖气质
            styleRoot.getStyleClass().removeAll("theme-cool", "theme-warm", "theme-day", "theme-night");
            styleRoot.getStyleClass().add(style.getThemeClass());
        }

        // 清除所有现有样式
        mainScene.getStylesheets().clear();
        
        // 加载基础样式
        try {
            java.net.URL baseCssUrl = getClass().getResource("/ui/styles.css");
            if (baseCssUrl == null) {
                baseCssUrl = getClass().getResource("ui/styles.css");
            }
            if (baseCssUrl == null) {
                File baseCssFile = new File("src/ui/styles.css");
                if (baseCssFile.exists()) {
                    baseCssUrl = baseCssFile.toURI().toURL();
                }
            }
            if (baseCssUrl != null) {
                String baseCssUrlStr = baseCssUrl.toExternalForm();
                mainScene.getStylesheets().add(baseCssUrlStr);
                AppLog.info("加载基础样式: " + baseCssUrlStr);
            } else {
                AppLog.warn("警告: 无法找到基础样式文件");
            }
            
            // 加载风格特定样式
            String styleCssPath = "/ui/styles_" + style.getCssFileName() + ".css";
            java.net.URL styleCssUrl = getClass().getResource(styleCssPath);
            if (styleCssUrl == null) {
                styleCssUrl = getClass().getResource("ui/styles_" + style.getCssFileName() + ".css");
            }
            if (styleCssUrl == null) {
                File styleCssFile = new File("src/ui/styles_" + style.getCssFileName() + ".css");
                if (styleCssFile.exists()) {
                    styleCssUrl = styleCssFile.toURI().toURL();
                }
            }
            if (styleCssUrl != null) {
                String styleCssUrlStr = styleCssUrl.toExternalForm();
                mainScene.getStylesheets().add(styleCssUrlStr);
                AppLog.info("加载风格样式: " + styleCssUrlStr);
            } else {
                AppLog.warn("警告: 无法找到风格样式文件: " + styleCssPath);
            }
            
            // 2026 视觉重构：最后加载，统一覆盖各主题的旧样式
            try {
                java.net.URL redesignUrl = getClass().getResource("/ui/styles_redesign.css");
                if (redesignUrl == null) {
                    redesignUrl = getClass().getResource("ui/styles_redesign.css");
                }
                if (redesignUrl == null) {
                    File redesignFile = new File("src/ui/styles_redesign.css");
                    if (redesignFile.exists()) {
                        redesignUrl = redesignFile.toURI().toURL();
                    }
                }
                if (redesignUrl != null) {
                    mainScene.getStylesheets().add(redesignUrl.toExternalForm());
                }
            } catch (Exception redesignError) {
                AppLog.warn("加载视觉重构样式失败: " + redesignError.getMessage());
            }

            // 3.0 设计系统（M1-01/02）：token 与组件样式最后加载，保证 .fa-* 组件类优先级；
            // 只新增样式表，不改动任何现有选择器。
            appendStylesheet(mainScene.getStylesheets(), "styles_tokens.css");
            appendStylesheet(mainScene.getStylesheets(), "styles_components.css");
            // 3.2 Design System 2.0：语义别名 + 壳层/页面组件样式，最后加载以便覆盖旧规则
            appendStylesheet(mainScene.getStylesheets(), "styles_v2.css");

            // 已打开的对话框/图表窗口同步切换主题（重设样式表）
            refreshOpenWindows();

            AppLog.info("成功应用UI风格: " + style.name() + ", 当前样式表数量: " + mainScene.getStylesheets().size());
        } catch (Exception e) {
            AppLog.warn("应用UI风格失败: " + e.getMessage());
            util.AppLog.error(e.getMessage(), e);
        }
    }
    
    /**
     * 追加 src/ui 下的样式表（token/组件样式共用）。
     *
     * <p>查找顺序与既有样式表一致：classpath 绝对路径 → 相对路径 → 源码目录回退；
     * 找不到时只记录警告，不影响应用启动（dev 与 Fat JAR 两种运行方式都能命中）。
     */
    private void appendStylesheet(javafx.collections.ObservableList<String> stylesheets, String fileName) {
        try {
            java.net.URL url = getClass().getResource("/ui/" + fileName);
            if (url == null) {
                url = getClass().getResource("ui/" + fileName);
            }
            if (url == null) {
                File file = new File("src/ui/" + fileName);
                if (file.exists()) {
                    url = file.toURI().toURL();
                }
            }
            if (url != null) {
                stylesheets.add(url.toExternalForm());
                AppLog.info("加载样式: " + url.toExternalForm());
            } else {
                AppLog.warn("警告: 无法找到样式文件: " + fileName);
            }
        } catch (Exception e) {
            AppLog.warn("加载样式失败 " + fileName + ": " + e.getMessage());
        }
    }

    /** 把主场景当前样式表同步到所有已打开窗口/对话框。 */
    private void refreshOpenWindows() {
        javafx.collections.ObservableList<String> stylesheets = mainScene.getStylesheets();
        for (javafx.stage.Window window : javafx.stage.Window.getWindows()) {
            javafx.scene.Scene scene = window.getScene();
            if (scene != null && scene != mainScene) {
                scene.getStylesheets().setAll(stylesheets);
                javafx.scene.Parent otherRoot = scene.getRoot();
                if (otherRoot != null) {
                    otherRoot.getStyleClass().remove("night-mode");
                    otherRoot.getStyleClass().removeAll("theme-cool", "theme-warm", "theme-day", "theme-night");
                    if (mainScene.getRoot() != null) {
                        for (String cls : new String[]{"theme-cool", "theme-warm", "theme-day", "theme-night"}) {
                            if (mainScene.getRoot().getStyleClass().contains(cls)) {
                                otherRoot.getStyleClass().add(cls);
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 样式偏好文件位置：优先放在应用数据目录（%APPDATA%\FitnessAnalyzer），
     * 兼容旧版放在当前工作目录的 ui_style_pref.properties。
     */
    private File resolveStylePreferenceFile(boolean forWrite) {
        try {
            Path dataDir = StoragePaths.dataDir();
            Files.createDirectories(dataDir);
            File dataFile = dataDir.resolve(STYLE_PREF_FILE).toFile();
            if (!forWrite && !dataFile.exists()) {
                File legacy = new File(STYLE_PREF_FILE);
                if (legacy.exists()) {
                    return legacy;
                }
            }
            return dataFile;
        } catch (Exception e) {
            return new File(STYLE_PREF_FILE);
        }
    }

    /**
     * 保存风格偏好到文件
     */
    private void saveStylePreference(UIStyle style) {
        try {
            Properties props = new Properties();
            props.setProperty("ui.style", style.name());
            File file = resolveStylePreferenceFile(true);
            try (FileOutputStream fos = new FileOutputStream(file)) {
                props.store(fos, "UI Style Preference");
            }
        } catch (IOException e) {
            AppLog.warn("保存风格偏好失败: " + e.getMessage());
        }
    }
    
    /**
     * 从文件加载风格偏好
     */
    private void loadStylePreference() {
        try {
            File file = resolveStylePreferenceFile(false);
            if (file.exists()) {
                Properties props = new Properties();
                try (FileInputStream fis = new FileInputStream(file)) {
                    props.load(fis);
                    String styleName = props.getProperty("ui.style");
                    if (styleName != null) {
                        try {
                            UIStyle style = UIStyle.valueOf(styleName);
                            currentStyle.set(style);
                        } catch (IllegalArgumentException e) {
                            // 使用默认风格
                        }
                    }
                }
            }
        } catch (IOException e) {
            AppLog.warn("加载风格偏好失败: " + e.getMessage());
        }
    }
    
    /**
     * 获取当前风格的CSS文件URL（用于对话框等）
     */
    public String getCurrentStyleCssUrl() {
        try {
            String styleCssPath = "/ui/styles_" + currentStyle.get().getCssFileName() + ".css";
            java.net.URL styleCssUrl = getClass().getResource(styleCssPath);
            if (styleCssUrl == null) {
                styleCssUrl = getClass().getResource("ui/styles_" + currentStyle.get().getCssFileName() + ".css");
            }
            if (styleCssUrl == null) {
                File styleCssFile = new File("src/ui/styles_" + currentStyle.get().getCssFileName() + ".css");
                if (styleCssFile.exists()) {
                    styleCssUrl = styleCssFile.toURI().toURL();
                }
            }
            if (styleCssUrl != null) {
                return styleCssUrl.toExternalForm();
            }
        } catch (Exception e) {
            AppLog.warn("获取风格CSS URL失败: " + e.getMessage());
        }
        return null;
    }
}


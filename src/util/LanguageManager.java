package util;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.property.SimpleStringProperty;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.PropertyResourceBundle;
import java.util.ResourceBundle;

/**
 * 语言管理器
 * 负责管理应用程序的语言切换和资源加载
 */
public class LanguageManager {
    
    public enum Language {
        CHINESE("zh_CN", "中文 (简体)"),
        ENGLISH("en_US", "English");
        
        private final String localeCode;
        private final String displayName;
        
        Language(String localeCode, String displayName) {
            this.localeCode = localeCode;
            this.displayName = displayName;
        }
        
        public String getLocaleCode() {
            return localeCode;
        }
        
        public String getDisplayName() {
            return displayName;
        }
        
        public Locale getLocale() {
            // 将zh_CN格式转换为zh-CN格式（Locale.forLanguageTag需要）
            String localeTag = localeCode.replace("_", "-");
            return Locale.forLanguageTag(localeTag);
        }
    }
    
    private static LanguageManager instance;
    private ObjectProperty<Language> currentLanguage;
    private ResourceBundle resourceBundle;
    
    /** 语言偏好键（AppPreferences）。 */
    public static final String LANGUAGE_PREF_KEY = "ui.language";

    private LanguageManager() {
        Language saved = loadSavedLanguage();
        currentLanguage = new SimpleObjectProperty<>(saved);
        loadResourceBundle(saved);
        applyLocale(saved);
    }

    private static Language loadSavedLanguage() {
        String code = AppPreferences.getString(LANGUAGE_PREF_KEY, "zh_CN");
        for (Language language : Language.values()) {
            if (language.getLocaleCode().equalsIgnoreCase(code)) {
                return language;
            }
        }
        return Language.CHINESE;
    }

    private static void applyLocale(Language language) {
        Locale.setDefault(Locale.Category.FORMAT, language.getLocale());
        Locale.setDefault(Locale.Category.DISPLAY, language.getLocale());
    }
    
    /**
     * 获取单例实例
     */
    public static LanguageManager getInstance() {
        if (instance == null) {
            instance = new LanguageManager();
        }
        return instance;
    }

    /** 仅测试：重置单例，使语言偏好重新从磁盘加载。 */
    public static void resetForTesting() {
        instance = null;
    }
    
    /**
     * 获取当前语言
     */
    public Language getCurrentLanguage() {
        return currentLanguage.get();
    }
    
    /**
     * 获取当前语言属性
     */
    public ObjectProperty<Language> currentLanguageProperty() {
        return currentLanguage;
    }
    
    /**
     * 设置当前语言
     */
    public void setCurrentLanguage(Language language) {
        if (language != null && language != currentLanguage.get()) {
            // 先加载资源文件，然后再设置currentLanguage（这样监听器触发时资源文件已经是新语言的了）
            loadResourceBundle(language);
            // 设置默认Locale以支持DatePicker等控件的本地化，以及ButtonType按钮文本的本地化
            applyLocale(language);
            currentLanguage.set(language);
            AppPreferences.setString(LANGUAGE_PREF_KEY, language.getLocaleCode());
        }
    }
    
    /**
     * 加载资源包
     */
    private void loadResourceBundle(Language language) {
        String resourceName = "messages_" + language.getLocaleCode() + ".properties";
        
        // 方法1: 尝试从classpath加载（使用getResourceAsStream）
        try {
            InputStream inputStream = LanguageManager.class.getClassLoader().getResourceAsStream(resourceName);
            if (inputStream != null) {
                try (InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
                    resourceBundle = new PropertyResourceBundle(reader);
                    AppLog.info("成功从classpath加载资源文件: " + resourceName);
                    return;
                }
            }
        } catch (Exception e) {
            AppLog.warn("从classpath加载资源文件失败 (" + resourceName + "): " + e.getMessage());
        }
        
        // 方法2: 尝试从文件系统加载（开发环境备用方案）
        try {
            // 尝试从src目录读取（开发环境）
            java.io.File srcFile = new java.io.File("src/" + resourceName);
            if (srcFile.exists() && srcFile.isFile()) {
                try (InputStream inputStream = new java.io.FileInputStream(srcFile);
                     InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
                    resourceBundle = new PropertyResourceBundle(reader);
                    AppLog.info("成功从文件系统加载资源文件: " + resourceName);
                    return;
                }
            }
        } catch (Exception e) {
            AppLog.warn("从文件系统加载资源文件失败 (" + resourceName + "): " + e.getMessage());
        }
        
        // 方法3: 尝试使用ResourceBundle.getBundle（标准方法）
        try {
            Locale locale = language.getLocale();
            resourceBundle = ResourceBundle.getBundle("messages", locale, 
                LanguageManager.class.getClassLoader());
            AppLog.info("使用ResourceBundle.getBundle成功加载资源文件: " + resourceName);
            return;
        } catch (MissingResourceException e) {
            AppLog.warn("使用ResourceBundle.getBundle加载资源文件失败: " + e.getMessage());
        }
        
        // 方法4: 尝试使用默认的ResourceBundle.getBundle方法
        try {
            Locale locale = language.getLocale();
            resourceBundle = ResourceBundle.getBundle("messages", locale);
            AppLog.info("使用默认ResourceBundle.getBundle成功加载资源文件: " + resourceName);
            return;
        } catch (MissingResourceException e) {
            AppLog.warn("使用默认方法加载资源文件失败: " + e.getMessage());
        }
        
        // 如果所有方法都失败，尝试加载中文资源作为fallback
        if (language != Language.CHINESE) {
            AppLog.warn("尝试加载中文资源作为fallback");
            loadResourceBundle(Language.CHINESE);
        } else {
            AppLog.warn("无法加载任何资源文件，包括fallback中文资源");
            resourceBundle = null;
        }
    }
    
    /**
     * 获取本地化字符串
     * @param key 资源键
     * @return 本地化字符串，如果找不到则返回键本身
     */
    public String getString(String key) {
        if (resourceBundle != null) {
            try {
                String value = resourceBundle.getString(key);
                
                // 清理替换字符（U+FFFD）
                value = cleanReplacementChars(value);
                
                // 统一处理表情图标后的空格：确保表情后只有一个空格
                // 定义所有可能的表情符号
                String[] emojis = {"📊", "⭐", "😴", "📈", "💡", "⚠️", "💪", "➕", "✏️", "🗑️", 
                                   "⚙️", "💾", "📂", "🔄", "📤", "❄️", "🔥", "☀️", "🌙", "🏋️", 
                                   "➡️", "◀", "▶", "▼", "▲"};
                
                // 对每个表情符号，确保后面只有一个空格
                for (String emoji : emojis) {
                    // 移除表情后的所有空格（包括多个连续空格），然后添加一个空格
                    value = value.replaceAll(emoji + "\\s+", emoji + " ");
                }
                
                return value;
            } catch (MissingResourceException e) {
                AppLog.warn("找不到资源键: " + key);
                return key;
            }
        }
        return key;
    }
    
    /**
     * 清理替换字符
     * 彻底移除所有U+FFFD字符（菱形问号符号）
     */
    private String cleanReplacementChars(String text) {
        if (text == null) return "";
        
        // 方法1: 直接替换移除
        text = text.replace("\uFFFD", "");
        text = text.replace("\ufffd", "");
        
        // 方法2: 使用正则表达式
        text = text.replaceAll("[\uFFFD\ufffd]", "");
        
        // 方法3: 逐字符检查（处理代理对情况）
        StringBuilder cleaned = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int codePoint = text.codePointAt(i);
            
            // 跳过Unicode替换字符
            if (codePoint == 0xFFFD || c == '\uFFFD' || c == '\ufffd') {
                // 如果是代理对，跳过两个字符
                if (Character.isHighSurrogate(c) && i + 1 < text.length()) {
                    char low = text.charAt(i + 1);
                    if (Character.isLowSurrogate(low)) {
                        i++; // 跳过low surrogate
                    }
                }
                continue;
            }
            
            // 如果是代理对，检查整个codePoint
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < text.length()) {
                    char low = text.charAt(i + 1);
                    if (Character.isLowSurrogate(low)) {
                        int codePointPair = Character.toCodePoint(c, low);
                        if (codePointPair == 0xFFFD) {
                            i++; // 跳过整个代理对
                            continue;
                        }
                        cleaned.append(c).append(low);
                        i++; // 跳过low surrogate
                        continue;
                    }
                }
            }
            
            cleaned.append(c);
        }
        
        return cleaned.toString();
    }
    
    /**
     * 获取本地化字符串属性（用于绑定）
     */
    public StringProperty getStringProperty(String key) {
        SimpleStringProperty property = new SimpleStringProperty(getString(key));
        
        // 当语言改变时，更新属性值
        currentLanguage.addListener((obs, oldVal, newVal) -> {
            property.set(getString(key));
        });
        
        return property;
    }
    
    /**
     * 获取所有支持的语言
     */
    public Language[] getSupportedLanguages() {
        return Language.values();
    }
}


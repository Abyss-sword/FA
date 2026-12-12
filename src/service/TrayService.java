package service;

import javafx.application.Platform;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.stage.Stage;
import util.AppFont;
import util.AppLog;
import util.AppPreferences;
import util.LanguageManager;
import util.UIStyleManager;

import java.awt.EventQueue;
import java.awt.Image;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;

/**
 * 系统托盘 + 系统通知：关闭窗口不驻留后台，右键托盘图标弹出 JavaFX 菜单
 * （避免 Windows 原生 AWT 菜单中文字体显示为方框），训练提醒在安装托盘后使用系统气泡通知。
 */
public final class TrayService {

    public static final String KEY_CLOSE_ACTION = "window.close.action";

    private static TrayIcon trayIcon;
    private static Stage mainStage;
    private static ContextMenu trayMenu;
    private static volatile boolean installFailed;
    private static long lastMenuShown;

    private TrayService() {
    }

    public static synchronized void install(Stage stage) {
        if (trayIcon != null || installFailed) {
            return;
        }
        if (!SystemTray.isSupported()) {
            AppLog.warn("当前系统不支持托盘，训练提醒将使用弹窗");
            installFailed = true;
            return;
        }
        mainStage = stage;
        // 隐藏窗口时不要退出 JavaFX 工具包，否则托盘回调无法再操作窗口
        Platform.setImplicitExit(false);
        EventQueue.invokeLater(() -> {
            try {
                Image image = createIcon();
                TrayIcon icon = new TrayIcon(image, "FitnessAnalyzer");
                icon.setImageAutoSize(true);
                icon.addActionListener(e -> Platform.runLater(TrayService::showMainWindow));
                MouseAdapter mouseListener = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent event) {
                        if (event.isPopupTrigger() || event.getButton() == MouseEvent.BUTTON3) {
                            showTrayMenu();
                        }
                    }

                    @Override
                    public void mouseReleased(MouseEvent event) {
                        if (event.isPopupTrigger() || event.getButton() == MouseEvent.BUTTON3) {
                            showTrayMenu();
                        }
                    }

                    @Override
                    public void mouseClicked(MouseEvent event) {
                        if (event.getButton() == MouseEvent.BUTTON1) {
                            Platform.runLater(TrayService::showMainWindow);
                        }
                    }
                };
                icon.addMouseListener(mouseListener);
                SystemTray.getSystemTray().add(icon);
                synchronized (TrayService.class) {
                    trayIcon = icon;
                }
                AppLog.info("系统托盘已启用");
            } catch (Exception e) {
                installFailed = true;
                AppLog.warn("托盘初始化失败：" + e.getMessage());
            }
        });
        stage.setOnCloseRequest(event -> {
            if (minimizeToTrayOnClose() && trayIcon != null) {
                event.consume();
                stage.hide();
                AppLog.info("窗口已最小化到托盘");
            } else {
                uninstall();
                Platform.exit();
            }
        });
    }


    /** JavaFX 托盘菜单：使用应用字体，中文不再显示为方框。 */
    private static void showTrayMenu() {
        long now = System.currentTimeMillis();
        if (now - lastMenuShown < 250) {
            return;
        }
        lastMenuShown = now;
        Platform.runLater(() -> {
            if (trayMenu != null) {
                trayMenu.hide();
            }
            LanguageManager language = LanguageManager.getInstance();
            MenuItem showItem = new MenuItem(language.getString("tray.show"));
            showItem.setOnAction(e -> showMainWindow());
            MenuItem exitItem = new MenuItem(language.getString("tray.exit"));
            exitItem.setOnAction(e -> { uninstall(); Platform.exit(); });
            ContextMenu menu = new ContextMenu(showItem, exitItem);
            String menuBackground = switch (UIStyleManager.getInstance().getCurrentStyle()) {
                case COOL_TONE -> "#223247";
                case WARM_TONE -> "#33271e";
                case NIGHT_MODE -> "#12161b";
                default -> "#f1ede6";
            };
            String menuBorder = switch (UIStyleManager.getInstance().getCurrentStyle()) {
                case COOL_TONE -> "#4a617d";
                case WARM_TONE -> "#6a5540";
                case NIGHT_MODE -> "#2b343f";
                default -> "#dcd4c7";
            };
            // 圆角 popup 会在四角留下白色底；这里用方形菜单背景消除白角
            menu.setStyle("-fx-font-family: '" + AppFont.FAMILY + "'; -fx-font-size: 12px;"
                    + "-fx-background-color: " + menuBackground + ";"
                    + "-fx-background-radius: 12; -fx-border-radius: 12;"
                    + "-fx-border-color: " + menuBorder + "; -fx-border-width: 1;"
                    + "-fx-padding: 4px;");
            trayMenu = menu;
            Point location = MouseInfo.getPointerInfo() == null
                    ? new Point(0, 0) : MouseInfo.getPointerInfo().getLocation();
            if (mainStage != null && mainStage.getScene() != null) {
                menu.show(mainStage.getScene().getRoot(), location.x, location.y);
                ui.StyleSupport.transparentPopup(menu);
            }
        });
    }

    private static void showMainWindow() {
        if (mainStage != null) {
            mainStage.setIconified(false);
            mainStage.show();
            mainStage.toFront();
            mainStage.requestFocus();
        }
    }

    public static boolean minimizeToTrayOnClose() {
        return !"EXIT".equalsIgnoreCase(AppPreferences.getString(KEY_CLOSE_ACTION, "TRAY"));
    }

    public static boolean isInstalled() {
        return trayIcon != null;
    }

    public static synchronized void uninstall() {
        TrayIcon icon = trayIcon;
        trayIcon = null;
        if (trayMenu != null) {
            trayMenu.hide();
            trayMenu = null;
        }
        Platform.setImplicitExit(true);
        if (icon != null && SystemTray.isSupported()) {
            try {
                SystemTray.getSystemTray().remove(icon);
            } catch (Exception ignored) {
                // 托盘移除失败不影响退出
            }
        }
    }

    /** 发送系统气泡通知（若托盘可用）。 */
    public static void notifyMessage(String title, String message) {
        TrayIcon icon = trayIcon;
        if (icon != null) {
            EventQueue.invokeLater(() -> icon.displayMessage(title, message, TrayIcon.MessageType.INFO));
        }
    }

    /** 供测试 / 特殊环境判断（不初始化托盘）。 */
    public static boolean isSupported() {
        return SystemTray.isSupported();
    }

    private static Image createIcon() {
        // 优先使用应用图标，托盘与窗口/欢迎页保持同一品牌
        try (java.io.InputStream stream =
                     TrayService.class.getResourceAsStream("/resources/icons/app.png")) {
            if (stream != null) {
                BufferedImage source = ImageIO.read(stream);
                if (source != null && source.getWidth() > 0 && source.getHeight() > 0) {
                    int size = 32;
                    BufferedImage scaled = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
                    java.awt.Graphics2D graphics = scaled.createGraphics();
                    graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                            java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    graphics.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING,
                            java.awt.RenderingHints.VALUE_RENDER_QUALITY);
                    graphics.drawImage(source, 0, 0, size, size, null);
                    graphics.dispose();
                    return scaled;
                }
            }
        } catch (Exception ex) {
            AppLog.warn("托盘图标加载失败，使用文字回退：" + ex.getMessage());
        }

        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = image.createGraphics();
        g.setColor(new java.awt.Color(46, 160, 67));
        g.fillRoundRect(0, 0, 16, 16, 6, 6);
        g.setColor(java.awt.Color.WHITE);
        g.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 10));
        g.drawString("F", 5, 12);
        g.dispose();
        return image;
    }
}

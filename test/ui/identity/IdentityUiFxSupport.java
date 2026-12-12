package ui.identity;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 本地模式/账号中心 UI 冒烟测试的公共工具：JavaFX 工具包、临时身份库、场景图查找。
 *
 * <p>无显示环境由各测试类 assumeTrue 跳过；测试只构造对话框，不点击完整流程、不访问网络。</p>
 */
final class IdentityUiFxSupport {

    private IdentityUiFxSupport() {
    }

    static boolean startToolkit() {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException alreadyStarted) {
            latch.countDown();
        } catch (Throwable noDisplay) {
            return false;
        }
        try {
            return latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 在 FX 线程执行并等待结果；测试断言超时即失败。 */
    static <T> T onFx(Callable<T> action) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                result.set(action.call());
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(60, TimeUnit.SECONDS)) {
            throw new AssertionError("JavaFX 操作超时");
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        return result.get();
    }

    /** 按 id 在场景图中查找（含 ScrollPane 内容，未显示时也能用）。 */
    static Node findById(Node node, String id) {
        if (node == null || id == null) {
            return null;
        }
        if (id.equals(node.getId())) {
            return node;
        }
        if(node instanceof javafx.scene.control.TabPane tabs) for(var tab:tabs.getTabs()) {
            Node found=findById(tab.getContent(),id);if(found!=null)return found;
        }
        if (node instanceof ScrollPane scroll) {
            Node found = findById(scroll.getContent(), id);
            if (found != null) {
                return found;
            }
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                Node found = findById(child, id);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 收集场景图里的全部 Label 文本（含 ScrollPane 内容）。 */
    static List<String> labelTexts(Node node) {
        List<String> texts = new ArrayList<>();
        collectLabels(node, texts);
        return texts;
    }

    private static void collectLabels(Node node, List<String> texts) {
        if (node == null) {
            return;
        }
        if (node instanceof Label label && label.getText() != null) {
            texts.add(label.getText());
        }
        if (node instanceof ScrollPane scroll) {
            collectLabels(scroll.getContent(), texts);
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                collectLabels(child, texts);
            }
        }
    }

    static MenuBar findMenuBar(Node root) {
        if (root instanceof MenuBar menuBar) {
            return menuBar;
        }
        if (root instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                MenuBar found = findMenuBar(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    static MenuItem findMenuItemById(MenuBar menuBar, String id) {
        if (menuBar == null) {
            return null;
        }
        for (Menu menu : menuBar.getMenus()) {
            for (MenuItem item : menu.getItems()) {
                if (id.equals(item.getId())) {
                    return item;
                }
            }
        }
        return null;
    }
}

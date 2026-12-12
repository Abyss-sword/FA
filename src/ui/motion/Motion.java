package ui.motion;

import javafx.animation.Animation;
import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.ParallelTransition;
import javafx.animation.ScaleTransition;
import javafx.animation.Timeline;
import javafx.animation.TranslateTransition;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.control.DialogPane;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import javafx.util.Duration;
import util.AppPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * 3.2.1 动效入口：JavaFX 原生动画 + 减少动态效果 + 可取消。
 *
 * <p>约定：同一节点同一时间只有一个动画；新动画开始前先停止旧动画并回到终态。
 * 业务状态必须先由真实结果确定，再调用这里的反馈方法。</p>
 */
public final class Motion {

    /** 减少动态效果偏好（设置 → 通用）。 */
    public static final String REDUCED_MOTION_KEY = "ui.motion.reduced";
    private static final String ANIMATION_KEY = "fa.motion.animations";
    private static final Interpolator EASE = Interpolator.SPLINE(0.2, 0, 0, 1);
    private static SimpleBooleanProperty reduced;
    private static final String FINALIZER_KEY = "fa.motion.finalizer";
    private static final Map<Node, Runnable> FINALIZERS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private Motion() {
    }

    /** 是否开启减少动态效果。 */
    public static boolean reduced() {
        return reducedProperty().get();
    }

    private static SimpleBooleanProperty reducedProperty() {
        if (reduced == null) {
            reduced = new SimpleBooleanProperty(AppPreferences.getBoolean(REDUCED_MOTION_KEY, false));
        }
        return reduced;
    }

    /** 设置减少动态效果；开启后所有动画立即到终态。 */
    public static void setReducedMotion(boolean value) {
        if (value) {
            finishAll();
        }
        reducedProperty().set(value);
        AppPreferences.setBoolean(REDUCED_MOTION_KEY, value);
    }

    /** 终止所有正在播放的动画并执行各自终态，避免减少动效开关留下半透明/半展开节点。 */
    public static void finishAll() {
        java.util.List<Node> nodes;
        synchronized (FINALIZERS) {
            nodes = new ArrayList<>(FINALIZERS.keySet());
        }
        for (Node node : nodes) {
            stopAll(node);
            Runnable finalizer = FINALIZERS.remove(node);
            if (finalizer != null) {
                finalizer.run();
            }
        }
    }

    /** 窗口/页面释放时清理一个子树内所有动效引用。 */
    public static void cleanup(Node root) {
        if (root == null) {
            return;
        }
        stopAll(root);
        Runnable finalizer = FINALIZERS.remove(root);
        if (finalizer != null) {
            finalizer.run();
        }
        if (root instanceof javafx.scene.Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                cleanup(child);
            }
        }
    }

    /** 页面切换：淡入 + 6px 上移。 */
    public static void pageIn(Node node) {
        if (node == null) {
            return;
        }
        stopAll(node);
        node.setOpacity(0);
        node.setTranslateY(MotionTokens.PAGE_SHIFT);
        if (reduced()) {
            finishPage(node);
            return;
        }
        FadeTransition fade = new FadeTransition(MotionTokens.PAGE, node);
        fade.setFromValue(0);
        fade.setToValue(1);
        fade.setInterpolator(EASE);
        TranslateTransition slide = new TranslateTransition(MotionTokens.PAGE, node);
        slide.setFromY(MotionTokens.PAGE_SHIFT);
        slide.setToY(0);
        slide.setInterpolator(EASE);
        ParallelTransition animation = new ParallelTransition(fade, slide);
        animation.setOnFinished(event -> finishPage(node));
        play(node, animation);
    }

    private static void finishPage(Node node) {
        node.setOpacity(1);
        node.setTranslateY(0);
    }

    /** 详情面板打开：淡入 + 8px 横移。 */
    public static void detailIn(Node node) {
        if (node == null) {
            return;
        }
        stopAll(node);
        node.setOpacity(0);
        node.setTranslateX(MotionTokens.DETAIL_SHIFT);
        if (reduced()) {
            node.setOpacity(1);
            node.setTranslateX(0);
            return;
        }
        FadeTransition fade = new FadeTransition(MotionTokens.DETAIL, node);
        fade.setFromValue(0);
        fade.setToValue(1);
        fade.setInterpolator(EASE);
        TranslateTransition slide = new TranslateTransition(MotionTokens.DETAIL, node);
        slide.setFromX(MotionTokens.DETAIL_SHIFT);
        slide.setToX(0);
        slide.setInterpolator(EASE);
        ParallelTransition animation = new ParallelTransition(fade, slide);
        animation.setOnFinished(event -> {
            node.setOpacity(1);
            node.setTranslateX(0);
        });
        play(node, animation);
    }

    /** 详情面板关闭：淡出后执行 onFinished（宿主用于移出布局）。 */
    public static void detailOut(Node node, Runnable onFinished) {
        if (node == null) {
            if (onFinished != null) {
                onFinished.run();
            }
            return;
        }
        stopAll(node);
        if (reduced()) {
            node.setOpacity(1);
            node.setTranslateX(0);
            if (onFinished != null) {
                onFinished.run();
            }
            return;
        }
        FadeTransition fade = new FadeTransition(MotionTokens.DETAIL, node);
        fade.setFromValue(node.getOpacity());
        fade.setToValue(0);
        fade.setInterpolator(EASE);
        TranslateTransition slide = new TranslateTransition(MotionTokens.DETAIL, node);
        slide.setFromX(0);
        slide.setToX(MotionTokens.DETAIL_SHIFT);
        slide.setInterpolator(EASE);
        ParallelTransition animation = new ParallelTransition(fade, slide);
        boolean[] finished = {false};
        Runnable finalizer = () -> {
            node.setOpacity(1);
            node.setTranslateX(0);
            if (!finished[0] && onFinished != null) {
                finished[0] = true;
                onFinished.run();
            }
        };
        animation.setOnFinished(event -> finalizer.run());
        play(node, animation, finalizer);
    }

    /** 侧栏宽度动画。 */
    public static void animateWidth(Region region, double from, double to, Runnable onFinished) {
        if (region == null) {
            return;
        }
        stopAll(region);
        if (reduced() || Math.abs(from - to) < 0.5) {
            region.setPrefWidth(to);
            if (onFinished != null) {
                onFinished.run();
            }
            return;
        }
        Timeline timeline = new Timeline(
                new KeyFrame(Duration.ZERO, new KeyValue(region.prefWidthProperty(), from, EASE)),
                new KeyFrame(MotionTokens.SIDEBAR, new KeyValue(region.prefWidthProperty(), to, EASE)));
        region.setCache(true);
        region.setCacheHint(javafx.scene.CacheHint.SPEED);
        Runnable finalizer = () -> {
            region.setPrefWidth(to);
            region.setCache(false);
            region.setCacheHint(javafx.scene.CacheHint.DEFAULT);
            if (onFinished != null) {
                onFinished.run();
            }
        };
        timeline.setOnFinished(event -> finalizer.run());
        play(region, timeline, finalizer);
    }

    /** 折叠区显示/隐藏：真实高度 + 裁剪 + 透明度，结束时清理约束，不产生布局跳变。 */
    public static void collapse(Node node, boolean visible) {
        if (node == null) {
            return;
        }
        stopAll(node);
        node.setVisible(true);
        node.setManaged(true);
        if (reduced()) {
            node.setOpacity(1);
            node.setVisible(visible);
            node.setManaged(visible);
            resetCollapseBounds(node);
            return;
        }
        if (!(node instanceof Region region)) {
            // 非 Region 无法安全改高度，退化为淡入淡出，但终态仍正确
            node.setOpacity(visible ? 1 : 0);
            node.setVisible(visible);
            node.setManaged(visible);
            return;
        }
        double originalMin = region.getMinHeight();
        double originalPref = region.getPrefHeight();
        double originalMax = region.getMaxHeight();
        double target = visible
                ? Math.max(1, region.getHeight() > 0 ? region.getHeight() : region.prefHeight(-1))
                : 0;
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(region.widthProperty());
        clip.setHeight(visible ? 0 : Math.max(0, region.getHeight()));
        region.setClip(clip);
        region.setMinHeight(0);
        region.setMaxHeight(Region.USE_PREF_SIZE);
        region.setPrefHeight(visible ? 0 : Math.max(0, region.getHeight()));
        region.setOpacity(visible ? 0 : 1);

        Timeline timeline = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(region.prefHeightProperty(), region.getPrefHeight(), EASE),
                        new KeyValue(clip.heightProperty(), clip.getHeight(), EASE),
                        new KeyValue(region.opacityProperty(), region.getOpacity(), EASE)),
                new KeyFrame(MotionTokens.COLLAPSE,
                        new KeyValue(region.prefHeightProperty(), target, EASE),
                        new KeyValue(clip.heightProperty(), target, EASE),
                        new KeyValue(region.opacityProperty(), visible ? 1 : 0, EASE)));
        Runnable finalizer = () -> {
            region.setClip(null);
            region.setMinHeight(originalMin);
            region.setPrefHeight(originalPref);
            region.setMaxHeight(originalMax);
            region.setOpacity(1);
            if (!visible) {
                region.setVisible(false);
                region.setManaged(false);
            }
        };
        timeline.setOnFinished(event -> finalizer.run());
        play(region, timeline, finalizer);
    }

    private static void resetCollapseBounds(Node node) {
        if (node instanceof Region region) {
            region.setMinHeight(Region.USE_COMPUTED_SIZE);
            region.setPrefHeight(Region.USE_COMPUTED_SIZE);
            region.setMaxHeight(Region.USE_COMPUTED_SIZE);
            region.setClip(null);
            region.setOpacity(1);
        }
    }

    /** 弹窗淡入 + 轻微缩放。 */
    public static void dialogIn(DialogPane pane) {
        if (pane == null) {
            return;
        }
        stopAll(pane);
        if (reduced()) {
            pane.setOpacity(1);
            pane.setScaleX(1);
            pane.setScaleY(1);
            return;
        }
        pane.setOpacity(0);
        pane.setScaleX(MotionTokens.DIALOG_SCALE_FROM);
        pane.setScaleY(MotionTokens.DIALOG_SCALE_FROM);
        FadeTransition fade = new FadeTransition(MotionTokens.DIALOG, pane);
        fade.setFromValue(0);
        fade.setToValue(1);
        fade.setInterpolator(EASE);
        ScaleTransition scale = new ScaleTransition(MotionTokens.DIALOG, pane);
        scale.setFromX(MotionTokens.DIALOG_SCALE_FROM);
        scale.setFromY(MotionTokens.DIALOG_SCALE_FROM);
        scale.setToX(1);
        scale.setToY(1);
        scale.setInterpolator(EASE);
        ParallelTransition animation = new ParallelTransition(fade, scale);
        animation.setOnFinished(event -> {
            pane.setOpacity(1);
            pane.setScaleX(1);
            pane.setScaleY(1);
        });
        play(pane, animation);
    }

    /** 真实完成后的轻微脉冲反馈（组完成/保存成功）。 */
    public static void pulse(Node node) {
        if (node == null) {
            return;
        }
        stopAll(node);
        if (reduced()) {
            return;
        }
        ScaleTransition grow = new ScaleTransition(MotionTokens.SET_COMPLETE, node);
        grow.setFromX(1);
        grow.setFromY(1);
        grow.setToX(1.012);
        grow.setToY(1.012);
        grow.setInterpolator(EASE);
        grow.setAutoReverse(true);
        grow.setCycleCount(2);
        grow.setOnFinished(event -> {
            node.setScaleX(1);
            node.setScaleY(1);
        });
        play(node, grow);
    }

    /** 指标/进度条更新动画。 */
    public static void progress(ProgressBar bar, double value) {
        if (bar == null) {
            return;
        }
        if (reduced()) {
            bar.setProgress(value);
            return;
        }
        Timeline timeline = new Timeline(
                new KeyFrame(Duration.ZERO, new KeyValue(bar.progressProperty(), bar.getProgress(), EASE)),
                new KeyFrame(MotionTokens.METRIC, new KeyValue(bar.progressProperty(), value, EASE)));
        play(bar, timeline, () -> bar.setProgress(value));
    }

    /** Toast/提示条进入或退出：淡入 + 4px 上移。 */
    public static void toast(Node node, boolean show) {
        if (node == null) {
            return;
        }
        stopAll(node);
        node.setVisible(show);
        node.setManaged(show);
        if (reduced()) {
            node.setOpacity(show ? 1 : 0);
            return;
        }
        node.setTranslateY(show ? 4 : 0);
        FadeTransition fade = new FadeTransition(MotionTokens.TOAST, node);
        fade.setFromValue(show ? 0 : node.getOpacity());
        fade.setToValue(show ? 1 : 0);
        fade.setInterpolator(EASE);
        TranslateTransition slide = new TranslateTransition(MotionTokens.TOAST, node);
        slide.setFromY(show ? 4 : 0);
        slide.setToY(show ? 0 : 4);
        slide.setInterpolator(EASE);
        ParallelTransition animation = new ParallelTransition(fade, slide);
        Runnable finalizer = () -> {
            node.setTranslateY(0);
            if (!show) {
                node.setVisible(false);
                node.setManaged(false);
            }
        };
        animation.setOnFinished(event -> finalizer.run());
        play(node, animation, finalizer);
    }

    /** AI 工具步骤/证据卡进入：淡入 + 4px 上移。 */
    public static void toolStep(Node node) {
        if (node == null) {
            return;
        }
        stopAll(node);
        node.setOpacity(0);
        node.setTranslateY(MotionTokens.TOOL_SHIFT);
        if (reduced()) {
            node.setOpacity(1);
            node.setTranslateY(0);
            return;
        }
        FadeTransition fade = new FadeTransition(MotionTokens.TOOL_STEP, node);
        fade.setFromValue(0);
        fade.setToValue(1);
        fade.setInterpolator(EASE);
        TranslateTransition slide = new TranslateTransition(MotionTokens.TOOL_STEP, node);
        slide.setFromY(MotionTokens.TOOL_SHIFT);
        slide.setToY(0);
        slide.setInterpolator(EASE);
        ParallelTransition animation = new ParallelTransition(fade, slide);
        animation.setOnFinished(event -> {
            node.setOpacity(1);
            node.setTranslateY(0);
        });
        play(node, animation);
    }

    /** 取消某节点上所有动画并回到稳定状态。 */
    public static void stopAll(Node node) {
        if (node == null) {
            return;
        }
        Object value = node.getProperties().get(ANIMATION_KEY);
        if (value instanceof List<?> list) {
            for (Object item : new ArrayList<>(list)) {
                if (item instanceof Animation animation) {
                    animation.stop();
                }
            }
        }
        node.getProperties().remove(ANIMATION_KEY);
        // 停掉旧动画后先复位通用变换；具体动画随后再设置自己的起点/终态
        resetTransforms(node);
    }

    private static void play(Node node, Animation animation) {
        play(node, animation, () -> resetTransforms(node));
    }

    private static void resetTransforms(Node node) {
        node.setOpacity(1);
        node.setTranslateX(0);
        node.setTranslateY(0);
        node.setScaleX(1);
        node.setScaleY(1);
    }

    @SuppressWarnings("unchecked")
    private static void play(Node node, Animation animation, Runnable finalizer) {
        FINALIZERS.put(node, finalizer);
        List<Animation> animations = (List<Animation>) node.getProperties()
                .computeIfAbsent(ANIMATION_KEY, key -> new ArrayList<Animation>());
        animations.add(animation);
        animation.statusProperty().addListener((observable, oldStatus, newStatus) -> {
            if (newStatus == Animation.Status.STOPPED) {
                animations.remove(animation);
            }
        });
        animation.play();
    }
}

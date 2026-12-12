package util;

import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.PixelReader;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.image.WritablePixelFormat;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javax.imageio.ImageIO;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 图表导出工具类
 * 支持将JavaFX图表节点导出为图片（PNG）或PDF格式
 */
public class ChartExporter {
    
    private final LanguageManager languageManager;
    
    public ChartExporter() {
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 导出图表为PNG图片
     * @param chartNode 要导出的图表节点
     * @param stage 父窗口（用于显示文件选择对话框）
     * @param defaultFileName 默认文件名（不含扩展名）
     * @return 是否导出成功
     */
    public boolean exportAsPNG(Node chartNode, Stage stage, String defaultFileName) {
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(languageManager.getString("dialog.export.chart.title"));
        
        // 设置文件扩展名过滤器
        FileChooser.ExtensionFilter pngFilter = new FileChooser.ExtensionFilter(
            languageManager.getString("file.filter.png"), "*.png");
        fileChooser.getExtensionFilters().add(pngFilter);
        fileChooser.setSelectedExtensionFilter(pngFilter);
        
        // 设置默认文件名
        String fileName = defaultFileName + "_" + 
            LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + ".png";
        fileChooser.setInitialFileName(fileName);
        
        File file = fileChooser.showSaveDialog(stage);
        
        if (file != null) {
            try {
                // 如果节点是ScrollPane，获取其内容节点（这样才能导出完整内容）
                Node targetNode = chartNode;
                if (chartNode instanceof javafx.scene.control.ScrollPane) {
                    javafx.scene.control.ScrollPane scrollPane = (javafx.scene.control.ScrollPane) chartNode;
                    Node content = scrollPane.getContent();
                    if (content != null) {
                        targetNode = content;
                    }
                }
                
                // 确保节点已经布局完成（不移动节点）
                targetNode.applyCss();
                if (targetNode instanceof Parent) {
                    ((Parent) targetNode).layout();
                }
                
                // 获取节点的实际尺寸 - 对于ScrollPane的内容，使用layoutBounds获取完整尺寸
                javafx.geometry.Bounds bounds = targetNode.getLayoutBounds();
                double width = bounds.getWidth();
                double height = bounds.getHeight();
                
                // 如果layoutBounds无效，尝试boundsInParent
                if (width <= 0 || height <= 0) {
                    bounds = targetNode.getBoundsInParent();
                    width = bounds.getWidth();
                    height = bounds.getHeight();
                }
                
                if (width <= 0 || height <= 0) {
                    width = targetNode.prefWidth(-1);
                    height = targetNode.prefHeight(-1);
                }
                
                // 如果仍然无效，使用场景尺寸
                if ((width <= 0 || height <= 0) && targetNode.getScene() != null) {
                    width = targetNode.getScene().getWidth();
                    height = targetNode.getScene().getHeight();
                }
                
                // 默认尺寸（更大的尺寸以确保完整内容）
                if (width <= 0 || height <= 0) {
                    width = 2000;
                    height = 3000;  // 更大的高度以容纳滚动内容
                }
                
                int imageWidth = Math.max(800, (int) Math.ceil(width));
                int imageHeight = Math.max(600, (int) Math.ceil(height));
                
                // 创建快照参数
                SnapshotParameters params = new SnapshotParameters();
                params.setDepthBuffer(true);
                params.setFill(javafx.scene.paint.Color.WHITE);
                
                // 强制使用指定尺寸创建图像
                WritableImage image = new WritableImage(imageWidth, imageHeight);
                
                // 如果节点在场景中，直接快照（不移动节点）
                if (targetNode.getScene() != null) {
                    targetNode.snapshot(params, image);
                } else {
                    // 节点不在场景中，创建临时场景
                    javafx.scene.layout.StackPane container = new javafx.scene.layout.StackPane(targetNode);
                    container.setPrefSize(imageWidth, imageHeight);
                    container.setMinSize(imageWidth, imageHeight);
                    container.setMaxSize(imageWidth, imageHeight);
                    
                    javafx.scene.Scene tempScene = new javafx.scene.Scene(container, imageWidth, imageHeight);
                    container.applyCss();
                    container.layout();
                    
                    container.snapshot(params, image);
                }
                
                // 将JavaFX WritableImage转换为BufferedImage
                java.awt.image.BufferedImage bufferedImage = convertToBufferedImage(image);
                
                // 保存为PNG文件
                ImageIO.write(bufferedImage, "png", file);
                
                return true;
            } catch (IOException e) {
                AppLog.error("导出图表失败", e);
                return false;
            } catch (Exception e) {
                AppLog.error("导出图表失败", e);
                return false;
            }
        }
        
        return false;
    }
    
    /**
     * 导出图表为PDF
     * 注意：此方法使用JavaFX打印API，需要系统有PDF打印机支持
     * 如果没有PDF打印机，建议先导出为PNG，然后使用在线工具转换为PDF
     * @param chartNode 要导出的图表节点
     * @param stage 父窗口（用于显示文件选择对话框）
     * @param defaultFileName 默认文件名（不含扩展名）
     * @return 是否导出成功
     */
    public boolean exportAsPDF(Node chartNode, Stage stage, String defaultFileName) {
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(languageManager.getString("dialog.export.chart.title"));
        
        // 设置文件扩展名过滤器
        FileChooser.ExtensionFilter pdfFilter = new FileChooser.ExtensionFilter(
            languageManager.getString("file.filter.pdf"), "*.pdf");
        fileChooser.getExtensionFilters().add(pdfFilter);
        fileChooser.setSelectedExtensionFilter(pdfFilter);
        
        // 设置默认文件名
        String fileName = defaultFileName + "_" + 
            LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + ".pdf";
        fileChooser.setInitialFileName(fileName);
        
        File file = fileChooser.showSaveDialog(stage);
        
        if (file != null) {
            try {
                // 如果节点是ScrollPane，获取其内容节点（这样才能导出完整内容）
                Node targetNode = chartNode;
                if (chartNode instanceof javafx.scene.control.ScrollPane) {
                    javafx.scene.control.ScrollPane scrollPane = (javafx.scene.control.ScrollPane) chartNode;
                    Node content = scrollPane.getContent();
                    if (content != null) {
                        targetNode = content;
                    }
                }
                
                // 确保节点已经布局完成（不移动节点）
                targetNode.applyCss();
                if (targetNode instanceof Parent) {
                    ((Parent) targetNode).layout();
                }
                
                // 获取节点的实际尺寸 - 对于ScrollPane的内容，使用layoutBounds获取完整尺寸
                javafx.geometry.Bounds bounds = targetNode.getLayoutBounds();
                double width = bounds.getWidth();
                double height = bounds.getHeight();
                
                // 如果layoutBounds无效，尝试boundsInParent
                if (width <= 0 || height <= 0) {
                    bounds = targetNode.getBoundsInParent();
                    width = bounds.getWidth();
                    height = bounds.getHeight();
                }
                
                if (width <= 0 || height <= 0) {
                    width = targetNode.prefWidth(-1);
                    height = targetNode.prefHeight(-1);
                }
                
                // 如果仍然无效，使用场景尺寸
                if ((width <= 0 || height <= 0) && targetNode.getScene() != null) {
                    width = targetNode.getScene().getWidth();
                    height = targetNode.getScene().getHeight();
                }
                
                // 默认尺寸（更大的尺寸以确保完整内容）
                if (width <= 0 || height <= 0) {
                    width = 2000;
                    height = 3000;  // 更大的高度以容纳滚动内容
                }
                
                int imageWidth = Math.max(800, (int) Math.ceil(width));
                int imageHeight = Math.max(600, (int) Math.ceil(height));
                
                // 创建快照参数
                SnapshotParameters params = new SnapshotParameters();
                params.setDepthBuffer(true);
                params.setFill(javafx.scene.paint.Color.WHITE);
                
                // 强制使用指定尺寸创建图像
                WritableImage image = new WritableImage(imageWidth, imageHeight);
                
                // 如果节点在场景中，直接快照（不移动节点）
                if (targetNode.getScene() != null) {
                    targetNode.snapshot(params, image);
                } else {
                    // 节点不在场景中，创建临时场景
                    javafx.scene.layout.StackPane container = new javafx.scene.layout.StackPane(targetNode);
                    container.setPrefSize(imageWidth, imageHeight);
                    container.setMinSize(imageWidth, imageHeight);
                    container.setMaxSize(imageWidth, imageHeight);
                    
                    javafx.scene.Scene tempScene = new javafx.scene.Scene(container, imageWidth, imageHeight);
                    container.applyCss();
                    container.layout();
                    
                    container.snapshot(params, image);
                }
                
                // 转换为BufferedImage
                java.awt.image.BufferedImage bufferedImage = convertToBufferedImage(image);
                
                // 使用JavaFX打印API导出为PDF
                return convertImageToPDF(bufferedImage, file, stage);
                
            } catch (Exception e) {
                AppLog.error("导出图表失败", e);
                return false;
            }
        }
        
        return false;
    }
    
    /**
     * 将BufferedImage转换为PDF
     * 使用JavaFX的打印API，需要系统有PDF打印机支持
     */
    private boolean convertImageToPDF(java.awt.image.BufferedImage image, File pdfFile, Stage stage) {
        try {
            // 先查找PDF打印机
            javafx.print.Printer pdfPrinter = null;
            for (javafx.print.Printer printer : javafx.print.Printer.getAllPrinters()) {
                String printerName = printer.getName().toLowerCase();
                if (printerName.contains("pdf") || 
                    printerName.contains("adobe") ||
                    printerName.contains("microsoft print to pdf") ||
                    printerName.contains("save as pdf")) {
                    pdfPrinter = printer;
                    break;
                }
            }
            
            // 如果没有找到PDF打印机，提示用户
            if (pdfPrinter == null) {
                javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                    javafx.scene.control.Alert.AlertType.INFORMATION);
                alert.setTitle(languageManager.getString("alert.title.info"));
                alert.setHeaderText(languageManager.getString("message.export.pdf.no.printer"));
                alert.setContentText(languageManager.getString("message.export.pdf.suggestion"));
                alert.showAndWait();
                return false;
            }
            
            // 创建打印作业（不指定打印机，让用户选择）
            javafx.print.PrinterJob job = javafx.print.PrinterJob.createPrinterJob();
            
            if (job == null) {
                // 如果创建失败，提示用户
                javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                    javafx.scene.control.Alert.AlertType.WARNING);
                alert.setTitle(languageManager.getString("alert.title.warning"));
                alert.setHeaderText(languageManager.getString("message.export.pdf.no.printer"));
                alert.setContentText(languageManager.getString("message.export.pdf.suggestion"));
                alert.showAndWait();
                return false;
            }
            
            // 设置PDF打印机
            job.setPrinter(pdfPrinter);
            
            // 计算图像的宽高比
            double imageAspectRatio = (double) image.getWidth() / image.getHeight();
            
            // 根据图像宽高比选择合适的页面方向
            javafx.print.PageOrientation orientation = imageAspectRatio > 1.0 
                ? javafx.print.PageOrientation.LANDSCAPE 
                : javafx.print.PageOrientation.PORTRAIT;
            
            // 设置页面布局
            javafx.print.PageLayout pageLayout = pdfPrinter.createPageLayout(
                javafx.print.Paper.A4, 
                orientation,
                javafx.print.Printer.MarginType.DEFAULT
            );
            
            // 设置打印作业的页面布局（在显示对话框之前设置）
            job.getJobSettings().setPageLayout(pageLayout);
            
            // 将BufferedImage转换为JavaFX Image
            javafx.scene.image.Image fxImage = convertToFXImage(image);
            javafx.scene.image.ImageView imageView = new javafx.scene.image.ImageView(fxImage);
            imageView.setPreserveRatio(true);
            
            // 计算页面可打印区域的宽高比
            double pageAspectRatio = pageLayout.getPrintableWidth() / pageLayout.getPrintableHeight();
            
            // 根据宽高比决定如何缩放图像，确保完整显示
            if (imageAspectRatio > pageAspectRatio) {
                // 图像更宽，以宽度为准
                imageView.setFitWidth(pageLayout.getPrintableWidth());
            } else {
                // 图像更高，以高度为准
                imageView.setFitHeight(pageLayout.getPrintableHeight());
            }
            
            // 创建容器，设置容器尺寸与页面可打印区域匹配
            javafx.scene.layout.VBox printContainer = new javafx.scene.layout.VBox(imageView);
            printContainer.setAlignment(javafx.geometry.Pos.CENTER);
            printContainer.setPrefWidth(pageLayout.getPrintableWidth());
            printContainer.setPrefHeight(pageLayout.getPrintableHeight());
            printContainer.setMinWidth(pageLayout.getPrintableWidth());
            printContainer.setMinHeight(pageLayout.getPrintableHeight());
            printContainer.setMaxWidth(pageLayout.getPrintableWidth());
            printContainer.setMaxHeight(pageLayout.getPrintableHeight());
            
            // 显示打印对话框，让用户选择保存位置（只显示一次）
            // 对于PDF打印机，这会显示保存对话框
            boolean showDialog = job.showPrintDialog(stage);
            if (!showDialog) {
                // 用户取消了对话框
                job.cancelJob();
                return false;
            }
            
            // 打印页面
            boolean success = job.printPage(printContainer);
            
            if (success) {
                // 结束打印作业（对于PDF打印机，这会触发保存操作）
                job.endJob();
                return true;
            } else {
                job.cancelJob();
                return false;
            }
            
        } catch (Exception e) {
                AppLog.error("导出图表失败", e);
            return false;
        }
    }
    
    /**
     * 导出整个场景（包含多个图表）为PNG
     * @param rootNode 根节点（通常是包含所有图表的容器）
     * @param stage 父窗口
     * @param defaultFileName 默认文件名
     * @return 是否导出成功
     */
    public boolean exportSceneAsPNG(Node rootNode, Stage stage, String defaultFileName) {
        return exportAsPNG(rootNode, stage, defaultFileName);
    }
    
    /**
     * 导出整个场景（包含多个图表）为PDF
     * @param rootNode 根节点（通常是包含所有图表的容器）
     * @param stage 父窗口
     * @param defaultFileName 默认文件名
     * @return 是否导出成功
     */
    public boolean exportSceneAsPDF(Node rootNode, Stage stage, String defaultFileName) {
        return exportAsPDF(rootNode, stage, defaultFileName);
    }
    
    /**
     * 将JavaFX WritableImage转换为BufferedImage
     * 不使用SwingFXUtils，避免模块依赖问题
     */
    private java.awt.image.BufferedImage convertToBufferedImage(WritableImage fxImage) {
        int width = (int) fxImage.getWidth();
        int height = (int) fxImage.getHeight();
        java.awt.image.BufferedImage bufferedImage = new java.awt.image.BufferedImage(
            width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        
        PixelReader pixelReader = fxImage.getPixelReader();
        WritablePixelFormat<ByteBuffer> format = PixelFormat.getByteBgraInstance();
        
        byte[] buffer = new byte[width * height * 4];
        pixelReader.getPixels(0, 0, width, height, format, buffer, 0, width * 4);
        
        // 转换BGRA到ARGB
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int index = (y * width + x) * 4;
                int b = buffer[index] & 0xFF;
                int g = buffer[index + 1] & 0xFF;
                int r = buffer[index + 2] & 0xFF;
                int a = buffer[index + 3] & 0xFF;
                int argb = (a << 24) | (r << 16) | (g << 8) | b;
                bufferedImage.setRGB(x, y, argb);
            }
        }
        
        return bufferedImage;
    }
    
    /**
     * 获取节点的实际尺寸
     * 使用多种方法尝试获取准确的尺寸
     * @param node 要获取尺寸的节点
     * @return [width, height] 数组
     */
    private int[] getNodeDimensions(Node node) {
        double width = 0;
        double height = 0;
        
        // 方法1: 如果节点在场景中，使用layoutBounds（最可靠）
        javafx.scene.Scene scene = node.getScene();
        if (scene != null) {
            javafx.geometry.Bounds layoutBounds = node.getLayoutBounds();
            if (layoutBounds.getWidth() > 0 && layoutBounds.getHeight() > 0) {
                width = layoutBounds.getWidth();
                height = layoutBounds.getHeight();
            } else {
                // 使用boundsInParent
                javafx.geometry.Bounds parentBounds = node.getBoundsInParent();
                if (parentBounds.getWidth() > 0 && parentBounds.getHeight() > 0) {
                    width = parentBounds.getWidth();
                    height = parentBounds.getHeight();
                }
            }
        }
        
        // 方法2: 如果方法1失败，尝试prefWidth/prefHeight
        if (width <= 0 || height <= 0) {
            double prefW = node.prefWidth(-1);
            double prefH = node.prefHeight(-1);
            if (prefW > 0 && prefH > 0) {
                width = prefW;
                height = prefH;
            }
        }
        
        // 方法3: 尝试boundsInParent
        if (width <= 0 || height <= 0) {
            javafx.geometry.Bounds bounds = node.getBoundsInParent();
            if (bounds.getWidth() > 0 && bounds.getHeight() > 0) {
                width = bounds.getWidth();
                height = bounds.getHeight();
            }
        }
        
        // 方法4: 尝试boundsInLocal
        if (width <= 0 || height <= 0) {
            javafx.geometry.Bounds bounds = node.getBoundsInLocal();
            if (bounds.getWidth() > 0 && bounds.getHeight() > 0) {
                width = bounds.getWidth();
                height = bounds.getHeight();
            }
        }
        
        // 方法5: 如果节点在场景中，使用场景尺寸
        if ((width <= 0 || height <= 0) && scene != null) {
            width = scene.getWidth();
            height = scene.getHeight();
        }
        
        // 方法6: 默认尺寸（高质量）
        if (width <= 0 || height <= 0) {
            width = 1600;
            height = 1200;
        }
        
        // 确保最小尺寸
        width = Math.max(width, 800);
        height = Math.max(height, 600);
        
        return new int[]{(int) Math.ceil(width), (int) Math.ceil(height)};
    }
    
    /**
     * 将BufferedImage转换为JavaFX Image
     * 不使用SwingFXUtils，避免模块依赖问题
     */
    private javafx.scene.image.Image convertToFXImage(java.awt.image.BufferedImage bufferedImage) {
        int width = bufferedImage.getWidth();
        int height = bufferedImage.getHeight();
        WritableImage fxImage = new WritableImage(width, height);
        PixelWriter pixelWriter = fxImage.getPixelWriter();
        
        WritablePixelFormat<ByteBuffer> format = PixelFormat.getByteBgraInstance();
        byte[] buffer = new byte[width * height * 4];
        
        // 转换ARGB到BGRA
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = bufferedImage.getRGB(x, y);
                int a = (argb >> 24) & 0xFF;
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                int b = argb & 0xFF;
                
                int index = (y * width + x) * 4;
                buffer[index] = (byte) b;
                buffer[index + 1] = (byte) g;
                buffer[index + 2] = (byte) r;
                buffer[index + 3] = (byte) a;
            }
        }
        
        pixelWriter.setPixels(0, 0, width, height, format, buffer, 0, width * 4);
        return fxImage;
    }
}


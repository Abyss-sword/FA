package application.cloud.oidc;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.HeadlessException;
import java.io.IOException;
import java.net.URI;

/** 使用操作系统默认浏览器打开授权 URL。 */
public final class DesktopBrowserLauncher implements BrowserLauncher {

    @Override
    public void open(URI authorizationUri) {
        if (authorizationUri == null) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE, "授权 URL 为空");
        }
        if (GraphicsEnvironment.isHeadless()) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "当前环境没有图形界面，无法打开系统浏览器");
        }
        try {
            if (!Desktop.isDesktopSupported()) {
                throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                        "系统不支持 Desktop API");
            }
            Desktop desktop = Desktop.getDesktop();
            if (!desktop.isSupported(Desktop.Action.BROWSE)) {
                throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                        "系统默认浏览器不可用");
            }
            desktop.browse(authorizationUri);
        } catch (OidcAuthorizationException e) {
            throw e;
        } catch (HeadlessException e) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "当前环境没有图形界面，无法打开系统浏览器");
        } catch (IOException | RuntimeException e) {
            // 异常信息不包含授权 URL，避免 state/challenge 进入日志。
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "打开系统浏览器失败");
        }
    }
}

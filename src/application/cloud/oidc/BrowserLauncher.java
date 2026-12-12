package application.cloud.oidc;

import java.net.URI;

/**
 * 系统浏览器启动抽象（便于测试注入脚本浏览器）。
 *
 * <p>实现必须使用操作系统默认浏览器（例如 {@link java.awt.Desktop#browse}），
 * 禁止内嵌 WebView 收集 IdP 密码。实现失败时应抛
 * {@link OidcAuthorizationException}（code={@code BROWSER_UNAVAILABLE}）。</p>
 */
@FunctionalInterface
public interface BrowserLauncher {

    /**
     * 打开授权 URL。
     *
     * @param authorizationUri IdP 授权地址（包含 state/challenge，调用方不得记录该 URL）
     */
    void open(URI authorizationUri);
}

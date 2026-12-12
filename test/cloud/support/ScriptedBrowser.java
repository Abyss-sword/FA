package cloud.support;

import application.cloud.oidc.BrowserLauncher;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.CloudAuthException;
import application.cloud.oidc.OidcAuthorizationException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import util.SimpleJson;

/**
 * 可复用的脚本浏览器：用 HTTP 表单驱动真实 Keycloak 的登录/注册/邮箱验证流程，
 * 最终请求 loopback redirect URI，把授权码交给 {@code OidcAuthorization} 的回调服务器。
 *
 * <p>仅供测试/端到端脚本使用（实现 {@link BrowserLauncher}）。不记录用户名、密码、
 * 授权码或完整 URL；任何异常信息也不包含这些值。</p>
 */
public final class ScriptedBrowser implements BrowserLauncher {

    private static final Pattern FORM_TAG = Pattern.compile("(?is)<form\\b[^>]*>");
    private static final Pattern INPUT_TAG = Pattern.compile("(?is)<input\\b[^>]*>");
    private static final Pattern LINK_TAG = Pattern.compile("(?is)<a\\b[^>]*>");
    private static final Pattern TITLE_TAG = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern URL_IN_TEXT = Pattern.compile("https?://[^\\s\"'<>]+");
    private static final boolean DEBUG = "1".equals(System.getenv("FA_SCRIPTED_BROWSER_DEBUG"));

    private final String username;
    private final String password;
    private final String email;
    private final String firstName;
    private final String lastName;
    private final URI mailhogBase;
    private final Duration mailhogTimeout;
    private final HttpClient httpClient;
    /**
     * 自管 Cookie（Keycloak 在 http://127.0.0.1 上也会把 AUTH_SESSION_ID/KC_RESTART 标记为 Secure；
     * 浏览器把 loopback 当安全上下文会发送，但 JDK CookieManager 会拒绝，所以这里按浏览器语义处理）。
     */
    private final Map<String, String> cookies = new java.util.concurrent.ConcurrentHashMap<>();

    private record Page(URI uri, int status, Map<String, String> headers, String body) {
    }

    public ScriptedBrowser(String username, String password) {
        this(username, password, username + "@example.test", "Test", "User");
    }

    public ScriptedBrowser(String username, String password, String email,
                           String firstName, String lastName) {
        this.username = username;
        this.password = password;
        this.email = email;
        this.firstName = firstName;
        this.lastName = lastName;
        this.mailhogBase = URI.create(System.getenv().getOrDefault("FA_MAILHOG_URL",
                "http://127.0.0.1:8025"));
        this.mailhogTimeout = Duration.ofSeconds(30);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** BrowserLauncher 入口：驱动完整流程（成功后回调服务器已收到 code）。 */
    @Override
    public void open(URI authorizationUri) {
        login(authorizationUri);
    }

    /** 已有账号：登录并返回最终 loopback 回调 URI（含 code/state，测试中不要打印）。 */
    public URI login(URI authorizationUri) {
        return drive(authorizationUri, false);
    }

    /** 新账号：走 Keycloak 注册 + 邮箱验证（MailHog），并返回最终回调 URI。 */
    public URI register(URI authorizationUri) {
        return drive(authorizationUri, true);
    }

    private URI drive(URI authorizationUri, boolean registerMode) {
        Page page = get(authorizationUri);
        boolean registerLinkFollowed = false;
        for (int step = 0; step < 40; step++) {
            int status = page.status();
            debug("step=" + step + " status=" + status + " title=" + title(page.body())
                    + " visible=" + visibleText(page.body()));
            if (status >= 300 && status < 400) {
                String location = header(page.headers(), "location");
                if (location == null || location.isBlank()) {
                    throw authError("Keycloak 重定向缺少 Location");
                }
                URI next = page.uri().resolve(location);
                if (isLoopbackCallback(next)) {
                    get(next);
                    return next;
                }
                page = get(next);
                continue;
            }
            if (status != 200) {
                throw authError("Keycloak 返回 HTTP " + status);
            }
            String body = page.body();
            if (containsError(body)) {
                if (DEBUG) {
                    try {
                        java.nio.file.Files.writeString(java.nio.file.Path.of("target/scripted-error.html"), body);
                    } catch (IOException ignored) {
                        // 调试输出失败不影响测试。
                    }
                }
                throw authError("Keycloak 登录页返回错误信息");
            }
            if (body.contains("id=\"kc-form-login\"") || body.contains("id='kc-form-login'")) {
                if (registerMode && !registerLinkFollowed) {
                    String href = registerLink(body);
                    if (href != null) {
                        page = get(page.uri().resolve(htmlDecode(href)));
                        registerLinkFollowed = true;
                        continue;
                    }
                }
                page = submitLogin(page);
                continue;
            }
            if (body.contains("id=\"kc-register-form\"") || body.contains("id='kc-register-form'")) {
                if (!registerMode) {
                    throw authError("账号不存在，需要注册流程");
                }
                page = submitRegistration(page);
                registerLinkFollowed = true;
                continue;
            }
            if (isPasswordUpdatePage(body)) {
                if (DEBUG) {
                    try {
                        java.nio.file.Files.writeString(
                                java.nio.file.Path.of("target/password-update.html"), body);
                    } catch (IOException ignored) {
                        // 调试输出失败不影响测试。
                    }
                }
                page = submitPasswordUpdate(page);
                continue;
            }
            if (isVerifyEmailPage(body)) {
                Page afterVerification = verifyEmail();
                page = afterVerification != null ? afterVerification : get(authorizationUri);
                continue;
            }
            throw authError("无法识别的 Keycloak 页面: " + title(body));
        }
        throw authError("Keycloak 流程步骤过多");
    }

    private Page submitLogin(Page page) {
        String action = formAction(page.body(), "kc-form-login");
        if (action == null) {
            throw authError("登录页缺少 form action");
        }
        Map<String, String> form = hiddenInputs(page.body(), "kc-form-login");
        putIfFormAccepts(page.body(), form, "username", username);
        putIfFormAccepts(page.body(), form, "password", password);
        return post(page.uri().resolve(htmlDecode(action)), form);
    }

    private Page submitRegistration(Page page) {
        String action = formAction(page.body(), "kc-register-form");
        if (action == null) {
            throw authError("注册页缺少 form action");
        }
        Map<String, String> form = hiddenInputs(page.body(), "kc-register-form");
        putIfFormAccepts(page.body(), form, "firstName", firstName);
        putIfFormAccepts(page.body(), form, "lastName", lastName);
        putIfFormAccepts(page.body(), form, "email", email);
        putIfFormAccepts(page.body(), form, "username", username);
        putIfFormAccepts(page.body(), form, "password", password);
        putIfFormAccepts(page.body(), form, "password-confirm", password);
        return post(page.uri().resolve(htmlDecode(action)), form);
    }

    private Page verifyEmail() {
        Instant deadline = Instant.now().plus(mailhogTimeout);
        String link = null;
        while (Instant.now().isBefore(deadline) && link == null) {
            link = findVerificationLink();
            if (link == null) {
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw authError("等待验证邮件被中断");
                }
            }
        }
        if (link == null) {
            throw authError("等待验证邮件超时（MailHog）");
        }
        return followAll(URI.create(link));
    }

    private static boolean isPasswordUpdatePage(String html) {
        return html.contains("kc-passwd-update-form") || html.contains("password-new")
                || (html.contains("Update password")
                && (html.contains("name=\"password\"") || html.contains("name='password'")));
    }

    private Page submitPasswordUpdate(Page page) {
        String action = formAction(page.body(), "kc-passwd-update-form");
        String formId = "kc-passwd-update-form";
        if (action == null) {
            // 某些主题表单 id 不同：退化为第一个包含 password-new/password 字段的表单。
            Matcher matcher = FORM_TAG.matcher(page.body());
            while (matcher.find()) {
                String tag = matcher.group();
                if (tag.contains("password")) {
                    action = attr(tag, "action");
                    break;
                }
            }
        }
        if (action == null) {
            throw authError("更新密码页缺少 form action");
        }
        Map<String, String> form = hiddenInputs(page.body(), formId);
        if (form.isEmpty()) {
            form = hiddenInputsAnywhere(page.body());
        }
        fillIfFormAccepts(page.body(), form, "password-new", password);
        fillIfFormAccepts(page.body(), form, "password", password);
        fillIfFormAccepts(page.body(), form, "password-confirm", password);
        fillIfFormAccepts(page.body(), form, "passwordConfirm", password);
        return post(page.uri().resolve(htmlDecode(action)), form);
    }

    private static void fillIfFormAccepts(String html, Map<String, String> form, String name, String value) {
        putIfFormAccepts(html, form, name, value);
    }

    private static Map<String, String> hiddenInputsAnywhere(String html) {
        Map<String, String> result = new LinkedHashMap<>();
        Matcher matcher = INPUT_TAG.matcher(html);
        while (matcher.find()) {
            String tag = matcher.group();
            if ("hidden".equalsIgnoreCase(attr(tag, "type"))) {
                String name = attr(tag, "name");
                if (name != null) {
                    result.put(name, attr(tag, "value") == null ? "" : attr(tag, "value"));
                }
            }
        }
        return result;
    }

    private String findVerificationLink() {
        Page page;
        try {
            page = get(URI.create(mailhogBase.toString() + "/api/v2/messages?limit=50"));
        } catch (RuntimeException e) {
            return null;
        }
        if (page.status() != 200) {
            return null;
        }
        String fallback = null;
        try {
            Object parsed = SimpleJson.parse(page.body());
            Map<String, Object> root = SimpleJson.asObject(parsed);
            for (Object rawItem : SimpleJson.asArray(root.get("items"))) {
                Map<String, Object> item = SimpleJson.asObject(rawItem);
                String body = mailBody(item);
                if (body == null || body.isBlank()) {
                    continue;
                }
                String link = extractVerificationLink(decodeQuotedPrintable(body));
                if (link != null && matchesRecipient(item, email)) {
                    return link;
                }
                if (link != null && fallback == null) {
                    fallback = link;
                }
            }
        } catch (RuntimeException e) {
            // 非预期 MailHog JSON：退回整页文本扫描。
            String link = extractVerificationLink(decodeQuotedPrintable(page.body().replace("\\/", "/")));
            if (link != null) {
                return link;
            }
        }
        return fallback;
    }

    private static String mailBody(Map<String, Object> item) {
        Object content = item.get("Content");
        if (content instanceof Map<?, ?> map) {
            Object body = map.get("Body");
            return body instanceof String text ? text : null;
        }
        return null;
    }

    private static boolean matchesRecipient(Map<String, Object> item, String email) {
        Object to = item.get("To");
        if (!(to instanceof List<?> list)) {
            return false;
        }
        for (Object raw : list) {
            if (raw instanceof Map<?, ?> address) {
                String mailbox = String.valueOf(address.get("Mailbox"));
                String domain = String.valueOf(address.get("Domain"));
                if ((mailbox + "@" + domain).equalsIgnoreCase(email)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String extractVerificationLink(String text) {
        Matcher matcher = URL_IN_TEXT.matcher(text);
        while (matcher.find()) {
            String url = htmlDecode(matcher.group()).replace("\\u0026", "&").trim();
            if (url.contains("login-actions/action-token") || url.contains("action-token")) {
                return url;
            }
        }
        return null;
    }

    /** 解码 quoted-printable 软换行与 =XX 转义（MailHog 邮件正文）。 */
    private static String decodeQuotedPrintable(String text) {
        String value = text.replaceAll("=\\r?\\n", "");
        Matcher matcher = Pattern.compile("=([0-9A-Fa-f]{2})").matcher(value);
        StringBuilder builder = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(builder, String.valueOf((char) Integer.parseInt(matcher.group(1), 16)));
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    private Page followAll(URI uri) {
        URI current = uri;
        Page last = null;
        for (int step = 0; step < 15; step++) {
            Page page = get(current);
            last = page;
            int status = page.status();
            debug("follow status=" + status + " title=" + title(page.body())
                    + " visible=" + visibleText(page.body()));
            if (status >= 300 && status < 400) {
                String location = header(page.headers(), "location");
                if (location == null || location.isBlank()) {
                    return page;
                }
                current = page.uri().resolve(location);
                continue;
            }
            return page;
        }
        return last;
    }

    private Page get(URI uri) {
        HttpRequest request = withCookies(HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .GET())
                .build();
        return send(request, uri);
    }

    private HttpRequest.Builder withCookies(HttpRequest.Builder builder) {
        String header = cookieHeader();
        if (!header.isEmpty()) {
            builder.header("Cookie", header);
        }
        return builder;
    }

    private String cookieHeader() {
        if (cookies.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            if (builder.length() > 0) {
                builder.append("; ");
            }
            builder.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return builder.toString();
    }

    private void captureCookies(Map<String, String> headers, java.net.http.HttpHeaders rawHeaders) {
        for (String setCookie : rawHeaders.allValues("set-cookie")) {
            String pair = setCookie.split(";", 2)[0].trim();
            int index = pair.indexOf('=');
            if (index <= 0) {
                continue;
            }
            String name = pair.substring(0, index).trim();
            String value = pair.substring(index + 1).trim();
            if (name.isEmpty() || name.startsWith("$")) {
                continue;
            }
            String lower = setCookie.toLowerCase(java.util.Locale.ROOT);
            boolean expired = lower.contains("max-age=0")
                    || lower.contains("expires=thu, 01 jan 1970");
            if (expired) {
                cookies.remove(name);
            } else {
                cookies.put(name, value);
            }
        }
    }

    private Page post(URI uri, Map<String, String> form) {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (body.length() > 0) {
                body.append('&');
            }
            body.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        HttpRequest request = withCookies(HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded"))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        return send(request, uri);
    }

    private Page send(HttpRequest request, URI uri) {
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Map<String, String> headers = new LinkedHashMap<>();
            response.headers().map().forEach((key, values) -> {
                if (!values.isEmpty()) {
                    headers.put(key.toLowerCase(java.util.Locale.ROOT), values.get(0));
                }
            });
            captureCookies(headers, response.headers());
            return new Page(uri, response.statusCode(), headers, response.body());
        } catch (IOException e) {
            throw authError("访问 Keycloak 失败");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw authError("Keycloak 交互被中断");
        }
    }

    private static boolean isLoopbackCallback(URI uri) {
        return uri != null && "127.0.0.1".equals(uri.getHost())
                && uri.getPath() != null && uri.getPath().startsWith("/callback");
    }

    private static boolean containsError(String body) {
        return body.contains("kc-error-message") || body.contains("Invalid username or password")
                || body.contains("We are sorry") || body.contains("Account is disabled");
    }

    private static boolean isVerifyEmailPage(String body) {
        return body.contains("verify-email") || body.contains("Verify email")
                || (body.contains("kc-info-message") && body.toLowerCase(java.util.Locale.ROOT).contains("email"));
    }

    private static String registerLink(String html) {
        Matcher matcher = LINK_TAG.matcher(html);
        while (matcher.find()) {
            String tag = matcher.group();
            String href = attr(tag, "href");
            if (href != null && (href.contains("/registrations") || href.contains("registration"))) {
                return href;
            }
        }
        Matcher formMatcher = FORM_TAG.matcher(html);
        while (formMatcher.find()) {
            String tag = formMatcher.group();
            if (tag.contains("kc-register")) {
                String action = attr(tag, "action");
                if (action != null) {
                    return action;
                }
            }
        }
        return null;
    }

    private static String formAction(String html, String formId) {
        Matcher matcher = FORM_TAG.matcher(html);
        while (matcher.find()) {
            String tag = matcher.group();
            if (tag.contains(formId)) {
                return attr(tag, "action");
            }
        }
        return null;
    }

    private static Map<String, String> hiddenInputs(String html, String formId) {
        Map<String, String> result = new LinkedHashMap<>();
        int start = html.indexOf(formId);
        if (start < 0) {
            return result;
        }
        int formStart = html.lastIndexOf("<form", start);
        int formEnd = html.indexOf("</form>", start);
        String block = formStart >= 0 && formEnd > formStart ? html.substring(formStart, formEnd) : html;
        Matcher matcher = INPUT_TAG.matcher(block);
        while (matcher.find()) {
            String tag = matcher.group();
            String name = attr(tag, "name");
            String value = attr(tag, "value");
            String type = attr(tag, "type");
            if (name != null && "hidden".equalsIgnoreCase(type)) {
                result.put(name, value == null ? "" : value);
            }
        }
        return result;
    }

    private static void putIfFormAccepts(String html, Map<String, String> form, String name, String value) {
        Matcher matcher = INPUT_TAG.matcher(html);
        while (matcher.find()) {
            if (name.equals(attr(matcher.group(), "name"))) {
                form.put(name, value);
                return;
            }
        }
    }

    private static String attr(String tag, String name) {
        Pattern pattern = Pattern.compile("(?i)\\b" + Pattern.quote(name) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)')");
        Matcher matcher = pattern.matcher(tag);
        if (matcher.find()) {
            return matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
        }
        return null;
    }

    private static String header(Map<String, String> headers, String name) {
        return headers.get(name.toLowerCase(java.util.Locale.ROOT));
    }

    private static String visibleText(String html) {
        String text = html.replaceAll("(?s)<script.*?</script>", " ")
                .replaceAll("(?s)<style.*?</style>", " ")
                .replaceAll("(?s)<template.*?</template>", " ")
                .replaceAll("(?s)<[^>]+>", " ")
                .replaceAll("\\s+", " ").trim();
        return text.length() > 180 ? text.substring(0, 180) : text;
    }

    private static String title(String html) {
        Matcher matcher = TITLE_TAG.matcher(html);
        return matcher.find() ? htmlDecode(matcher.group(1)).trim() : "unknown";
    }

    private static String htmlDecode(String value) {
        return value.replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&#x2F;", "/").replace("&#47;", "/")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ");
    }

    private static void debug(String message) {
        if (DEBUG) {
            System.err.println("[scripted-browser] " + message);
        }
    }

    private static CloudAuthException authError(String message) {
        return new OidcAuthorizationException(CloudAuthErrorCode.AUTHORIZATION_DENIED, message);
    }
}

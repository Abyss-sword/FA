package application.cloud.credentials;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 通过系统 PowerShell 调用 Windows DPAPI（当前用户）的最小桥接。
 *
 * <p>3.4-C C5 起使用<strong>常驻 worker 进程</strong>：冷启动一次 PowerShell +
 * {@code ProtectedData}（约 2-3 秒，机器负载高时更久），之后每次 protect/unprotect
 * 只走 stdin/stdout 行协议，热路径通常在毫秒级。安全约束不降级：</p>
 * <ul>
 *   <li>PowerShell 脚本是编译期常量，命令行参数中不包含账号密钥或令牌；
 *       令牌明文只经进程 stdin/stdout 传递（请求/响应均为 ASCII base64 行），
 *       不进入 argv、环境变量、临时文件或日志。</li>
 *   <li>stdin 载荷固定为 ASCII（由调用方序列化保证）；DPAPI blob 以 base64 回传。</li>
 *   <li>stderr 只用于排空管道，绝不拼进异常消息；异常只包含固定文案/退出码/超时。</li>
 *   <li>可用性探针（protect + unprotect 随机串）按 PowerShell 路径在进程内缓存；
 *       缓存为 true 后若系统状态变化，实际调用仍失败闭合（抛异常或返回 empty）。</li>
 *   <li>worker 空闲 {@value #DEFAULT_IDLE_TIMEOUT_MILLIS} 毫秒后自动退出；崩溃/管道断开后
 *       下一次调用自动重建并重试一次；JVM 正常退出时 shutdown hook 关闭 worker。
 *       并发调用在进程内串行化，一次只有一个请求在管道上，响应按序号匹配，不会串包。</li>
 * </ul>
 */
final class DpapiPowerShell implements AutoCloseable {

    /** 可注入的 PowerShell 可执行文件系统属性（测试故障注入/自定义安装路径）。 */
    static final String EXECUTABLE_PROPERTY = "FA_CLOUD_DPAPI_POWERSHELL";

    /** 空闲多久后关闭 worker（毫秒）；默认 2 分钟，测试可注入更短值。 */
    static final long DEFAULT_IDLE_TIMEOUT_MILLIS = 120_000L;

    /** 现有云令牌存储使用的默认 entropy；生产语义必须保持不变。 */
    private static final String DEFAULT_ENTROPY = "FitnessAnalyzer|cloud-token-store|v1";
    private static final long STARTUP_TIMEOUT_MILLIS = 30_000L;
    private static final long REQUEST_TIMEOUT_MILLIS = 10_000L;
    private static final long IDLE_CHECK_INTERVAL_MILLIS = 250L;
    private static final int MAX_IGNORED_LINES = 32;
    private static final String UNAVAILABLE_MESSAGE = "Windows DPAPI 安全存储不可用";
    private static final Map<String, Boolean> AVAILABILITY_CACHE = new ConcurrentHashMap<>();
    private static final Set<DpapiPowerShell> LIVE_WORKERS = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean SHUTDOWN_HOOK_REGISTERED = new AtomicBoolean(false);

    /**
     * 构造 worker 脚本：常量拼接，不含任何账号/令牌；请求与响应都是单行 ASCII。
     * P/U 的载荷为 base64，避免多行/二进制与控制台编码问题。
     *
     * <p>entropy 会嵌入 PowerShell 单引号字符串，因此只允许可打印 ASCII 且不允许单引号；
     * 该限制防止脚本注入，同时覆盖现有令牌 entropy 与备份密钥 entropy。</p>
     */
    private static String buildWorkerScript(String entropy) {
        return String.join(" ",
            "$ErrorActionPreference='Stop';",
            "$ProgressPreference='SilentlyContinue';",
            "Add-Type -AssemblyName System.Security;",
            "$entropy=[Text.Encoding]::UTF8.GetBytes('" + entropy + "');",
            "function Send-FaLine([string]$text){[Console]::Out.WriteLine($text);[Console]::Out.Flush()};",
            "Send-FaLine 'READY';",
            "while ($true) {",
            "$line=[Console]::In.ReadLine();",
            "if ($null -eq $line) { break };",
            "$parts=$line -split ' ', 3;",
            "if ($parts.Length -lt 2) { continue };",
            "$op=$parts[0];",
            "$seq=$parts[1];",
            "if ($op -eq 'Q') { break };",
            "try {",
            "if ($op -eq 'P' -and $parts.Length -eq 3) {",
            "$data=[Convert]::FromBase64String($parts[2]);",
            "$blob=[Security.Cryptography.ProtectedData]::Protect($data,$entropy,[Security.Cryptography.DataProtectionScope]::CurrentUser);",
            "Send-FaLine ('OK '+$seq+' '+[Convert]::ToBase64String($blob))",
            "} elseif ($op -eq 'U' -and $parts.Length -eq 3) {",
            "$blob=[Convert]::FromBase64String($parts[2]);",
            "$data=[Security.Cryptography.ProtectedData]::Unprotect($blob,$entropy,[Security.Cryptography.DataProtectionScope]::CurrentUser);",
            "Send-FaLine ('OK '+$seq+' '+[Convert]::ToBase64String($data))",
            "} else { Send-FaLine ('ERR '+$seq) }",
            "} catch { Send-FaLine ('ERR '+$seq) }",
            // 空闲等待下一条命令前释放本次明文/密文引用，减少常驻进程内存驻留。
            "$data=$null;$blob=$null;$parts=$null;$line=$null;",
            "}"
        );
    }

    private static String requireSafeEntropy(String entropy) {
        if (entropy == null || entropy.isBlank() || entropy.length() > 256) {
            throw new IllegalArgumentException("DPAPI entropy 无效");
        }
        for (int index = 0; index < entropy.length(); index++) {
            char c = entropy.charAt(index);
            if (c == '\'' || c < 0x20 || c > 0x7E) {
                throw new IllegalArgumentException("DPAPI entropy 无效");
            }
        }
        return entropy;
    }

    private final String executable;
    private final long idleTimeoutMillis;
    private final String entropy;
    private final String workerScript;
    private final Object lock = new Object();
    private final AtomicLong requestSequence = new AtomicLong();

    /** 以下生命周期字段只允许在 {@link #lock} 内读写。 */
    private DpapiWorker worker;
    private long lastUsedNanos;
    private long workerStartCount;
    private Thread idleWatcher;

    DpapiPowerShell(String executable) {
        this(executable, DEFAULT_IDLE_TIMEOUT_MILLIS, DEFAULT_ENTROPY);
    }

    /** 测试/诊断构造：可注入更短的空闲超时（entropy 保持现有令牌存储默认值）。 */
    DpapiPowerShell(String executable, long idleTimeoutMillis) {
        this(executable, idleTimeoutMillis, DEFAULT_ENTROPY);
    }

    /** 备份密钥库等用途：注入独立 entropy；默认构造函数仍使用令牌存储 entropy。 */
    DpapiPowerShell(String executable, String entropy) {
        this(executable, DEFAULT_IDLE_TIMEOUT_MILLIS, entropy);
    }

    DpapiPowerShell(String executable, long idleTimeoutMillis, String entropy) {
        this.executable = executable == null || executable.isBlank() ? null : executable.trim();
        this.idleTimeoutMillis = Math.max(1L, idleTimeoutMillis);
        this.entropy = requireSafeEntropy(entropy);
        this.workerScript = buildWorkerScript(this.entropy);
    }

    /** 非 Windows 平台一律视为不可用；调用方必须失败闭合，绝不明文回退。 */
    static boolean isWindows() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).startsWith("windows");
    }

    /**
     * 解析 PowerShell 可执行文件：优先 {@value #EXECUTABLE_PROPERTY}，否则用 Windows 自带
     * Windows PowerShell 5.1。返回 null 表示本机不可能调用 DPAPI（非 Windows 或注入路径不存在）。
     */
    static String resolveExecutable() {
        String configured = System.getProperty(EXECUTABLE_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            String trimmed = configured.trim();
            try {
                Path path = Paths.get(trimmed);
                boolean looksLikePath = path.isAbsolute()
                        || trimmed.indexOf('\\') >= 0 || trimmed.indexOf('/') >= 0;
                if (looksLikePath) {
                    return Files.isRegularFile(path)
                            ? path.toAbsolutePath().normalize().toString() : null;
                }
                return trimmed;
            } catch (InvalidPathException e) {
                return null;
            }
        }
        if (!isWindows()) {
            return null;
        }
        String systemRoot = System.getenv("SystemRoot");
        String base = systemRoot == null || systemRoot.isBlank() ? "C:\\Windows" : systemRoot;
        Path windowsPowerShell = Paths.get(base, "System32",
                "WindowsPowerShell", "v1.0", "powershell.exe");
        if (Files.isRegularFile(windowsPowerShell)) {
            return windowsPowerShell.toAbsolutePath().normalize().toString();
        }
        return "powershell.exe";
    }

    /** PowerShell + DPAPI 是否真实可用（按可执行文件路径缓存探针结果）。 */
    boolean available() {
        String command = executable;
        if (command == null) {
            return false;
        }
        return AVAILABILITY_CACHE.computeIfAbsent(command, ignored -> probe());
    }

    byte[] protect(byte[] plaintext) {
        if (plaintext == null) {
            throw new CloudTokenStorageException("令牌载荷为空");
        }
        if (executable == null) {
            throw new CloudTokenStorageException(UNAVAILABLE_MESSAGE);
        }
        for (byte value : plaintext) {
            if ((value & 0xFF) > 0x7F) {
                throw new CloudTokenStorageException("令牌载荷编码无效");
            }
        }
        return invoke('P', plaintext);
    }

    byte[] unprotect(byte[] protectedBlob) {
        if (protectedBlob == null || protectedBlob.length == 0) {
            throw new CloudTokenStorageException("安全存储内容为空");
        }
        if (executable == null) {
            throw new CloudTokenStorageException(UNAVAILABLE_MESSAGE);
        }
        return invoke('U', protectedBlob);
    }

    /** 关闭 worker（幂等）。JVM 退出时由静态 shutdown hook 对全部实例调用。 */
    @Override
    public void close() {
        synchronized (lock) {
            closeWorkerLocked();
        }
    }

    // ---- 测试/故障注入钩子（包内可见，不属于公开 API） ----

    boolean isWorkerRunningForTesting() {
        synchronized (lock) {
            return worker != null && worker.isAlive();
        }
    }

    /** 包内测试用：当前实例使用的 DPAPI entropy（不包含任何密钥材料）。 */
    String entropyForTesting() {
        return entropy;
    }

    long workerStartCountForTesting() {
        synchronized (lock) {
            return workerStartCount;
        }
    }

    long workerPidForTesting() {
        synchronized (lock) {
            return worker == null ? -1L : worker.pid();
        }
    }

    /** 模拟子进程崩溃：强杀当前 worker，下一次调用必须自动重建。 */
    void killWorkerForTesting() {
        synchronized (lock) {
            DpapiWorker current = worker;
            worker = null;
            LIVE_WORKERS.remove(this);
            if (current != null) {
                current.destroyForcibly();
            }
        }
    }

    // ---- 内部实现 ----

    private boolean probe() {
        byte[] probe = null;
        byte[] blob = null;
        byte[] back = null;
        try {
            probe = ("FA-PROBE-" + UUID.randomUUID().toString().replace("-", ""))
                    .getBytes(StandardCharsets.US_ASCII);
            blob = invoke('P', probe);
            back = invoke('U', blob);
            return Arrays.equals(probe, back);
        } catch (RuntimeException e) {
            // 探针失败也必须清理 worker，避免留下无用的 PowerShell 进程。
            close();
            return false;
        } finally {
            wipe(probe);
            wipe(blob);
            wipe(back);
        }
    }

    /**
     * 串行执行一次 protect/unprotect。传输层失败（进程崩溃/管道断开/超时/协议失步）
     * 会关闭 worker 并重试一次；DPAPI/协议 ERR 属于确定性失败，不重试、直接失败闭合。
     */
    private byte[] invoke(char op, byte[] payload) {
        synchronized (lock) {
            CloudTokenStorageException lastFailure = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                DpapiWorker current = ensureWorkerLocked();
                long sequence = requestSequence.incrementAndGet();
                String request = op + " " + sequence + " "
                        + Base64.getEncoder().encodeToString(payload);
                try {
                    current.send(request);
                    byte[] decoded = awaitResponseLocked(current, sequence);
                    lastUsedNanos = System.nanoTime();
                    return decoded;
                } catch (IOException e) {
                    closeWorkerLocked();
                    lastFailure = new TransportFailure(transportMessage(e.getMessage()))
                            .toStorageException();
                } catch (TransportFailure failure) {
                    closeWorkerLocked();
                    lastFailure = failure.toStorageException();
                } catch (DpapiFailure failure) {
                    lastUsedNanos = System.nanoTime();
                    throw new CloudTokenStorageException(failure.getMessage());
                } catch (InterruptedException e) {
                    closeWorkerLocked();
                    Thread.currentThread().interrupt();
                    throw new CloudTokenStorageException("DPAPI PowerShell 调用被中断");
                }
            }
            throw lastFailure != null ? lastFailure
                    : new CloudTokenStorageException("DPAPI PowerShell 调用失败");
        }
    }

    private byte[] awaitResponseLocked(DpapiWorker current, long sequence)
            throws TransportFailure, DpapiFailure, InterruptedException {
        String okPrefix = "OK " + sequence + " ";
        String errorLine = "ERR " + sequence;
        for (int ignored = 0; ignored <= MAX_IGNORED_LINES; ignored++) {
            String line;
            try {
                line = current.readResponse(REQUEST_TIMEOUT_MILLIS);
            } catch (IOException e) {
                throw new TransportFailure(transportMessage(e.getMessage()));
            }
            if (line.startsWith(okPrefix)) {
                String encoded = line.substring(okPrefix.length()).trim();
                try {
                    return Base64.getDecoder().decode(encoded);
                } catch (IllegalArgumentException e) {
                    throw new DpapiFailure("DPAPI PowerShell 返回数据无效");
                }
            }
            if (line.equals(errorLine)) {
                throw new DpapiFailure("DPAPI PowerShell 调用失败");
            }
            // 启动横幅/多余输出：忽略有上限的行数，超过视为协议失步。
        }
        throw new TransportFailure("DPAPI PowerShell 协议失步");
    }

    private static String transportMessage(String code) {
        if ("worker-exited".equals(code) || "worker-eof".equals(code)) {
            return "DPAPI PowerShell 子进程异常退出";
        }
        if ("response-timeout".equals(code)) {
            return "DPAPI PowerShell 调用超时";
        }
        if ("response-too-large".equals(code)) {
            return "DPAPI PowerShell 输出超过上限";
        }
        return "DPAPI PowerShell 调用失败";
    }

    private DpapiWorker ensureWorkerLocked() {
        if (worker != null && worker.isAlive()) {
            return worker;
        }
        closeWorkerLocked();
        try {
            worker = DpapiWorker.start(executable, workerScript, STARTUP_TIMEOUT_MILLIS);
        } catch (IOException e) {
            worker = null;
            if ("ready-timeout".equals(e.getMessage())) {
                throw new CloudTokenStorageException("DPAPI PowerShell 启动超时");
            }
            throw new CloudTokenStorageException("无法启动 PowerShell 调用 Windows DPAPI");
        } catch (InterruptedException e) {
            worker = null;
            Thread.currentThread().interrupt();
            throw new CloudTokenStorageException("DPAPI PowerShell 调用被中断");
        }
        workerStartCount++;
        LIVE_WORKERS.add(this);
        registerShutdownHook();
        lastUsedNanos = System.nanoTime();
        startIdleWatcherLocked();
        return worker;
    }

    private void closeWorkerLocked() {
        DpapiWorker current = worker;
        worker = null;
        LIVE_WORKERS.remove(this);
        if (current != null) {
            try {
                current.close();
            } catch (RuntimeException ignored) {
                // 进程关闭失败不影响失败闭合
            }
        }
    }

    /** 空闲监视：worker 空闲超过阈值后关闭；只影响下一次调用的冷启动，不影响安全语义。 */
    private void startIdleWatcherLocked() {
        if (idleWatcher != null && idleWatcher.isAlive()) {
            return;
        }
        idleWatcher = Thread.ofVirtual().name("fa-dpapi-idle-watchdog").start(() -> {
            while (true) {
                try {
                    Thread.sleep(IDLE_CHECK_INTERVAL_MILLIS);
                } catch (InterruptedException e) {
                    return;
                }
                synchronized (lock) {
                    DpapiWorker current = worker;
                    if (current == null || !current.isAlive()) {
                        return;
                    }
                    long idleNanos = System.nanoTime() - lastUsedNanos;
                    if (idleNanos >= TimeUnit.MILLISECONDS.toNanos(idleTimeoutMillis)) {
                        closeWorkerLocked();
                        return;
                    }
                }
            }
        });
    }

    private static void registerShutdownHook() {
        if (!SHUTDOWN_HOOK_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                for (DpapiPowerShell shell : LIVE_WORKERS) {
                    try {
                        shell.close();
                    } catch (RuntimeException ignored) {
                        // 退出路径尽力关闭；worker 也会因 stdin EOF 自行退出
                    }
                }
            }, "fa-dpapi-shutdown"));
        } catch (IllegalStateException e) {
            // JVM 已在关闭：stdin 关闭后 worker 会自行退出
        }
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** 传输层失败：可安全重试（protect/unprotect 都是幂等操作）。 */
    private static final class TransportFailure extends Exception {
        private final String userMessage;

        TransportFailure(String userMessage) {
            super(userMessage, null, false, false);
            this.userMessage = userMessage;
        }

        CloudTokenStorageException toStorageException() {
            return new CloudTokenStorageException(userMessage);
        }
    }

    /** DPAPI 或协议语义失败：不重试，失败闭合。 */
    private static final class DpapiFailure extends Exception {
        DpapiFailure(String message) {
            super(message, null, false, false);
        }
    }
}

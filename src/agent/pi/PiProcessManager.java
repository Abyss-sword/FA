package agent.pi;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pi 侧车进程生命周期与 JSONL 传输管理。
 *
 * <p>职责：启动独立进程（无 shell）、白名单环境、握手、按行收发、心跳/退出监测、
 * 关闭与故障上报。不做工具执行、不解析业务语义（由 {@link PiSidecarRuntime} 负责）。</p>
 *
 * <p><b>隔离边界</b>：这里只做进程级隔离（独立工作目录/HOME/环境白名单、无 shell）。
 * Windows AppContainer/Job Object 等 OS 级隔离未实现，未验证，不宣称安全隔离。</p>
 */
public final class PiProcessManager {

    /** 侧车事件回调（在读取线程/退出线程调用，实现方需自行串行化）。 */
    public interface Listener {
        void onMessage(Map<String, Object> message);

        void onExit(int exitCode);

        void onFailure(String code, String detail);
    }

    /** 侧车启动/协议错误。 */
    public static final class PiException extends RuntimeException {
        private final String code;

        public PiException(String code, String message) {
            super(message);
            this.code = code;
        }

        public PiException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private static final int MAX_STDERR_LINES = 40;

    private final PiConfig config;
    private final Object writeLock = new Object();
    private final Deque<String> stderrTail = new ArrayDeque<>();
    private final AtomicBoolean closing = new AtomicBoolean(false);
    private volatile CountDownLatch readyLatch = new CountDownLatch(1);
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "fa-pi-watchdog");
        thread.setDaemon(true);
        return thread;
    });
    private volatile Listener listener;
    private volatile Process process;
    private volatile BufferedWriter stdin;
    private volatile PiProtocol.Ready ready;
    private volatile String handshakeError;
    private volatile String failureCode;
    private volatile long lastInboundNanos = System.nanoTime();

    public PiProcessManager(PiConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("config 不能为空");
        }
        this.config = config;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public PiProtocol.Ready ready() {
        return ready;
    }

    public boolean isAlive() {
        Process current = process;
        return current != null && current.isAlive() && ready != null && failureCode == null;
    }

    public long pid() {
        Process current = process;
        return current == null ? -1 : current.pid();
    }

    /** 启动并完成 hello/ready 握手；失败时清理进程并抛明确异常。 */
    public synchronized PiProtocol.Ready start() {
        if (isAlive()) {
            return ready;
        }
        closeProcess();
        this.readyLatch = new CountDownLatch(1);
        CountDownLatch latch = this.readyLatch;
        if (!config.isRunnable()) {
            throw new PiException("PI_NOT_CONFIGURED", "Pi 侧车未启用或启动命令/脚本不存在");
        }
        try {
            if (config.workDir() != null) {
                Files.createDirectories(config.workDir());
            }
            if (config.agentDir() != null) {
                Files.createDirectories(config.agentDir());
            }
            if (config.workDir() != null) {
                Files.createDirectories(config.workDir().resolve("home-sandbox"));
                Files.createDirectories(config.workDir().resolve("tmp"));
            }
            ProcessBuilder builder = new ProcessBuilder(config.launchCommand());
            if (config.workDir() != null) {
                builder.directory(config.workDir().toFile());
            }
            builder.environment().clear();
            builder.environment().putAll(config.processEnvironment());
            builder.redirectErrorStream(false);
            Process started = builder.start();
            this.process = started;
            this.ready = null;
            this.handshakeError = null;
            this.failureCode = null;
            this.lastInboundNanos = System.nanoTime();
            this.stdin = new BufferedWriter(new OutputStreamWriter(started.getOutputStream(),
                    StandardCharsets.UTF_8));
            startReader(started);
            startStderrReader(started);
            startExitMonitor(started);
            startWatchdog(started);
            send(PiProtocol.hello("h-" + UUID.randomUUID()));
            boolean completed = latch.await(config.handshakeTimeoutMs(), TimeUnit.MILLISECONDS);
            if (!completed) {
                fail("HANDSHAKE_TIMEOUT", "侧车握手超时");
                throw new PiException("HANDSHAKE_TIMEOUT", "侧车握手超时");
            }
            if (ready == null) {
                String detail = handshakeError == null ? "侧车未返回 ready" : handshakeError;
                throw new PiException("HANDSHAKE_FAILED", detail);
            }
            if (!ready.capabilities().streaming() || ready.capabilities().tools().isEmpty()) {
                throw new PiException("CAPABILITIES_UNSUPPORTED",
                        "侧车能力不足（需要 streaming + tools）");
            }
            return ready;
        } catch (IOException e) {
            closeProcess();
            throw new PiException("PROCESS_START_FAILED", "无法启动 Pi 侧车进程", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closeProcess();
            throw new PiException("INTERRUPTED", "等待侧车握手时被中断", e);
        } catch (RuntimeException e) {
            closeProcess();
            throw e;
        }
    }

    /** 发送一条 JSONL 消息；进程不可用/写入失败抛 PiException。 */
    public void send(Map<String, Object> message) {
        BufferedWriter writer = stdin;
        Process current = process;
        if (writer == null || current == null || !current.isAlive()) {
            throw new PiException("PROCESS_NOT_RUNNING", "Pi 侧车未运行");
        }
        String line;
        try {
            line = PiProtocol.encode(message);
        } catch (IllegalArgumentException e) {
            throw new PiException("MESSAGE_INVALID", e.getMessage());
        }
        synchronized (writeLock) {
            try {
                writer.write(line);
                writer.write('\n');
                writer.flush();
            } catch (IOException e) {
                fail("WRITE_FAILED", "写入侧车失败");
                throw new PiException("WRITE_FAILED", "写入侧车失败", e);
            }
        }
    }

    /** 优雅关闭：shutdown→等待→destroy→kill；幂等。 */
    public void close() {
        closing.set(true);
        try {
            if (isAlive()) {
                try {
                    send(PiProtocol.shutdown());
                } catch (RuntimeException ignored) {
                    // 已退出/写入失败，继续强制清理
                }
            }
            Process current = process;
            if (current != null) {
                if (!current.waitFor(500, TimeUnit.MILLISECONDS)) {
                    current.destroy();
                    if (!current.waitFor(1_000, TimeUnit.MILLISECONDS)) {
                        current.destroyForcibly();
                    }
                }
                try {
                    current.waitFor(2_000, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            closeProcess();
            watchdog.shutdownNow();
        }
    }

    private void startReader(Process started) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    started.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    // 旧进程的读取线程不能影响重启后的新进程（握手/事件/失败状态）
                    if (process != started) {
                        break;
                    }
                    lastInboundNanos = System.nanoTime();
                    handleInbound(started, line);
                }
            } catch (IOException ignored) {
                // 进程退出时流关闭属正常；退出由 waitFor 处理
            }
        }, "fa-pi-stdout");
        thread.setDaemon(true);
        thread.start();
    }

    private void startStderrReader(Process started) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    started.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    synchronized (stderrTail) {
                        stderrTail.addLast(line);
                        while (stderrTail.size() > MAX_STDERR_LINES) {
                            stderrTail.removeFirst();
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }, "fa-pi-stderr");
        thread.setDaemon(true);
        thread.start();
    }

    private void startExitMonitor(Process started) {
        Thread thread = new Thread(() -> {
            int exitCode;
            try {
                exitCode = started.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                exitCode = -1;
            }
            if (process != started || closing.get()) {
                return;
            }
            failureCode = failureCode == null ? "PROCESS_EXIT" : failureCode;
            readyLatch.countDown();
            Listener current = listener;
            if (current != null) {
                current.onExit(exitCode);
            }
        }, "fa-pi-exit");
        thread.setDaemon(true);
        thread.start();
    }

    private void startWatchdog(Process started) {
        watchdog.scheduleAtFixedRate(() -> {
            if (process != started || !isAlive()) {
                return;
            }
            long silenceMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastInboundNanos);
            if (silenceMs > config.heartbeatTimeoutMs()) {
                fail("HEARTBEAT_TIMEOUT", "侧车心跳静默 " + silenceMs + "ms");
            }
        }, config.heartbeatTimeoutMs() / 2, config.heartbeatTimeoutMs() / 2,
                TimeUnit.MILLISECONDS);
    }

    private void handleInbound(Process source, String line) {
        if (process != source) {
            return;
        }
        Map<String, Object> message;
        try {
            message = PiProtocol.parse(line);
        } catch (IllegalArgumentException e) {
            fail("PROTOCOL_ERROR", "侧车消息非法：" + e.getMessage());
            return;
        }
        String type = String.valueOf(message.get("type"));
        if ("ready".equals(type)) {
            PiProtocol.Ready parsed = PiProtocol.parseReady(message);
            if (parsed != null && parsed.protocolVersion() == PiProtocol.VERSION) {
                ready = parsed;
                readyLatch.countDown();
            } else {
                handshakeError = "ready 协议版本不匹配";
                readyLatch.countDown();
            }
            return;
        }
        if ("error".equals(type) && ready == null) {
            String code = String.valueOf(message.getOrDefault("code", "PROTOCOL_ERROR"));
            String detail = String.valueOf(message.getOrDefault("message", "侧车返回错误"));
            handshakeError = code + ": " + detail;
            if (Boolean.TRUE.equals(message.get("fatal"))) {
                fail(code, detail);
            }
            readyLatch.countDown();
            return;
        }
        Listener current = listener;
        if (current != null) {
            try {
                current.onMessage(message);
            } catch (RuntimeException failure) {
                fail("LISTENER_ERROR", "处理侧车消息失败");
            }
        }
    }

    private void fail(String code, String detail) {
        if (failureCode != null) {
            return;
        }
        failureCode = code;
        readyLatch.countDown();
        Process current = process;
        if (current != null && current.isAlive()) {
            current.destroy();
            try {
                current.waitFor(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Listener target = listener;
        if (target != null) {
            target.onFailure(code, detail);
        }
    }

    private void closeProcess() {
        Process current = process;
        process = null;
        stdin = null;
        if (current != null) {
            if (current.isAlive()) {
                current.destroyForcibly();
            }
            try {
                current.waitFor(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
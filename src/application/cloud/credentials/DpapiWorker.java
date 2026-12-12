package application.cloud.credentials;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 常驻 PowerShell DPAPI worker 进程（3.4-C C5）。
 *
 * <p>进程只启动一次（冷启动），随后通过 stdin/stdout 的行协议复用
 * {@code ProtectedData}；请求/响应都只走管道，不落文件、不进 argv、不进日志。</p>
 *
 * <p>协议（ASCII，均为单行）：</p>
 * <ul>
 *   <li>worker 就绪后输出 {@code READY}；</li>
 *   <li>请求：{@code P|U <seq> <base64>}（P=protect，U=unprotect）；</li>
 *   <li>成功：{@code OK <seq> <base64>}；DPAPI 失败：{@code ERR <seq>}；</li>
 *   <li>退出：{@code Q <seq>}，或 stdin 关闭（Java 进程退出）。</li>
 * </ul>
 *
 * <p>stdout 由虚拟线程持续读取，响应行进入队列；请求线程只在队列上等待，
 * 因此单次卡死可以被超时打断（超时后由 {@link DpapiPowerShell} 关闭并重建进程）。
 * stderr 只排空丢弃，从不拼进异常或日志。</p>
 */
final class DpapiWorker implements AutoCloseable {

    static final String READY_LINE = "READY";

    private static final int MAX_RESPONSE_LINE_CHARS = 12 * 1024 * 1024;
    private static final long CLOSE_GRACE_MILLIS = 2_000L;
    private static final long FORCED_WAIT_MILLIS = 1_000L;

    /** stdout 的一行；{@code endOfStream} 表示管道 EOF（子进程退出）。 */
    private record Line(String text, boolean endOfStream) {
    }

    private final Process process;
    private final BufferedWriter input;
    private final BlockingQueue<Line> responseLines = new LinkedBlockingQueue<>();
    private final AtomicBoolean closing = new AtomicBoolean(false);
    private volatile boolean eof;

    private DpapiWorker(Process process) {
        this.process = process;
        this.input = new BufferedWriter(
                new OutputStreamWriter(process.getOutputStream(), StandardCharsets.US_ASCII), 1 << 16);
        Thread.ofVirtual().name("fa-dpapi-stdout").start(this::readStdout);
        Thread.ofVirtual().name("fa-dpapi-stderr").start(this::drainStderr);
    }

    /**
     * 启动 worker 并等待 READY。
     *
     * @throws IOException 进程无法启动、启动超时、启动前退出或协议失步；
     *                     异常消息只会是 {@code start-failed}/{@code ready-timeout}/
     *                     {@code worker-exited}/{@code protocol-desync} 等固定代码
     */
    static DpapiWorker start(String executable, String script, long startupTimeoutMillis)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(executable, "-NoProfile", "-NonInteractive",
                "-NoLogo", "-ExecutionPolicy", "Bypass", "-Command", script);
        builder.redirectErrorStream(false);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new IOException("start-failed", e);
        }
        DpapiWorker worker = new DpapiWorker(process);
        try {
            worker.awaitReady(startupTimeoutMillis);
            return worker;
        } catch (IOException | InterruptedException | RuntimeException e) {
            worker.close();
            throw e;
        }
    }

    private void awaitReady(long timeoutMillis) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        int ignored = 0;
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new IOException("ready-timeout");
            }
            Line line = responseLines.poll(remaining, TimeUnit.NANOSECONDS);
            if (line == null) {
                throw new IOException("ready-timeout");
            }
            if (line.endOfStream()) {
                throw new IOException("worker-exited");
            }
            if (READY_LINE.equals(line.text())) {
                return;
            }
            if (++ignored > 32) {
                throw new IOException("protocol-desync");
            }
        }
    }

    /** 发送一行请求并 flush；调用方负责串行化。 */
    void send(String line) throws IOException {
        if (eof) {
            throw new IOException("worker-eof");
        }
        synchronized (input) {
            input.write(line);
            input.write('\n');
            input.flush();
        }
    }

    /**
     * 读取一行响应；只返回一行，不解析协议语义。
     *
     * @throws IOException {@code response-timeout}/{@code worker-exited}/{@code response-too-large}
     */
    String readResponse(long timeoutMillis) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new IOException("response-timeout");
            }
            Line line = responseLines.poll(remaining, TimeUnit.NANOSECONDS);
            if (line == null) {
                throw new IOException("response-timeout");
            }
            if (line.endOfStream()) {
                throw new IOException("worker-exited");
            }
            if (line.text().length() > MAX_RESPONSE_LINE_CHARS) {
                throw new IOException("response-too-large");
            }
            return line.text();
        }
    }

    boolean isAlive() {
        return !eof && !closing.get() && process.isAlive();
    }

    long pid() {
        return process.pid();
    }

    /** 立即强杀（仅测试故障注入使用）；生产路径走 {@link #close()} 优雅退出。 */
    void destroyForcibly() {
        closing.set(true);
        process.destroyForcibly();
        try {
            process.waitFor(FORCED_WAIT_MILLIS * 5, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        if (process.isAlive()) {
            try {
                synchronized (input) {
                    input.write("Q 0\n");
                    input.flush();
                }
            } catch (IOException ignored) {
                // 管道已断：直接进入强制终止
            }
            try {
                if (!process.waitFor(CLOSE_GRACE_MILLIS, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(FORCED_WAIT_MILLIS, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
        try {
            input.close();
        } catch (IOException ignored) {
            // 关闭失败不影响失败闭合；子进程已退出或已被强杀
        }
    }

    private void readStdout() {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.US_ASCII))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.length() > MAX_RESPONSE_LINE_CHARS) {
                    eof = true;
                    responseLines.offer(new Line(null, true));
                    return;
                }
                responseLines.offer(new Line(line, false));
            }
        } catch (IOException ignored) {
            // 进程退出/管道关闭；EOF 由 finally 上报
        } finally {
            eof = true;
            responseLines.offer(new Line(null, true));
        }
    }

    /** stderr 只排空丢弃；绝不保存内容、绝不拼进异常或日志。 */
    private void drainStderr() {
        byte[] buffer = new byte[8192];
        try (InputStream stream = process.getErrorStream()) {
            while (stream.read(buffer) != -1) {
                // 丢弃
            }
        } catch (IOException ignored) {
            // 进程被销毁/流关闭；出口状态由 stdout EOF/退出码分支处理
        }
    }
}

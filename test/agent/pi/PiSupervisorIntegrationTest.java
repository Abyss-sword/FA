package agent.pi;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Windows Job Object 监督器：进程树随监督器终止而终止（无 shell）。 */
class PiSupervisorIntegrationTest {

    private static Path findNode() {
        for (String candidate : List.of("C:\\Program Files\\nodejs\\node.exe",
                "C:\\Program Files (x86)\\nodejs\\node.exe")) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        return null;
    }

    @Test
    @DisplayName("AppContainer 配置包装命令；profile 不可用时监督器 fail-closed") 
    void appContainerLaunchWrapsAndFailsClosed() throws Exception {
        Path supervisor = Path.of("agent-sidecar", "production", "fa-pi-supervisor.exe")
                .toAbsolutePath();
        assumeTrue(Files.isRegularFile(supervisor), "监督器未构建，跳过");
        PiConfig config = new PiConfig(true, List.of("node", "script.js"), null, null,
                5_000L, 5_000L, Map.of("PI_SIDECAR_APPCONTAINER_PROFILE",
                        "FitnessAnalyzer.PiAgent.NoSuchProfile"), supervisor);
        List<String> launch = config.launchCommand();
        assertEquals("--appcontainer", launch.get(1));
        assertEquals("FitnessAnalyzer.PiAgent.NoSuchProfile", launch.get(2));
        assertEquals("--", launch.get(3));
        Process process = new ProcessBuilder(launch).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "监督器应立即失败退出");
        assertTrue(output.contains("AppContainer profile") || output.contains("unavailable"),
                "应输出明确 AppContainer 不可用：" + output);
    }

    @Test
    @DisplayName("监督器终止时 Job Object 杀死子进程树")
    void supervisorKillsProcessTree() throws Exception {
        Path supervisor = Path.of("agent-sidecar", "production", "fa-pi-supervisor.exe")
                .toAbsolutePath();
        assumeTrue(Files.isRegularFile(supervisor), "监督器未构建，跳过");
        Path node = findNode();
        assumeTrue(node != null, "本机无 Node.js，跳过");
        Path script = Files.createTempFile("fa-pi-job-child", ".js");
        Files.writeString(script, String.join("\n",
                "const {spawn} = require('child_process');",
                "const child = spawn(process.execPath, ['-e', 'setInterval(()=>{}, 1000)'], {stdio: 'ignore'});",
                "console.log(JSON.stringify({pid: process.pid, child: child.pid}));",
                "setInterval(()=>{}, 1000);",
                ""), StandardCharsets.UTF_8);
        ProcessBuilder builder = new ProcessBuilder(List.of(supervisor.toString(), "--",
                node.toString(), script.toString()));
        builder.redirectErrorStream(false);
        Process process = builder.start();
        long childPid;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            assertTrue(line != null && line.contains("child"), "应输出子进程 pid：" + line);
            int start = line.indexOf("\"child\":") + 8;
            int end = line.indexOf('}', start);
            childPid = Long.parseLong(line.substring(start, end).trim());
        }
        assertTrue(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false),
                "子进程应先存活");
        process.destroy();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "监督器应退出");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        boolean dead = false;
        while (System.nanoTime() < deadline) {
            if (!ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false)) {
                dead = true;
                break;
            }
            Thread.sleep(200);
        }
        assertTrue(dead, "Job Object 应在监督器退出后杀死子进程树");
        Files.deleteIfExists(script);
    }
}

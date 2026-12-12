package identity;

import app.SingleInstanceGuard;
import util.StoragePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 持有根级单实例锁的子进程：写出 ready 文件后保持进程存活，供父进程验证跨进程互斥。 */
public final class LockProbeMain {

    private LockProbeMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: LockProbeMain <rootDir> <readyFile>");
            System.exit(2);
        }
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        Path readyFile = Path.of(args[1]).toAbsolutePath().normalize();
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        StoragePaths.resetForTesting();
        boolean acquired = SingleInstanceGuard.acquire();
        Files.writeString(readyFile, "acquired=" + acquired + "\n", StandardCharsets.UTF_8);
        Thread.sleep(60000L);
    }
}

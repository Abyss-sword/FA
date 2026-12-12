package cloud.support;

import java.io.IOException;
import java.net.ServerSocket;

/** 测试辅助：拿到一个当前空闲的 127.0.0.1 端口。 */
public final class FreePorts {

    private FreePorts() {
    }

    public static int freePort() {
        try (ServerSocket socket = new ServerSocket(0, 1,
                java.net.InetAddress.getByAddress(new byte[]{127, 0, 0, 1}))) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException("无法找到空闲端口", e);
        }
    }
}

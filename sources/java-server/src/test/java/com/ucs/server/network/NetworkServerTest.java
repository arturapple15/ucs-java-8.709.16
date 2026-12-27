package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NetworkServerTest {

    @Test
    void startsAcceptsFrameAndClosesGracefully() throws Exception {
        int port = findFreePort();
        ServerConfig config = new ServerConfig(port, "8.709.16", 2000, false);
        NetworkServer server = new NetworkServer(config);

        server.start();
        try {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2_000);
                socket.setSoTimeout(300);

                byte[] wire = HexFormat.of().parseHex("123400000500010A0B0C0D0E");
                socket.getOutputStream().write(wire);
                socket.getOutputStream().flush();

                // No protocol handler replies yet, so a timeout (not EOF) proves the connection
                // stayed open after the frame went through the Netty pipeline.
                assertThrows(SocketTimeoutException.class, () -> socket.getInputStream().read());
            }
        } finally {
            server.close();
        }

        // close() is idempotent and releases the listening port.
        assertDoesNotThrow(server::close);
        try (ServerSocket probe = new ServerSocket()) {
            probe.setReuseAddress(true);
            assertDoesNotThrow(() -> probe.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port)));
        }
    }

    @Test
    void awaitsCloseReturnsWhenClosed() throws Exception {
        int port = findFreePort();
        NetworkServer server = new NetworkServer(new ServerConfig(port, "8.709.16", 10, false));
        server.start();

        Thread closer = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            server.close();
        }, "test-server-closer");
        closer.start();

        // Should return promptly after closer invokes close(), not hang on Netty event loops.
        server.awaitClose();
        closer.join(5_000);
        assertDoesNotThrow(server::close);
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}

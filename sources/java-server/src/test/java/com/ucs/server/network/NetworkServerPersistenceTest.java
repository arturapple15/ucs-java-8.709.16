package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.json.Json;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NetworkServerPersistenceTest {

    @TempDir
    Path tempDir;

    @Test
    void periodicAutoSavePersistsDirtyPlayerWhileServerRuns() throws Exception {
        Path playersDir = tempDir.resolve("players");
        AccountStore store = AccountStore.open(playersDir);
        PlayerState player = store.loginPlayer(9001L, 0L, "tok", "EN");
        player.rename("AutoSaved");

        NetworkServer server = new NetworkServer(
                new ServerConfig(findFreePort(), "8.709.16", 10, false), store, 1);
        server.start();
        try {
            Path file = playersDir.resolve("9001.json");
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (!Files.isRegularFile(file) && System.nanoTime() < deadline) {
                Thread.sleep(100);
            }
            assertTrue(Files.isRegularFile(file), "periodic save must create players/<userId>.json");
            Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            assertEquals("AutoSaved", Json.getObject(root, "account").get("name"));
        } finally {
            server.close();
        }
    }

    @Test
    void shutdownSavesDirtyPlayerEvenBeforeInterval() throws Exception {
        Path playersDir = tempDir.resolve("players");
        AccountStore store = AccountStore.open(playersDir);
        PlayerState player = store.loginPlayer(9002L, 0L, "tok", "EN");
        player.rename("OnShutdown");

        NetworkServer server = new NetworkServer(
                new ServerConfig(findFreePort(), "8.709.16", 10, false), store, 3600);
        server.start();
        server.close();

        Path file = playersDir.resolve("9002.json");
        assertTrue(Files.isRegularFile(file), "shutdown must save loaded players");
        Map<String, Object> root = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        assertEquals("OnShutdown", Json.getObject(root, "account").get("name"));
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}

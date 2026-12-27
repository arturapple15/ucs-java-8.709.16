package com.ucs.server.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void loadsMinimalConfigValues() throws IOException {
        Path file = tempDir.resolve("config.properties");
        Files.writeString(file, """
                ServerPort=9444
                ClientVersion=8.709.16
                MaxOnlinePlayers=1500
                ProxyProtocolV1=false
                """);

        ServerConfig config = ServerConfig.load(file);

        assertEquals(9444, config.port());
        assertEquals("8.709.16", config.clientVersion());
        assertEquals(1500, config.maxOnlinePlayers());
        assertFalse(config.proxyProtocolV1());
        assertFalse(config.disableTrainingCommands());
        assertFalse(config.disableHeroHealthCommand());
    }

    @Test
    void usesRequestedDefaultsWhenFileOrKeysAreMissing() throws IOException {
        ServerConfig defaults = ServerConfig.load(tempDir.resolve("missing.properties"));
        assertEquals(9339, defaults.port());
        assertEquals("8.709.16", defaults.clientVersion());
        assertEquals(2000, defaults.maxOnlinePlayers());
        assertFalse(defaults.proxyProtocolV1());

        Path partial = tempDir.resolve("partial.properties");
        Files.writeString(partial, "ProxyProtocolV1=true\n"
                + "DisableTrainingCommands=true\n"
                + "DisableHeroHealthCommand=true\n");
        ServerConfig loaded = ServerConfig.load(partial);
        assertEquals(9339, loaded.port());
        assertEquals("8.709.16", loaded.clientVersion());
        assertEquals(2000, loaded.maxOnlinePlayers());
        assertTrue(loaded.proxyProtocolV1());
        assertTrue(loaded.disableTrainingCommands());
        assertTrue(loaded.disableHeroHealthCommand());
    }

    @Test
    void rejectsMalformedValues() throws IOException {
        Path badPort = tempDir.resolve("bad-port.properties");
        Files.writeString(badPort, "ServerPort=abc\n");
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.load(badPort));

        Path outOfRange = tempDir.resolve("out-of-range.properties");
        Files.writeString(outOfRange, "ServerPort=70000\n");
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.load(outOfRange));

        Path badBoolean = tempDir.resolve("bad-boolean.properties");
        Files.writeString(badBoolean, "ProxyProtocolV1=yes\n");
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.load(badBoolean));
    }
}

package com.ucs.server.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;

/**
 * Minimal server configuration ported from {@code config.ucs}.
 *
 * <p>Property names stay identical to the C# appSettings keys so the values can be
 * compared with the original server without translation.</p>
 */
public record ServerConfig(int port, String clientVersion, int maxOnlinePlayers, boolean proxyProtocolV1,
                           boolean disableLoginAvatarStream, boolean disableNpcAvatarOverride,
                           boolean disableTrainingCommands, boolean disableHeroHealthCommand) {

    private static final Logger LOG = LoggerFactory.getLogger(ServerConfig.class);

    public static final int DEFAULT_PORT = 9339;
    public static final String DEFAULT_CLIENT_VERSION = "8.709.16";
    public static final int DEFAULT_MAX_ONLINE_PLAYERS = 2000;
    public static final boolean DEFAULT_PROXY_PROTOCOL_V1 = false;
    public static final boolean DEFAULT_DISABLE_LOGIN_AVATAR_STREAM = false;
    public static final boolean DEFAULT_DISABLE_NPC_AVATAR_OVERRIDE = false;
    public static final boolean DEFAULT_DISABLE_TRAINING_COMMANDS = false;
    public static final boolean DEFAULT_DISABLE_HERO_HEALTH_COMMAND = false;

    /** Backwards-compatible constructor used by tests/embedders with the original four keys. */
    public ServerConfig(int port, String clientVersion, int maxOnlinePlayers, boolean proxyProtocolV1) {
        this(port, clientVersion, maxOnlinePlayers, proxyProtocolV1,
                DEFAULT_DISABLE_LOGIN_AVATAR_STREAM, DEFAULT_DISABLE_NPC_AVATAR_OVERRIDE,
                DEFAULT_DISABLE_TRAINING_COMMANDS, DEFAULT_DISABLE_HERO_HEALTH_COMMAND);
    }

    public ServerConfig {
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("ServerPort must be in range 1..65535, got " + port);
        }
        if (clientVersion == null || clientVersion.trim().isEmpty()) {
            throw new IllegalArgumentException("ClientVersion must not be blank");
        }
        if (maxOnlinePlayers < 1) {
            throw new IllegalArgumentException("MaxOnlinePlayers must be positive, got " + maxOnlinePlayers);
        }
        clientVersion = clientVersion.trim();
    }

    public static ServerConfig defaults() {
        return new ServerConfig(DEFAULT_PORT, DEFAULT_CLIENT_VERSION, DEFAULT_MAX_ONLINE_PLAYERS,
                DEFAULT_PROXY_PROTOCOL_V1, DEFAULT_DISABLE_LOGIN_AVATAR_STREAM,
                DEFAULT_DISABLE_NPC_AVATAR_OVERRIDE, DEFAULT_DISABLE_TRAINING_COMMANDS,
                DEFAULT_DISABLE_HERO_HEALTH_COMMAND);
    }

    /**
     * Loads configuration from a UTF-8 properties file. Missing file or missing keys fall back
     * to defaults, but malformed values are rejected instead of silently ignored.
     */
    public static ServerConfig load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");

        Properties properties = new Properties();
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        } else {
            LOG.warn("Config file {} not found, using defaults", path.toAbsolutePath());
        }

        return new ServerConfig(
                readInt(properties, "ServerPort", DEFAULT_PORT),
                readString(properties, "ClientVersion", DEFAULT_CLIENT_VERSION),
                readInt(properties, "MaxOnlinePlayers", DEFAULT_MAX_ONLINE_PLAYERS),
                readBoolean(properties, "ProxyProtocolV1", DEFAULT_PROXY_PROTOCOL_V1),
                readBoolean(properties, "DisableLoginAvatarStream", DEFAULT_DISABLE_LOGIN_AVATAR_STREAM),
                readBoolean(properties, "DisableNpcAvatarOverride", DEFAULT_DISABLE_NPC_AVATAR_OVERRIDE),
                readBoolean(properties, "DisableTrainingCommands", DEFAULT_DISABLE_TRAINING_COMMANDS),
                readBoolean(properties, "DisableHeroHealthCommand", DEFAULT_DISABLE_HERO_HEALTH_COMMAND)
        );
    }

    private static String readString(Properties properties, String key, String defaultValue) {
        String value = properties.getProperty(key);
        return value == null ? defaultValue : value.trim();
    }

    private static int readInt(Properties properties, String key, int defaultValue) {
        String value = properties.getProperty(key);
        if (value == null || value.trim().isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + key + ": '" + value + "'", e);
        }
    }

    private static boolean readBoolean(Properties properties, String key, boolean defaultValue) {
        String value = properties.getProperty(key);
        if (value == null || value.trim().isEmpty()) {
            return defaultValue;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Invalid boolean for " + key + ": '" + value + "'");
        };
    }
}

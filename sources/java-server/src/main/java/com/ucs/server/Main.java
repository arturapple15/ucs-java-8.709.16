package com.ucs.server;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.ClanStore;
import com.ucs.server.network.NetworkServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Entry point for the Java server skeleton.
 *
 * <p>Config path resolution: first command-line argument, otherwise the {@code ucs.config}
 * system property, otherwise {@code config.properties} in the current working directory.</p>
 */
public final class Main {

    static {
        // Resolve the log directory before SLF4J/logback initializes the static logger below.
        // Default base directory is the parent of players/ (the server working directory);
        // the log file therefore sits next to the players/ and clans/ folders.
        String configuredLogDir = System.getProperty("ucs.logDir");
        if (configuredLogDir == null || configuredLogDir.trim().isEmpty()) {
            Path playersDir = java.nio.file.Paths.get(System.getProperty("ucs.playersDir", "players"))
                    .toAbsolutePath().normalize();
            Path baseDir = playersDir.getParent();
            if (baseDir == null) {
                baseDir = java.nio.file.Paths.get(".").toAbsolutePath().normalize();
            }
            System.setProperty("ucs.logDir", baseDir.toString());
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private Main() {
    }

    public static void main(String[] args) {
        Path configPath = resolveConfigPath(args);

        ServerConfig config;
        try {
            config = ServerConfig.load(configPath);
        } catch (IOException | IllegalArgumentException e) {
            LOG.error("Failed to load configuration from {}", configPath.toAbsolutePath(), e);
            System.exit(1);
            return;
        }

        LOG.info("Loaded config from {}: ServerPort={}, ClientVersion={}, MaxOnlinePlayers={}, ProxyProtocolV1={}",
                configPath.toAbsolutePath(), config.port(), config.clientVersion(),
                config.maxOnlinePlayers(), config.proxyProtocolV1());

        Path playersDir = java.nio.file.Paths.get(System.getProperty("ucs.playersDir", "players"));
        AccountStore accountStore = AccountStore.open(playersDir);
        LOG.info("Player files directory: {}", playersDir.toAbsolutePath());

        Path clansDir = java.nio.file.Paths.get(System.getProperty("ucs.clansDir", "clans"));
        ClanStore clanStore = ClanStore.open(clansDir);
        LOG.info("Clan files directory: {}", clansDir.toAbsolutePath());

        NetworkServer server = new NetworkServer(config, accountStore, clanStore);
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "ucs-shutdown"));

        try {
            server.start();
            server.awaitClose();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.info("Server thread interrupted, shutting down");
            server.close();
        } catch (RuntimeException e) {
            LOG.error("Server terminated with an error", e);
            server.close();
            System.exit(1);
        }
    }

    private static Path resolveConfigPath(String[] args) {
        if (args.length > 0 && !args[0].trim().isEmpty()) {
            return java.nio.file.Paths.get(args[0]);
        }
        String configuredPath = System.getProperty("ucs.config");
        if (configuredPath != null && !configuredPath.trim().isEmpty()) {
            return java.nio.file.Paths.get(configuredPath);
        }
        return java.nio.file.Paths.get("config.properties");
    }
}

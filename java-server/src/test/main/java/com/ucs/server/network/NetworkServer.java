package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.config.ServerVersion;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.ClanStore;
import com.ucs.server.protocol.FrameDecoder;
import com.ucs.server.protocol.FrameEncoder;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Netty TCP server for the skeleton. Pipeline: frame decoder -> frame encoder -> placeholder handler.
 * Shutdown closes the listening channel and then gracefully stops both event loop groups.
 */
public final class NetworkServer implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(NetworkServer.class);

    private static final int BACKLOG = 200;
    private static final long SHUTDOWN_QUIET_PERIOD_SECONDS = 0L;
    private static final long SHUTDOWN_TIMEOUT_SECONDS = 5L;
    private static final long DEFAULT_AUTOSAVE_INTERVAL_SECONDS = 30L;

    private final ServerConfig config;
    private final ServerVersion serverVersion;
    private final AccountStore accountStore;
    private final ClanStore clanStore;
    private final long autoSaveIntervalSeconds;
    private final AtomicInteger onlinePlayers = new AtomicInteger();
    private final ChatHub chatHub = new ChatHub();
    private final EventLoopGroup bossGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    private final EventLoopGroup workerGroup = new MultiThreadIoEventLoopGroup(NioIoHandler.newFactory());
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private ScheduledExecutorService autoSaveExecutor;

    private volatile Channel serverChannel;

    private static ClanStore defaultClanStore() {
        return ClanStore.open(java.nio.file.Paths.get(System.getProperty("ucs.clansDir", "clans")));
    }

    public NetworkServer(ServerConfig config) {
        this(config, new AccountStore(), defaultClanStore());
    }

    public NetworkServer(ServerConfig config, AccountStore accountStore) {
        this(config, accountStore, defaultClanStore(), DEFAULT_AUTOSAVE_INTERVAL_SECONDS);
    }

    public NetworkServer(ServerConfig config, AccountStore accountStore, ClanStore clanStore) {
        this(config, accountStore, clanStore, DEFAULT_AUTOSAVE_INTERVAL_SECONDS);
    }

    NetworkServer(ServerConfig config, AccountStore accountStore, long autoSaveIntervalSeconds) {
        this(config, accountStore, defaultClanStore(), autoSaveIntervalSeconds);
    }

    NetworkServer(ServerConfig config, AccountStore accountStore, ClanStore clanStore,
                  long autoSaveIntervalSeconds) {
        this.config = Objects.requireNonNull(config, "config");
        this.serverVersion = ServerVersion.parse(config.clientVersion());
        this.accountStore = Objects.requireNonNull(accountStore, "accountStore");
        this.clanStore = Objects.requireNonNull(clanStore, "clanStore");
        if (autoSaveIntervalSeconds <= 0) {
            throw new IllegalArgumentException("autoSaveIntervalSeconds must be positive");
        }
        this.autoSaveIntervalSeconds = autoSaveIntervalSeconds;
    }

    /**
     * Binds the configured port and returns after the listening socket is ready.
     */
    public synchronized void start() throws InterruptedException {
        if (serverChannel != null) {
            throw new IllegalStateException("Server is already started");
        }
        if (closed.get()) {
            throw new IllegalStateException("Server is already closed");
        }

        if (config.proxyProtocolV1()) {
            LOG.warn("ProxyProtocolV1=true is present in config, but PROXY protocol handling is not implemented yet");
        }

        ServerBootstrap bootstrap = new ServerBootstrap();
        bootstrap.group(bossGroup, workerGroup)
                .channel(NioServerSocketChannel.class)
                .option(ChannelOption.SO_BACKLOG, BACKLOG)
                .option(ChannelOption.SO_REUSEADDR, true)
                .childOption(ChannelOption.TCP_NODELAY, true)
                .childOption(ChannelOption.SO_KEEPALIVE, true)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline()
                                .addLast("frameDecoder", new FrameDecoder())
                                .addLast("frameEncoder", new FrameEncoder())
                                .addLast("frameHandler", new FrameHandler(
                                        config, serverVersion, accountStore, clanStore,
                                        onlinePlayers, chatHub));
                    }
                });

        ChannelFuture bindFuture = bootstrap.bind(config.port()).await();
        if (!bindFuture.isSuccess()) {
            Throwable cause = bindFuture.cause();
            close();
            throw new IllegalStateException("Failed to bind TCP port " + config.port(), cause);
        }

        serverChannel = bindFuture.channel();
        LOG.info("UCS Java server listening on port {} (clientVersion={}, maxOnlinePlayers={}, proxyProtocolV1={})",
                config.port(), config.clientVersion(), config.maxOnlinePlayers(), config.proxyProtocolV1());
        if (accountStore.isPersistent()) {
            startAutoSave();
            LOG.info("Player persistence enabled: {} (autosave every {}s)",
                    accountStore.playersDirectory().toAbsolutePath(), autoSaveIntervalSeconds);
        }
    }

    private void startAutoSave() {
        autoSaveExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "ucs-autosave");
            thread.setDaemon(true);
            return thread;
        });
        autoSaveExecutor.scheduleWithFixedDelay(() -> {
            try {
                accountStore.saveDirtyPlayers();
            } catch (RuntimeException e) {
                LOG.warn("Periodic player save failed", e);
            }
        }, autoSaveIntervalSeconds, autoSaveIntervalSeconds, TimeUnit.SECONDS);
    }

    /**
     * Blocks the calling thread until the listening channel is closed.
     */
    public void awaitClose() throws InterruptedException {
        Channel channel = serverChannel;
        if (channel == null) {
            throw new IllegalStateException("Server is not started");
        }
        channel.closeFuture().sync();
    }

    /**
     * Idempotent graceful shutdown: stops accepting connections, closes the server channel,
     * then lets both event loop groups finish their pending tasks within the timeout.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }

        if (autoSaveExecutor != null) {
            autoSaveExecutor.shutdownNow();
        }

        Channel channel = serverChannel;
        if (channel != null) {
            channel.close().syncUninterruptibly();
        }

        bossGroup.shutdownGracefully(SHUTDOWN_QUIET_PERIOD_SECONDS, SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .syncUninterruptibly();
        workerGroup.shutdownGracefully(SHUTDOWN_QUIET_PERIOD_SECONDS, SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .syncUninterruptibly();
        accountStore.saveAllLoadedPlayers();
        clanStore.saveAll();

        LOG.info("UCS Java server stopped");
    }
}

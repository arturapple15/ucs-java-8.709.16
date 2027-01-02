package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.config.ServerVersion;
import com.ucs.server.crypto.CryptoException;
import com.ucs.server.crypto.DecryptedLogin;
import com.ucs.server.crypto.SessionCrypto;
import com.ucs.server.crypto.SessionState;
import com.ucs.server.data.GameData;
import com.ucs.server.game.BattleSession;
import com.ucs.server.game.ClanCommandHooks;
import com.ucs.server.game.CommandDispatcher;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.Clan;
import com.ucs.server.model.ClanStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.AllianceDataMessage;
import com.ucs.server.packets.AllianceFullEntryMessage;
import com.ucs.server.packets.AllianceListMessage;
import com.ucs.server.packets.AllianceStreamEntryMessage;
import com.ucs.server.packets.AllianceStreamEntryRemovedMessage;
import com.ucs.server.packets.AllianceStreamMessage;
import com.ucs.server.packets.AllianceWarHistoryMessage;
import com.ucs.server.packets.AddToBookmarkMessage;
import com.ucs.server.packets.AskForAvatarProfileMessage;
import com.ucs.server.packets.AskForBookmarkMessage;
import com.ucs.server.packets.AttackNpcMessage;
import com.ucs.server.packets.AvailableServerCommandMessage;
import com.ucs.server.packets.AvatarNameChangeOkMessage;
import com.ucs.server.packets.AvatarProfileMessage;
import com.ucs.server.packets.AvatarStreamEntryRemovedMessage;
import com.ucs.server.packets.AvatarStreamMessage;
import com.ucs.server.packets.BookmarkListMessage;
import com.ucs.server.packets.BookmarkMessage;
import com.ucs.server.packets.ChangeAvatarNameMessage;
import com.ucs.server.packets.EnemyHomeDataMessage;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.packets.FriendListMessage;
import com.ucs.server.packets.FriendListUpdateMessage;
import com.ucs.server.packets.GetDeviceTokenMessage;
import com.ucs.server.packets.GlobalChatLineMessage;
import com.ucs.server.packets.GoHomeMessage;
import com.ucs.server.packets.HandshakeSuccessMessage;
import com.ucs.server.packets.JoinableAllianceListMessage;
import com.ucs.server.packets.KeepAliveMessage;
import com.ucs.server.packets.KeepAliveOkMessage;
import com.ucs.server.packets.LeaderboardMessages;
import com.ucs.server.packets.LoginFailedMessage;
import com.ucs.server.packets.LoginOkMessage;
import com.ucs.server.packets.LoginRequest;
import com.ucs.server.packets.NpcDataMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.packets.RemoveFromBookmarkMessage;
import com.ucs.server.packets.SendGlobalChatLineMessage;
import com.ucs.server.packets.SessionRequest;
import com.ucs.server.packets.SetDeviceTokenMessage;
import com.ucs.server.packets.VisitedHomeDataMessage;
import com.ucs.server.json.Json;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.protocol.Frame;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-connection protocol handler wired into the Netty pipeline by {@link NetworkServer}.
 *
 * <p>Implemented flow (C# packet IDs):</p>
 * <ul>
 *   <li>10100 SessionRequest -> 20100 HandshakeSuccess (plaintext);</li>
 *   <li>10101 LoginMessage -> 20104 LoginOkMessage + 24411 AvatarStreamMessage + 24101 OwnHomeDataMessage
 *       + 24340 BookmarkMessage, or 20103 LoginFailedMessage;</li>
 *   <li>10108 KeepAliveMessage -> 20108 KeepAliveOkMessage;</li>
 *   <li>10113 GetDeviceTokenMessage -> 20113 SetDeviceTokenMessage;</li>
 *   <li>10212 ChangeAvatarNameMessage -> 24111 AvatarNameChangeOkMessage;</li>
 *   <li>14341 AskForBookmarkMessage -> 24341 BookmarksListMessage;</li>
 *   <li>14102 ExecuteCommandsMessage -> village/battle command dispatcher; command 700
 *       SearchOpponent replies with 24107 EnemyHomeDataMessage;</li>
 *   <li>14134 AttackNpcMessage -> 24133 NpcDataMessage (goblin campaign map);</li>
 *   <li>14101 GoHomeMessage -> applies battle rewards, saves and replies with 24101 OwnHomeDataMessage;</li>
 *   <li>14715 SendGlobalChatLineMessage -> 24715 GlobalChatLineMessage broadcast to all LAN clients
 *       (plus /help, /max, /th admin chat replies).</li>
 * </ul>
 *
 * <p>Post-login every incoming frame consumes exactly one SNonce increment (+2), including
 * message ids the server does not decode, matching C# {@code Message.Decrypt}/
 * {@code Device.Process}. Otherwise the next frame would fail secretbox authentication.</p>
 *
 * <p>One instance exists per channel and all callbacks run on that channel's event loop, so
 * {@link SessionCrypto} state and nonce counters are never accessed concurrently.</p>
 */
final class FrameHandler extends SimpleChannelInboundHandler<Frame> implements ChatHub.Connection {

    private static final Logger LOG = LoggerFactory.getLogger(FrameHandler.class);

    private static final String WAR_DISABLED_MESSAGE =
            "Clan Wars are disabled on this LAN server. Use Friendly Challenges!";

    private final ServerConfig config;
    private final ServerVersion serverVersion;
    private final AccountStore accountStore;
    private final ClanStore clanStore;
    private final AtomicInteger onlinePlayers;
    private final ChatHub chatHub;
    private final Set<String> processedBillingTransactions = new HashSet<>();
    private final SessionCrypto crypto = new SessionCrypto();
    private final ClanCommandHooks clanHooks = new ClanCommandHooks() {
        @Override
        public void onRequestAllianceUnits(PlayerState player, String message) {
            FrameHandler.this.handleRequestAllianceUnits(player, message);
        }

        @Override
        public void onChallenge(PlayerState player, String message, int layoutId) {
            FrameHandler.this.handleChallengeCommand(player, message, layoutId);
        }

        @Override
        public void onStartClanWar(PlayerState player) {
            FrameHandler.this.sendClanWarDisabled(player);
        }

        @Override
        public void onAllianceMail(PlayerState player, String message) {
            FrameHandler.this.handleAllianceMail(player, message);
        }

        @Override
        public void onWarPreferenceChanged(PlayerState player, int warPreference) {
            FrameHandler.this.applyWarPreference(player, warPreference, true);
        }
    };

    private ChannelHandlerContext context;
    private volatile PlayerState player;
    private BattleSession battle;
    private boolean onlineRegistered;
    private long loginTimeOutTimestampSeconds;
    private long postGoHomeSentNanos;
    private long postGoHomeWatchUntilNanos;
    private long lastIncomingFrameNanos;

    FrameHandler(ServerConfig config, ServerVersion serverVersion, AccountStore accountStore,
                 ClanStore clanStore, AtomicInteger onlinePlayers, ChatHub chatHub) {
        this.config = Objects.requireNonNull(config, "config");
        this.serverVersion = Objects.requireNonNull(serverVersion, "serverVersion");
        this.accountStore = Objects.requireNonNull(accountStore, "accountStore");
        this.clanStore = Objects.requireNonNull(clanStore, "clanStore");
        this.onlinePlayers = Objects.requireNonNull(onlinePlayers, "onlinePlayers");
        this.chatHub = Objects.requireNonNull(chatHub, "chatHub");
    }

    @Override
    public long userId() {
        PlayerState current = this.player;
        return current == null ? 0L : current.account().userId();
    }

    @Override
    public PlayerState currentPlayer() {
        return this.player;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        this.context = ctx;
        LOG.info("Client connected: {}", ctx.channel().remoteAddress());
        super.channelActive(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        chatHub.unregister(this);
        if (player != null) {
            accountStore.savePlayerNow(player);
        }
        if (onlineRegistered) {
            onlineRegistered = false;
            int online = onlinePlayers.decrementAndGet();
            LOG.info("Player userId={} disconnected: {} (online={})",
                    player == null ? "?" : player.account().userId(), ctx.channel().remoteAddress(), online);
        } else {
            LOG.info("Client disconnected: {}", ctx.channel().remoteAddress());
        }
        super.channelInactive(ctx);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Frame frame) {
        long nowNanos = System.nanoTime();
        long sincePreviousMs = lastIncomingFrameNanos == 0L
                ? 0L : Math.max(0L, (nowNanos - lastIncomingFrameNanos) / 1_000_000L);
        lastIncomingFrameNanos = nowNanos;
        if (crypto.state() == SessionState.LOGGED) {
            LOG.info("Incoming frame: messageId={}, length={}, version={}, +{} ms since previous",
                    frame.messageId(), frame.payloadLength(), frame.version(), sincePreviousMs);
        }
        if (nowNanos < postGoHomeWatchUntilNanos) {
            long elapsedMs = Math.max(0L, (nowNanos - postGoHomeSentNanos) / 1_000_000L);
            LOG.info("Client frame within 5s after 24101 (+{} ms): messageId={}, length={}, version={}",
                    elapsedMs, frame.messageId(), frame.payloadLength(), frame.version());
        }
        switch (frame.messageId()) {
            case SessionRequest.ID -> handleSessionRequest(ctx, frame);
            case LoginRequest.ID -> handleLogin(ctx, frame);
            case KeepAliveMessage.ID -> handleKeepAlive(ctx, frame);
            case 10_905 -> handleNewsSeen(ctx, frame);
            case 10_151 -> handleGoogleBillingRequest(ctx, frame);
            case ExecuteCommandsMessage.ID -> handleExecuteCommands(ctx, frame);
            case ChangeAvatarNameMessage.ID -> handleChangeAvatarName(ctx, frame);
            case GetDeviceTokenMessage.ID -> handleGetDeviceToken(ctx, frame);
            case AskForBookmarkMessage.ID -> handleAskForBookmark(ctx, frame);
            case AddToBookmarkMessage.ID -> handleAddBookmark(ctx, frame);
            case RemoveFromBookmarkMessage.ID -> handleRemoveBookmark(ctx, frame);
            case AskForAvatarProfileMessage.ID -> handleAskForAvatarProfile(ctx, frame);
            case AttackNpcMessage.ID -> handleAttackNpc(ctx, frame);
            case GoHomeMessage.ID -> handleGoHome(ctx, frame);
            case SendGlobalChatLineMessage.ID -> handleGlobalChat(ctx, frame);
            case 14_301 -> handleCreateAlliance(ctx, frame);
            case 14_302 -> handleAskForAllianceData(ctx, frame);
            case 14_303 -> handleAskForJoinableAlliances(ctx, frame);
            case 14_305 -> handleJoinAlliance(ctx, frame);
            case 14_308 -> handleLeaveAlliance(ctx, frame);
            case 14_310 -> handleDonateAllianceUnit(ctx, frame);
            case 14_313 -> handleRequestAllianceUnitsFrame(ctx, frame);
            case 14_315 -> handleAllianceChat(ctx, frame);
            case 14_316 -> handleEditAllianceSettings(ctx, frame);
            case 14_324 -> handleSearchAlliances(ctx, frame);
            case 14_312 -> handleAllianceMailPacket(ctx, frame);
            case 14_322 -> handleAllianceInvite(ctx, frame);
            case 14_323 -> handleAcceptInvite(ctx, frame);
            case 14_418 -> handleDeclineInvite(ctx, frame);
            case 10_504, 10_105 -> handleAskForFriendList(ctx, frame);
            case 10_502 -> handleAddFriend(ctx, frame);
            case 10_507 -> handleAcceptFriend(ctx, frame);
            case 10_506 -> handleRemoveFriend(ctx, frame);
            case 14_405 -> handleRemoveAvatarStreamEntry(ctx, frame);
            case 14_701 -> handleWarPreferencePacket(ctx, frame);
            case 14_113 -> handleVisitHome(ctx, frame);
            case 14_111 -> handleChallengeVisit(ctx, frame);
            case 14_120 -> handleChallengeAttack(ctx, frame);
            case 14_125 -> handleChallengeCancel(ctx, frame);
            case 14_336 -> handleAllianceWarHistory(ctx, frame);
            case 14_401 -> handleTopAlliances(ctx, frame, true);
            case 14_402 -> handleTopAlliances(ctx, frame, false);
            case 14_403 -> handleTopPlayers(ctx, frame, false);
            case 14_404 -> handleTopPlayers(ctx, frame, true);
            case 14_406 -> handlePreviousGlobalPlayers(ctx, frame);
            case 14_503 -> handleTopLeaguePlayers(ctx, frame);
            case 14_317, 14_318, 14_319, 14_320, 14_321, 14_331,
                 15_001, 15_004 -> handleClanWarPacket(ctx, frame);
            default -> handleUnhandledFrame(ctx, frame);
        }
    }

    /** 10905 NewsSeenMessage: C# registers it, but Decode/Process are no-ops; consume SNonce only. */
    private void handleNewsSeen(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED) {
            LOG.warn("Unexpected 10905 NewsSeen from {} in state {}",
                    ctx.channel().remoteAddress(), crypto.state());
            return;
        }
        try {
            byte[] plaintext = crypto.decryptSession(frame.payload());
            LOG.info("10905 NewsSeen ignored (C# no-op): from {}, plaintextBytes={}, hex={}",
                    ctx.channel().remoteAddress(), plaintext.length, hexPreview(plaintext));
        } catch (RuntimeException e) {
            LOG.warn("10905 NewsSeen decryption failed from {}: {} (SNonce advanced)",
                    ctx.channel().remoteAddress(), e.toString());
        }
    }

    private void handleUnhandledFrame(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() == SessionState.LOGGED) {
            // C# Device.Process calls Keys.SNonce.Increment() for unknown message ids after login.
            // The client still encrypted this frame with the next SNonce, so consume it to keep
            // subsequent frames decryptable.
            crypto.skipIncomingSessionPacket();
            LOG.warn("Ignoring unhandled encrypted frame from {}: messageId={}, length={}, version={} "
                            + "(SNonce advanced)",
                    ctx.channel().remoteAddress(), frame.messageId(), frame.payloadLength(), frame.version());
        } else {
            LOG.warn("Unhandled frame from {} in state {}: messageId={}, length={}, version={}",
                    ctx.channel().remoteAddress(), crypto.state(), frame.messageId(),
                    frame.payloadLength(), frame.version());
        }
    }

    private void handleSessionRequest(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.DISCONNECTED) {
            LOG.warn("Unexpected 10100 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }

        SessionRequest request;
        try {
            request = SessionRequest.decode(frame.payload());
        } catch (RuntimeException e) {
            LOG.warn("Malformed 10100 SessionRequest from {}: {}", ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return;
        }

        LOG.info("10100 SessionRequest from {}: protocol={}, keyVersion={}, major={}, minor={}, unknown={}, "
                        + "deviceSo={}, store={}",
                ctx.channel().remoteAddress(), request.protocol(), request.keyVersion(),
                request.majorVersion(), request.minorVersion(), request.unknown(),
                request.deviceSo(), request.store());

        crypto.beginSession();
        crypto.completeHandshake();
        send(ctx, HandshakeSuccessMessage.ID, 0, HandshakeSuccessMessage.encode());
    }

    private void handleLogin(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.SESSION_OK) {
            LOG.warn("Unexpected 10101 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }

        DecryptedLogin decrypted;
        try {
            decrypted = crypto.decryptLogin(frame.payload());
        } catch (CryptoException | IllegalStateException e) {
            LOG.warn("10101 login decryption failed from {}: {}", ctx.channel().remoteAddress(), e.getMessage());
            ctx.close();
            return;
        }

        LoginRequest login;
        try {
            login = LoginRequest.decode(decrypted.payload());
        } catch (RuntimeException e) {
            LOG.warn("Malformed 10101 LoginMessage from {}: {}", ctx.channel().remoteAddress(), e.toString());
            sendLoginFailed(ctx, LoginFailedMessage.ERROR_TIMEOUT_OR_FULL, "Invalid login data");
            return;
        }

        LOG.info("10101 LoginMessage from {}: userId={}, tokenPresent={}, major={}, content={}, minor={}, region={}, "
                        + "client={}, model={}, os={}, android={}, seed={}",
                ctx.channel().remoteAddress(), login.userId(), login.userToken() != null,
                login.majorVersion(), login.contentVersion(), login.minorVersion(), login.region(),
                login.clientVersion(), login.deviceModel(), login.osVersion(), login.android(), login.seed());

        // Reserve a slot first, matching the C# order: the online limit is checked before
        // account lookup/creation and no account is created for a rejected login.
        int online = onlinePlayers.incrementAndGet();
        if (online > config.maxOnlinePlayers()) {
            onlinePlayers.decrementAndGet();
            LOG.warn("Login rejected from {}: server full ({}/{})",
                    ctx.channel().remoteAddress(), config.maxOnlinePlayers(), config.maxOnlinePlayers());
            sendLoginFailed(ctx, LoginFailedMessage.ERROR_TIMEOUT_OR_FULL, LoginFailedMessage.REASON_SERVER_FULL);
            return;
        }

        PlayerState state;
        try {
            state = accountStore.loginPlayer(login.userId(), login.seed(), login.userToken(), login.region());
        } catch (RuntimeException e) {
            onlinePlayers.decrementAndGet();
            LOG.error("Login lookup failed for userId={}", login.userId(), e);
            sendLoginFailed(ctx, LoginFailedMessage.ERROR_TIMEOUT_OR_FULL, "Account load failed");
            return;
        }

        Account candidate = state.account();
        if (candidate.banned()) {
            onlinePlayers.decrementAndGet();
            LOG.warn("Login rejected from {}: userId={} is banned", ctx.channel().remoteAddress(), candidate.userId());
            sendLoginFailed(ctx, LoginFailedMessage.ERROR_BANNED, null);
            return;
        }

        this.player = state;
        state.setAndroidClient(login.android());
        syncClanProfile(state);
        candidate = state.account();
        this.battle = new BattleSession(state, accountStore);
        this.onlineRegistered = true;
        chatHub.register(this);

        // 20104 LoginOk is encrypted with the special public-box scheme and switches state to LOGGED.
        byte[] loginOkBody = LoginOkMessage.encode(candidate, serverVersion);
        byte[] loginOkCipher = crypto.encryptLoginOk(loginOkBody);
        send(ctx, LoginOkMessage.ID, 0, loginOkCipher);

        // C# LoginMessage.LogUser push order: LoginOk, [AllianceFullEntry, AllianceStream,
        // AllianceWarHistory when the player is a clan member], AvatarStream(update=true),
        // OwnHomeData, Bookmark. Each post-login packet uses the regular session secretbox.
        long nowSeconds = System.currentTimeMillis() / 1000L;
        loginTimeOutTimestampSeconds = nowSeconds;
        byte[] avatarStreamBody;
        byte[] ownHomeBody;
        Clan loginClan = null;
        List<Clan> loginBookmarks;
        synchronized (state) {
            long savedLastTick = state.village().lastTickSaved();
            boolean timersChanged = state.village().tick();
            if (nowSeconds - savedLastTick > 0L) {
                LOG.info("Login timers restored from lastTickSaved: userId={}, savedTick={}, now={}, "
                                + "elapsed={}s, changed={}",
                        state.account().userId(), savedLastTick, nowSeconds,
                        nowSeconds - savedLastTick, timersChanged);
            }
            Account loggedIn = state.account();
            if (loggedIn.clanId() > 0) {
                Clan clan = clanStore.find(loggedIn.clanId()).orElse(null);
                if (clan != null && clan.member(loggedIn.userId()) != null) {
                    loginClan = clan;
                } else {
                    // C# LoginMessage clears the avatar clan id when the alliance/member is gone.
                    state.replaceAccount(loggedIn.withClanProfile(0, "", 0, 0, 1));
                    state.markDirty();
                }
            }
            loginBookmarks = pruneBookmarkedClans(state);
            avatarStreamBody = AvatarStreamMessage.encodeAll(state.streamEntries(), nowSeconds);
            state.markStreamEntriesRead();
            ownHomeBody = OwnHomeDataMessage.encode(state, nowSeconds);
            if (state.dirty()) {
                accountStore.savePlayerNow(state);
            }
        }
        if (loginClan != null) {
            send(ctx, AllianceFullEntryMessage.ID, 0,
                    crypto.encryptSession(AllianceFullEntryMessage.encode(loginClan)));
            send(ctx, AllianceStreamMessage.ID, 0,
                    crypto.encryptSession(AllianceStreamMessage.encode(loginClan, nowSeconds)));
            send(ctx, AllianceWarHistoryMessage.ID, 0,
                    crypto.encryptSession(AllianceWarHistoryMessage.encode(loginClan)));
            LOG.info("Login clan packets sent: userId={}, clanId={} (24324, 24311, 24338 before 24411/24101)",
                    state.account().userId(), loginClan.id());
        }
        if (config.disableLoginAvatarStream()) {
            LOG.info("24411 AvatarStream skipped on login (DisableLoginAvatarStream=true), userId={}",
                    state.account().userId());
        } else {
            send(ctx, AvatarStreamMessage.ID, 0, crypto.encryptSession(avatarStreamBody));
        }
        send(ctx, OwnHomeDataMessage.ID, 0, crypto.encryptSession(ownHomeBody));

        List<Long> loginBookmarkIds = new ArrayList<>(loginBookmarks.size());
        for (Clan clan : loginBookmarks) {
            loginBookmarkIds.add(clan.id());
        }
        send(ctx, BookmarkMessage.ID, 0, crypto.encryptSession(BookmarkMessage.encode(loginBookmarkIds)));
        LOG.info("24340 Bookmark sent: userId={}, bookmarks={}",
                state.account().userId(), loginBookmarkIds);

        LOG.info("Login complete: userId={}, region={}, online={}/{}",
                state.account().userId(), state.account().region(), online, config.maxOnlinePlayers());
    }

    private void handleKeepAlive(ChannelHandlerContext ctx, Frame frame) {
        // Message.Decrypt in C# runs for every received message once LOGGED: it increments SNonce
        // by 2 and opens the secretbox (KeepAlive carries an encrypted empty body). Skipping this
        // increment desynchronizes SNonce for the next client packet.
        if (crypto.state() == SessionState.LOGGED) {
            try {
                crypto.decryptSession(frame.payload());
            } catch (RuntimeException e) {
                LOG.warn("10108 decryption failed from {}: {}", ctx.channel().remoteAddress(), e.toString());
                ctx.close();
                return;
            }
        } else if (frame.payloadLength() != 0) {
            LOG.debug("10108 KeepAlive from {} before LOGGED has {} payload bytes; body is ignored as in C#",
                    ctx.channel().remoteAddress(), frame.payloadLength());
        }

        byte[] body = KeepAliveOkMessage.encode();
        // Message.Encrypt only encrypts when state >= LOGGED; before that KeepAliveOk stays plaintext.
        byte[] payload = crypto.state() == SessionState.LOGGED ? crypto.encryptSession(body) : body;
        send(ctx, KeepAliveOkMessage.ID, 0, payload);
        LOG.info("10108 KeepAliveOk sent: userId={}, payloadBytes={}, encrypted={}",
                player == null ? "?" : player.account().userId(), payload.length,
                crypto.state() == SessionState.LOGGED);
    }

    /**
     * 10151 GoogleBillingRequestMessage: accept local/fake Play purchase, credit diamonds and
     * acknowledge with 20152 GoogleBillingProcessedByServerMessage + fresh 24101 OwnHomeData.
     */
    private void handleGoogleBillingRequest(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "10151");
        if (plaintext == null) {
            return;
        }
        List<String> values = new ArrayList<>();
        try {
            ByteReader reader = new ByteReader(plaintext);
            for (int i = 0; i < 6 && reader.remaining() > 0; i++) {
                String value = reader.readString();
                values.add(value == null ? "" : value);
            }
        } catch (RuntimeException e) {
            LOG.warn("Malformed 10151 GoogleBillingRequest: {}", e.toString());
            return;
        }
        String productId = "";
        String orderId = "";
        for (String value : values) {
            String trimmed = value.trim();
            if (trimmed.startsWith("{")) {
                try {
                    Map<String, Object> json = Json.parseObject(trimmed);
                    if (productId.isEmpty()) productId = Json.getString(json, "productId", "");
                    if (orderId.isEmpty()) orderId = Json.getString(json, "orderId", "");
                } catch (RuntimeException ignored) {
                    // Non-purchase JSON; scan the remaining fields.
                }
            }
            if (productId.isEmpty() && trimmed.startsWith("com.supercell")) {
                productId = trimmed;
            }
            if (orderId.isEmpty() && trimmed.startsWith("GPA.")) {
                orderId = trimmed;
            }
        }
        if (productId.isEmpty()) {
            for (String value : values) {
                String trimmed = value.trim();
                if (trimmed.contains(".package") || trimmed.contains(".th")
                        || trimmed.contains(".builder") || trimmed.contains(".resource")
                        || trimmed.contains(".gift") || trimmed.contains(".holiday")
                        || trimmed.contains(".update")) {
                    productId = trimmed;
                    break;
                }
            }
        }
        if (orderId.isEmpty() && !values.isEmpty()) {
            orderId = values.get(0).trim();
        }
        int diamonds = diamondsForProduct(productId);
        boolean duplicate = !orderId.isEmpty() && !processedBillingTransactions.add(orderId);
        byte[] ownHomeBody = null;
        synchronized (player) {
            if (!duplicate && diamonds > 0) {
                player.addDiamonds(diamonds);
                player.markDirty();
            }
            accountStore.savePlayerNow(player);
            if (!duplicate && diamonds > 0) {
                long nowSeconds = System.currentTimeMillis() / 1000L;
                ownHomeBody = OwnHomeDataMessage.encode(player, nowSeconds,
                        currentTimeoutSeconds(nowSeconds));
            }
            LOG.info("10151 GoogleBillingRequest: userId={}, orderId={}, productId={}, diamonds={}, duplicate={}, gems={}",
                    player.account().userId(), orderId, productId, diamonds, duplicate,
                    player.account().gems());
        }
        byte[] processed;
        try {
            processed = new ByteWriter(64)
                    .writeString(orderId)
                    .writeString(productId)
                    .writeInt(0)
                    .toByteArray();
        } catch (RuntimeException e) {
            processed = new ByteWriter(8).writeInt(0).toByteArray();
        }
        send(ctx, 20_152, 0, crypto.encryptSession(processed));
        if (ownHomeBody != null) {
            send(ctx, OwnHomeDataMessage.ID, 0, crypto.encryptSession(ownHomeBody));
        }
    }

    private static int diamondsForProduct(String productId) {
        String id = productId == null ? "" : productId.trim().toLowerCase(Locale.ROOT);
        String key = id.substring(id.lastIndexOf('.') + 1);
        int digit = -1;
        for (int i = key.length() - 1; i >= 0; i--) {
            char c = key.charAt(i);
            if (c >= '0' && c <= '9') {
                digit = c - '0';
                break;
            }
            if (c != 'x') {
                break;
            }
        }
        if (digit == 7) return 80;
        if (digit == 1 || digit == 0) return 500;
        if (digit == 2) return 1200;
        if (digit == 3) return 2500;
        if (digit == 4) return 6500;
        if (digit == 5) return 14000;
        return 500;
    }

    private void handleExecuteCommands(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected 14102 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }
        byte[] plaintext;
        try {
            plaintext = crypto.decryptSession(frame.payload());
        } catch (CryptoException | IllegalStateException e) {
            LOG.warn("14102 decryption failed from {}: {}", ctx.channel().remoteAddress(), e.getMessage());
            ctx.close();
            return;
        }
        ExecuteCommandsMessage.Decoded decoded;
        try {
            decoded = ExecuteCommandsMessage.decode(plaintext);
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14102 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        byte[] enemyHome = null;
        byte[] ownHomeResponse = null;
        synchronized (player) {
            if (battle == null) {
                battle = new BattleSession(player, accountStore);
            }
            try {
                CommandDispatcher.Result result = CommandDispatcher.process(decoded, player, battle, clanHooks,
                        config.disableTrainingCommands(), config.disableHeroHealthCommand());
                if (result.immediateSaveRequested()) {
                    // Training/cancelling troops must hit disk immediately, not on the 30s autosave.
                    accountStore.savePlayerNow(player);
                }
                BattleSession.BattleTarget found = battle.takeFoundOpponent();
                if (found != null) {
                    enemyHome = EnemyHomeDataMessage.encode(found, player);
                }
                if (result.ownHomeDataRequested()) {
                    // C# BuyResourcesCommand (518) with Unknown1 == 1 sends OwnHomeDataMessage.
                    player.village().tick();
                    long nowSeconds = System.currentTimeMillis() / 1000L;
                    ownHomeResponse = OwnHomeDataMessage.encode(player, nowSeconds,
                            currentTimeoutSeconds(nowSeconds));
                    accountStore.savePlayerNow(player);
                }
                LOG.debug("14102 userId={}: tick={}, checksum={}, commands {}/{} processed, "
                                + "response24107={}, response24101={}",
                        player.account().userId(), decoded.clientTick(), decoded.checksum(),
                        result.processed(), result.requested(), enemyHome != null,
                        ownHomeResponse != null);
            } catch (RuntimeException e) {
                LOG.warn("14102 processing failed for userId={}: {}", player.account().userId(), e.toString());
            }
        }
        if (enemyHome != null) {
            send(ctx, EnemyHomeDataMessage.ID, 0, crypto.encryptSession(enemyHome));
            LOG.info("24107 EnemyHomeData sent: userId={}, enemyUserId={}, enemyTH={}",
                    player.account().userId(), battle.target() == null ? "?" : battle.target().userId(),
                    battle.target() == null ? "?" : battle.target().townHallLevel());
        }
        if (ownHomeResponse != null) {
            send(ctx, OwnHomeDataMessage.ID, 0, crypto.encryptSession(ownHomeResponse));
            postGoHomeSentNanos = System.nanoTime();
            postGoHomeWatchUntilNanos = postGoHomeSentNanos + 5_000_000_000L;
            LOG.info("24101 OwnHomeData sent after command 518: userId={}, payloadBytes={} "
                            + "(logging incoming client frames for 5s)",
                    player.account().userId(), ownHomeResponse.length);
        }
    }

    private void handleAttackNpc(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected 14134 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }
        int levelId;
        try {
            byte[] plaintext = crypto.decryptSession(frame.payload());
            levelId = AttackNpcMessage.decode(plaintext);
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14134 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return;
        }
        byte[] body;
        synchronized (player) {
            if (battle == null) {
                battle = new BattleSession(player, accountStore);
            }
            if (battle.isActive()) {
                // C# AttackNpcMessage disconnects a client that is already in battle.
                LOG.warn("14134 from userId={} while already in battle; closing connection",
                        player.account().userId());
                ctx.close();
                return;
            }
            BattleSession.NpcEncounter encounter = battle.startNpc(levelId);
            if (encounter == null) {
                LOG.warn("14134 from userId={}: invalid or missing goblin mission {}",
                        player.account().userId(), levelId);
                return;
            }
            // Reference AttackNpcMessage does not call Player.Tick() before NpcDataMessage and
            // NpcDataMessage uses Player.Avatar.LastTickSaved as-is.
            body = NpcDataMessage.encode(player, levelId, encounter.villageJson(),
                    player.village().lastTickSaved(), !config.disableNpcAvatarOverride());
            if (levelId == 17_000_001) {
                player.ensureTutorialSteps(10);
                accountStore.savePlayerNow(player);
            }
        }
        send(ctx, NpcDataMessage.ID, 0, crypto.encryptSession(body));
        LOG.info("24133 NpcData sent: userId={}, levelId={}, missionIndex={}, bytes={}, shieldTime={}, protectionTime={}",
                player.account().userId(), levelId, levelId - 17_000_000, body.length,
                player.shieldTime(), player.protectionTime());
    }

    private void handleGoHome(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected 14101 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }
        int state;
        byte[] plaintext;
        try {
            plaintext = crypto.decryptSession(frame.payload());
            state = GoHomeMessage.decodeState(plaintext);
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14101 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return;
        }
        byte[] ownHome;
        BattleSession.Outcome outcome = null;
        String battleFinished = "none";
        synchronized (player) {
            if (battle == null) {
                battle = new BattleSession(player, accountStore);
            }
            BattleSession.Kind battleKind = battle.kind();
            LOG.info("14101 GoHomeMessage received: userId={}, state={}, battleKind={}, payloadBytes={}, hex={}, before={}",
                    player.account().userId(), state, battleKind, plaintext.length, hexPreview(plaintext),
                    describePlayerState());
            if (state == 0) {
                outcome = battle.finishAndReset();
                if (outcome.hadBattle()) {
                    battleFinished = String.format(Locale.ROOT,
                            "kind=%s, win=%s, loot=%d/%d/%d, trophies=%+d, npcIndex=%d, stars=%d, hasStream=%s",
                            outcome.multiplayer() ? "multiplayer" : "npc", outcome.win(),
                            outcome.gold(), outcome.elixir(), outcome.darkElixir(),
                            outcome.trophyDelta(), outcome.npcIndex(), outcome.npcStars(),
                            outcome.streamEntry() != null);
                    LOG.info("Battle finished: userId={}, {}", player.account().userId(), battleFinished);
                }
            } else {
                battle.reset();
            }
            player.village().tick();
            accountStore.savePlayerNow(player);
            long nowSeconds = System.currentTimeMillis() / 1000L;
            int timeoutSeconds = currentTimeoutSeconds(nowSeconds);
            ownHome = OwnHomeDataMessage.encode(player, nowSeconds, timeoutSeconds);
            LOG.info("14101 GoHomeMessage processed: userId={}, state={}, outcome=[{}], timeoutSeconds={}, "
                            + "24101PayloadBytes={}, after={}",
                    player.account().userId(), state, battleFinished, timeoutSeconds,
                    ownHome.length, describePlayerState());
        }
        // Multiplayer GoHome returns straight to 24101 OwnHomeData without a preceding
        // 24411 AvatarStream/BattleReportStreamEntry: the native 8.709.16 client crashes in
        // libg.so ~2s after parsing that entry, so keep the return path identical to NPC.
        send(ctx, OwnHomeDataMessage.ID, 0, crypto.encryptSession(ownHome));
        postGoHomeSentNanos = System.nanoTime();
        postGoHomeWatchUntilNanos = postGoHomeSentNanos + 5_000_000_000L;
        LOG.info("24101 OwnHomeData sent: userId={}, payloadBytes={}, state={}, streamSent=false "
                        + "(logging incoming client frames for 5s)",
                player.account().userId(), ownHome.length, state);
    }

    private int currentTimeoutSeconds(long nowSeconds) {
        if (loginTimeOutTimestampSeconds <= 0) {
            return OwnHomeDataMessage.DEFAULT_TIME_OUT;
        }
        long elapsed = Math.max(0L, nowSeconds - loginTimeOutTimestampSeconds);
        return (int) Math.max(0L,
                Math.min(Integer.MAX_VALUE, OwnHomeDataMessage.DEFAULT_TIME_OUT - elapsed));
    }

    private static String hexPreview(byte[] bytes) {
        StringBuilder builder = new StringBuilder();
        int limit = Math.min(bytes.length, 64);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                builder.append(' ');
            }
            builder.append(String.format("%02x", bytes[i] & 0xFF));
        }
        if (bytes.length > limit) {
            builder.append(" ...");
        }
        return builder.toString();
    }

    private String describePlayerState() {
        Account account = player.account();
        return String.format(Locale.ROOT,
                "gold=%d, elixir=%d, darkElixir=%d, gems=%d, trophies=%d, level=%d, xp=%d, "
                        + "units=%s, spells=%s",
                account.gold(), account.elixir(), account.darkElixir(), account.gems(),
                account.trophies(), account.avatarLevel(), account.experience(),
                player.units(), player.spells());
    }

    private void handleChangeAvatarName(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected 10212 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }
        String name;
        try {
            byte[] plaintext = crypto.decryptSession(frame.payload());
            name = ChangeAvatarNameMessage.decode(plaintext);
        } catch (RuntimeException e) {
            LOG.warn("Malformed 10212 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return;
        }
        if (!ChangeAvatarNameMessage.isValidName(name)) {
            LOG.warn("Invalid 10212 name from userId={}: length={}",
                    player.account().userId(), name == null ? -1 : name.length());
            ctx.close();
            return;
        }
        String newName;
        synchronized (player) {
            player.rename(name);
            newName = player.account().name();
            Clan clan = clanStore.find(player.account().clanId()).orElse(null);
            if (clan != null) {
                synchronized (clan) {
                    Clan.Member member = clan.member(player.account().userId());
                    if (member != null) {
                        member.setName(newName);
                        clanStore.save(clan);
                    }
                }
            }
            accountStore.savePlayerNow(player);
        }
        byte[] body = AvatarNameChangeOkMessage.encode(newName);
        byte[] cipher = crypto.encryptSession(body);
        send(ctx, AvatarNameChangeOkMessage.ID, 0, cipher);
        LOG.info("Avatar renamed: userId={}, name='{}'", player.account().userId(), newName);
    }

    private void handleGetDeviceToken(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected 10113 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }
        try {
            crypto.decryptSession(frame.payload());
        } catch (RuntimeException e) {
            LOG.warn("10113 decryption failed from {}: {}", ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return;
        }
        byte[] body = SetDeviceTokenMessage.encode(player.account().userToken());
        send(ctx, SetDeviceTokenMessage.ID, 0, crypto.encryptSession(body));
    }

    private void handleAskForBookmark(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected 14341 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }
        try {
            crypto.decryptSession(frame.payload());
        } catch (RuntimeException e) {
            LOG.warn("14341 decryption failed from {}: {}", ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return;
        }
        PlayerState state = player;
        List<Clan> clans = pruneBookmarkedClans(state);
        if (state.dirty()) {
            accountStore.savePlayerNow(state);
        }
        send(ctx, BookmarkListMessage.ID, 0,
                crypto.encryptSession(BookmarkListMessage.encode(clans)));
        LOG.info("14341 AskForBookmark: userId={}, bookmarks={}", state.account().userId(),
                clans.size());
    }

    private void handleAddBookmark(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14343");
        if (plaintext == null) {
            return;
        }
        long clanId;
        try {
            clanId = AddToBookmarkMessage.decodeClanId(plaintext);
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14343 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState state = player;
        boolean added;
        synchronized (state) {
            added = state.addBookmarkedClan(clanId);
        }
        if (added) {
            accountStore.savePlayerNow(state);
        }
        sendEncrypted(ctx, AddToBookmarkMessage.RESPONSE_ID, AddToBookmarkMessage.encodeAck());
        LOG.info("14343 AddToBookmark: userId={}, clanId={}, added={}, exists={}",
                state.account().userId(), clanId, added, clanStore.find(clanId).isPresent());
    }

    private void handleRemoveBookmark(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14344");
        if (plaintext == null) {
            return;
        }
        long clanId;
        try {
            clanId = RemoveFromBookmarkMessage.decodeClanId(plaintext);
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14344 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState state = player;
        boolean removed;
        synchronized (state) {
            removed = state.removeBookmarkedClan(clanId);
        }
        if (removed) {
            accountStore.savePlayerNow(state);
        }
        sendEncrypted(ctx, RemoveFromBookmarkMessage.RESPONSE_ID, RemoveFromBookmarkMessage.encodeAck());
        LOG.info("14344 RemoveFromBookmark: userId={}, clanId={}, removed={}",
                state.account().userId(), clanId, removed);
    }

    /** Drops bookmark ids whose clan file no longer exists (C# BookmarkMessage pruning). */
    private List<Clan> pruneBookmarkedClans(PlayerState state) {
        List<Clan> result = new ArrayList<>();
        synchronized (state) {
            for (Long id : state.bookmarkedClans()) {
                Clan clan = clanStore.find(id).orElse(null);
                if (clan != null) {
                    result.add(clan);
                } else {
                    state.removeBookmarkedClan(id);
                }
            }
        }
        return result;
    }

    private void handleAskForAvatarProfile(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected 14325 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }
        AskForAvatarProfileMessage.Decoded request;
        try {
            byte[] plaintext = crypto.decryptSession(frame.payload());
            request = AskForAvatarProfileMessage.decode(plaintext);
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14325 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return;
        }
        PlayerState target = player.account().userId() == request.avatarId()
                ? player
                : accountStore.findOrLoadPlayer(request.avatarId());
        if (target == null) {
            LOG.warn("14325 from userId={}: target userId={} not found",
                    player.account().userId(), request.avatarId());
            return;
        }
        byte[] body;
        synchronized (target) {
            target.village().tick();
            body = AvatarProfileMessage.encode(target);
        }
        send(ctx, AvatarProfileMessage.ID, 0, crypto.encryptSession(body));
        LOG.debug("24334 AvatarProfile sent: requester={}, target={}",
                player.account().userId(), target.account().userId());
    }

    @Override
    public void deliverChat(int messageId, byte[] plaintextBody) {
        ChannelHandlerContext ctx = this.context;
        if (ctx == null || !ctx.channel().isActive()) {
            return;
        }
        ctx.executor().execute(() -> {
            try {
                if (!ctx.channel().isActive() || crypto.state() != SessionState.LOGGED || player == null) {
                    return;
                }
                ctx.writeAndFlush(new Frame(messageId, 0, crypto.encryptSession(plaintextBody)));
            } catch (RuntimeException e) {
                LOG.warn("Failed to deliver chat packet to {}: {}",
                        ctx.channel().remoteAddress(), e.toString());
            }
        });
    }

    private void handleGlobalChat(ChannelHandlerContext ctx, Frame frame) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected 14715 from {} in state {}", ctx.channel().remoteAddress(), crypto.state());
            ctx.close();
            return;
        }
        String message;
        try {
            byte[] plaintext = crypto.decryptSession(frame.payload());
            message = SendGlobalChatLineMessage.decode(plaintext);
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14715 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return;
        }
        if (message == null || message.isEmpty() || message.length() >= 420) {
            return;
        }
        if (message.charAt(0) == '/') {
            if ("/reset".equalsIgnoreCase(message.trim())) {
                handleResetCommand(ctx);
                return;
            }
            byte[] reply;
            synchronized (player) {
                String response = executeChatCommand(message);
                accountStore.savePlayerNow(player);
                reply = crypto.encryptSession(GlobalChatLineMessage.encodeServer(response));
            }
            send(ctx, GlobalChatLineMessage.ID, 0, reply);
            return;
        }
        byte[] body;
        long senderId;
        String senderName;
        synchronized (player) {
            Account account = player.account();
            senderId = account.userId();
            senderName = account.name();
            body = GlobalChatLineMessage.encode(
                    message,
                    senderName,
                    account.avatarLevel(),
                    account.leagueId(),
                    senderId,
                    senderId,
                    false, 0L, null, 0);
        }
        chatHub.broadcast(GlobalChatLineMessage.ID, body);
        LOG.info("Global chat from userId={} '{}'", senderId, message);
    }

    private void handleResetCommand(ChannelHandlerContext ctx) {
        long userId;
        boolean deleted;
        synchronized (player) {
            userId = player.account().userId();
            removePlayerFromClan(player);
            deleted = accountStore.deletePlayer(userId);
            // Prevent channelInactive() from writing the deleted profile back to disk.
            this.player = null;
            this.battle = null;
            chatHub.unregister(this);
        }
        LOG.info("/reset: userId={}, deleted={}; sending 20103 and closing {}", userId, deleted,
                ctx.channel().remoteAddress());
        try {
            byte[] body = LoginFailedMessage.encode(LoginFailedMessage.ERROR_TIMEOUT_OR_FULL,
                    "Profile reset. Reconnecting...", 0);
            byte[] encrypted = crypto.encryptLoginFailed(body);
            ctx.writeAndFlush(new Frame(LoginFailedMessage.ID, LoginFailedMessage.HEADER_VERSION,
                    encrypted)).addListener(ChannelFutureListener.CLOSE);
        } catch (RuntimeException e) {
            LOG.warn("/reset: failed to send 20103 to userId={}: {}", userId, e.toString());
            ctx.close();
        }
    }

    private String executeChatCommand(String message) {
        String[] parts = message.trim().split("\\s+");
        if (parts.length == 0) {
            return "Empty command. Try /help";
        }
        String command = parts[0].toLowerCase(Locale.ROOT);
        return switch (command) {
            case "/help" -> "/help\n/max\n/th <level>\n/reset";
            case "/max" -> {
                GameData data = GameData.getDefault();
                player.setResourceCount(data.resourceByName("Gold"), PlayerState.GOLD_CAP);
                player.setResourceCount(data.resourceByName("Elixir"), PlayerState.ELIXIR_CAP);
                player.setResourceCount(data.resourceByName("DarkElixir"), PlayerState.DARK_ELIXIR_CAP);
                player.setResourceCount(data.resourceByName("Diamonds"), 999_999);
                yield "Resources and gems maxed.";
            }
            case "/th" -> {
                if (parts.length < 2) {
                    yield "Usage: /th <1-11>";
                }
                int displayedLevel;
                try {
                    displayedLevel = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    yield "Usage: /th <1-11>";
                }
                if (displayedLevel < 1 || displayedLevel > 11) {
                    yield "Usage: /th <1-11>";
                }
                int internalLevel = displayedLevel - 1;
                if (!player.village().setTownHallLevel(internalLevel)) {
                    player.setTownHallLevel(internalLevel);
                }
                yield "Town Hall set to " + displayedLevel + ".";
            }
            default -> "Unknown command. Try /help";
        };
    }

    // ------------------------------------------------------------------
    // Clan / alliance system (LAN)
    // ------------------------------------------------------------------

    private byte[] decryptLoggedPayload(ChannelHandlerContext ctx, Frame frame, String label) {
        if (crypto.state() != SessionState.LOGGED || player == null) {
            LOG.warn("Unexpected {} from {} in state {}", label, ctx.channel().remoteAddress(),
                    crypto.state());
            ctx.close();
            return null;
        }
        try {
            return crypto.decryptSession(frame.payload());
        } catch (RuntimeException e) {
            LOG.warn("{} decryption failed from {}: {}", label, ctx.channel().remoteAddress(), e.toString());
            ctx.close();
            return null;
        }
    }

    private void sendEncrypted(ChannelHandlerContext ctx, int messageId, byte[] plaintextBody) {
        send(ctx, messageId, 0, crypto.encryptSession(plaintextBody));
    }

    private void syncClanProfile(PlayerState state) {
        synchronized (state) {
            Account account = state.account();
            if (account.clanId() > 0) {
                Clan clan = clanStore.find(account.clanId()).orElse(null);
                Clan.Member member = clan == null ? null : clan.member(account.userId());
                if (clan == null || member == null) {
                    state.replaceAccount(account.withClanProfile(0, "", 0, 0, 1));
                    return;
                }
                member.setName(account.name());
                member.setAvatarLevel(account.avatarLevel());
                member.setLeagueId(account.leagueId());
                member.setTrophies(account.trophies());
                int warPreference = account.warPreference() == 0 ? 0 : 1;
                if (member.warOptIn() != warPreference) {
                    member.setWarOptIn(warPreference);
                    clanStore.save(clan);
                }
                state.replaceAccount(account
                        .withClanProfile(clan.id(), clan.name(), clan.badgeId(), member.role(), clan.level())
                        .withClanStats(member.donated(), member.received()));
            } else if (account.clanRole() != 0 || !account.clanName().isEmpty()
                    || account.clanBadgeId() != 0) {
                state.replaceAccount(account.withClanProfile(0, "", 0, 0, 1));
            }
        }
    }

    private static Clan.Member newMember(PlayerState state, int role) {
        Account account = state.account();
        Clan.Member member = new Clan.Member(account.userId(), account.name(), role,
                account.avatarLevel(), account.leagueId(), account.trophies(), 0, 0,
                System.currentTimeMillis() / 1000L);
        member.setWarOptIn(account.warPreference() == 0 ? 0 : 1);
        return member;
    }

    private static void applyClanAccount(PlayerState state, Clan clan, Clan.Member member) {
        synchronized (state) {
            state.replaceAccount(state.account()
                    .withClanProfile(clan.id(), clan.name(), clan.badgeId(), member.role(), clan.level())
                    .withClanStats(member.donated(), member.received()));
            state.markDirty();
        }
    }

    private static void setSender(Clan.ChatMessage message, PlayerState state, Clan clan) {
        Account account = state.account();
        Clan.Member member = clan == null ? null : clan.member(account.userId());
        message.setSenderId(account.userId());
        message.setHomeId(account.userId());
        message.setSenderName(account.name());
        message.setSenderLevel(account.avatarLevel());
        message.setSenderLeagueId(account.leagueId());
        message.setSenderRole(member == null ? 0 : member.role());
        message.setTimestamp(System.currentTimeMillis() / 1000L);
    }

    private static Clan.ChatMessage clanEvent(Clan clan, int eventType, PlayerState actor) {
        Clan.ChatMessage event = new Clan.ChatMessage(Clan.STREAM_EVENT);
        event.setId(clan.nextChatMessageId());
        setSender(event, actor, clan);
        event.setEventType(eventType);
        event.setAvatarId(actor.account().userId());
        event.setAvatarName(actor.account().name());
        return event;
    }

    private void broadcastStreamEntry(Clan clan, Clan.ChatMessage message, long nowSeconds) {
        byte[] body = AllianceStreamEntryMessage.encode(message, nowSeconds);
        chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, body, 0L);
    }

    private void broadcastStreamRemoved(Clan clan, int messageId) {
        byte[] body = AllianceStreamEntryRemovedMessage.encode(messageId);
        chatHub.broadcastToClan(clan.id(), AllianceStreamEntryRemovedMessage.ID, body, 0L);
    }

    private static String cleanString(String value, String fallback, int maxLength) {
        String result = value == null ? fallback : value;
        if (result == null) {
            result = "";
        }
        result = result.replace("\u0000", "").trim();
        if (result.length() > maxLength) {
            result = result.substring(0, maxLength);
        }
        return result;
    }

    private void handleCreateAlliance(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14301");
        if (plaintext == null) {
            return;
        }
        String name;
        String description;
        int badgeId;
        int type;
        int requiredTrophies;
        int warFrequency;
        int origin;
        int warStatus;
        try {
            ByteReader reader = new ByteReader(plaintext);
            name = reader.readString();
            description = reader.readString();
            badgeId = reader.readInt();
            type = reader.readInt();
            requiredTrophies = reader.readInt();
            warFrequency = reader.readInt();
            origin = reader.readInt();
            warStatus = reader.readByte();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14301 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState state = player;
        byte[] joinedCommand;
        byte[] roleUpdateCommand;
        synchronized (state) {
            if (state.account().clanId() > 0) {
                LOG.info("14301 userId={}: already in clan {}, ignored", state.account().userId(),
                        state.account().clanId());
                return;
            }
            String clanName = cleanString(name, "Clan", 15);
            if (clanName.isEmpty()) {
                clanName = "Clan";
            }
            String clanDescription = cleanString(description, "", 128);
            Clan clan = clanStore.create();
            synchronized (clan) {
                clan.setName(clanName);
                clan.setDescription(clanDescription);
                clan.setBadgeId(badgeId);
                clan.setType(type);
                clan.setRequiredTrophies(Math.max(0, requiredTrophies));
                clan.setWarFrequency(warFrequency);
                clan.setOrigin(origin != 0 ? origin : 32000001);
                applyWarStatus(clan, warStatus);
                Clan.Member creator = newMember(state, Clan.ROLE_LEADER);
                clan.addMember(creator);
                applyClanAccount(state, clan, creator);
            }
            clanStore.save(clan);
            accountStore.savePlayerNow(state);
            // C# CreateAllianceMessage sends JoinedAllianceCommand + AllianceRoleUpdateCommand.
            joinedCommand = AvailableServerCommandMessage.joinedAlliance(clan);
            roleUpdateCommand = AvailableServerCommandMessage.allianceRoleUpdate(
                    clan, state.account().clanRole());
        }
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, joinedCommand);
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, roleUpdateCommand);
        LOG.info("14301 CreateAlliance: userId={}, clan={}, name='{}'",
                state.account().userId(), state.account().clanId(), name);
    }

    private static void applyWarStatus(Clan clan, int status) {
        switch (status) {
            case 1, 2 -> {
                clan.setWarLogPublic(1);
            }
            case 3 -> {
                clan.setWarLogPublic(1);
                clan.setFriendlyWar(1);
            }
            default -> {
                clan.setWarLogPublic(0);
                clan.setFriendlyWar(0);
            }
        }
    }

    private void handleAskForAllianceData(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14302");
        if (plaintext == null) {
            return;
        }
        long clanId;
        try {
            clanId = new ByteReader(plaintext).readLong();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14302 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        if (clanId <= 0) {
            clanId = player.account().clanId();
        }
        Clan clan = clanStore.find(clanId).orElse(null);
        if (clan == null) {
            LOG.warn("14302 userId={}: clan {} not found", player.account().userId(), clanId);
            return;
        }
        syncClanProfile(player);
        byte[] body = AllianceDataMessage.encode(clan, System.currentTimeMillis() / 1000L);
        sendEncrypted(ctx, AllianceDataMessage.ID, body);
    }

    private void handleAskForJoinableAlliances(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14303");
        if (plaintext == null) {
            return;
        }
        List<Clan> joinable = new ArrayList<>();
        for (Clan clan : clanStore.all()) {
            if (clan.memberCount() > 0 && !clan.isFull()) {
                joinable.add(clan);
                if (joinable.size() >= 40) {
                    break;
                }
            }
        }
        sendEncrypted(ctx, JoinableAllianceListMessage.ID, JoinableAllianceListMessage.encode(joinable));
    }

    private void handleSearchAlliances(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14324");
        if (plaintext == null) {
            return;
        }
        String search;
        try {
            ByteReader reader = new ByteReader(plaintext);
            search = reader.readString();
            if (reader.remaining() >= 4) {
                reader.readInt(); // war frequency
            }
            if (reader.remaining() >= 4) {
                reader.readInt(); // origin
            }
            if (reader.remaining() >= 4) {
                reader.readInt(); // min members
            }
            if (reader.remaining() >= 4) {
                reader.readInt(); // max members
            }
            if (reader.remaining() >= 4) {
                reader.readInt(); // score
            }
            if (reader.remaining() >= 1) {
                reader.readByte(); // show only joinable
            }
            if (reader.remaining() >= 4) {
                reader.readInt(); // unknown
            }
            if (reader.remaining() >= 4) {
                reader.readInt(); // min level
            }
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14324 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        String needle = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        List<Clan> matches = new ArrayList<>();
        for (Clan clan : clanStore.all()) {
            if (clan.memberCount() == 0) {
                continue;
            }
            if (needle.isEmpty() || clan.name().toLowerCase(Locale.ROOT).contains(needle)) {
                matches.add(clan);
                if (matches.size() >= 40) {
                    break;
                }
            }
        }
        sendEncrypted(ctx, AllianceListMessage.ID,
                AllianceListMessage.encode(search == null ? "" : search, matches));
    }

    private void handleJoinAlliance(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14305");
        if (plaintext == null) {
            return;
        }
        long clanId;
        try {
            clanId = new ByteReader(plaintext).readLong();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14305 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState state = player;
        Clan clan = clanStore.find(clanId).orElse(null);
        if (clan == null) {
            LOG.warn("14305 userId={}: clan {} not found", state.account().userId(), clanId);
            return;
        }
        byte[] joinedCommand;
        byte[] roleUpdateCommand;
        byte[] streamBody;
        byte[] eventBody = null;
        synchronized (state) {
            if (state.account().clanId() > 0) {
                return;
            }
            synchronized (clan) {
                if (clan.isFull()) {
                    return;
                }
                if (state.account().trophies() < clan.requiredTrophies()) {
                    LOG.info("14305 userId={}: {} trophies below required {} for clan {}",
                            state.account().userId(), state.account().trophies(),
                            clan.requiredTrophies(), clan.id());
                    return;
                }
                Clan.Member member = newMember(state, Clan.ROLE_MEMBER);
                member.setOrder(clan.memberCount() + 1);
                member.setPreviousOrder(member.order());
                clan.addMember(member);
                applyClanAccount(state, clan, member);
                Clan.ChatMessage event = clanEvent(clan, Clan.EVENT_JOIN, state);
                clan.addChatMessage(event);
                clanStore.save(clan);
                long now = System.currentTimeMillis() / 1000L;
                eventBody = AllianceStreamEntryMessage.encode(event, now);
                streamBody = AllianceStreamMessage.encode(clan, now);
                joinedCommand = AvailableServerCommandMessage.joinedAlliance(clan);
                roleUpdateCommand = AvailableServerCommandMessage.allianceRoleUpdate(
                        clan, member.role());
            }
            accountStore.savePlayerNow(state);
        }
        // C# JoinAllianceMessage: JoinedAllianceCommand, AllianceRoleUpdateCommand,
        // AllianceStreamMessage, then the join event pushed to every online member.
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, joinedCommand);
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, roleUpdateCommand);
        sendEncrypted(ctx, AllianceStreamMessage.ID, streamBody);
        if (eventBody != null) {
            chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, eventBody, 0L);
        }
        LOG.info("14305 JoinAlliance: userId={}, clan={}", state.account().userId(), clan.id());
    }

    private void handleLeaveAlliance(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14308");
        if (plaintext == null) {
            return;
        }
        PlayerState state = player;
        long clanId;
        byte[] leftCommand;
        byte[] eventBody = null;
        synchronized (state) {
            clanId = state.account().clanId();
            if (clanId <= 0) {
                leftCommand = AvailableServerCommandMessage.leftAlliance(0L, 1);
            } else {
                Clan clan = clanStore.find(clanId).orElse(null);
                long userId = state.account().userId();
                if (clan != null) {
                    synchronized (clan) {
                        Clan.Member leaving = clan.removeMember(userId);
                        if (clan.memberCount() == 0) {
                            clanStore.delete(clanId);
                        } else {
                            if (leaving != null && leaving.role() == Clan.ROLE_LEADER) {
                                Clan.Member successor = pickSuccessor(clan);
                                if (successor != null) {
                                    successor.setRole(Clan.ROLE_LEADER);
                                    PlayerState successorState = accountStore.findPlayer(successor.userId());
                                    if (successorState != null) {
                                        applyClanAccount(successorState, clan, successor);
                                        accountStore.savePlayerNow(successorState);
                                    }
                                    byte[] roleUpdate = AvailableServerCommandMessage
                                            .allianceRoleUpdate(clan, Clan.ROLE_LEADER);
                                    chatHub.deliverToPlayer(successor.userId(),
                                            AvailableServerCommandMessage.ID, roleUpdate);
                                }
                            }
                            Clan.ChatMessage event = clanEvent(clan, Clan.EVENT_LEAVE, state);
                            clan.addChatMessage(event);
                            clanStore.save(clan);
                            eventBody = AllianceStreamEntryMessage.encode(event,
                                    System.currentTimeMillis() / 1000L);
                        }
                    }
                }
                state.replaceAccount(state.account().withClanProfile(0, "", 0, 0, 1));
                state.markDirty();
                accountStore.savePlayerNow(state);
                leftCommand = AvailableServerCommandMessage.leftAlliance(clanId, 1);
            }
        }
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, leftCommand);
        if (eventBody != null) {
            chatHub.broadcastToClan(clanId, AllianceStreamEntryMessage.ID, eventBody,
                    state.account().userId());
        }
        LOG.info("14308 LeaveAlliance: userId={}, clan={}", state.account().userId(), clanId);
    }

    private static Clan.Member pickSuccessor(Clan clan) {
        Clan.Member best = null;
        for (Clan.Member candidate : clan.members()) {
            if (best == null || candidate.role() > best.role()) {
                best = candidate;
            }
        }
        return best;
    }

    private void removePlayerFromClan(PlayerState state) {
        long clanId;
        synchronized (state) {
            clanId = state.account().clanId();
        }
        if (clanId <= 0) {
            return;
        }
        Clan clan = clanStore.find(clanId).orElse(null);
        if (clan != null) {
            synchronized (clan) {
                Clan.Member leaving = clan.removeMember(state.account().userId());
                if (clan.memberCount() == 0) {
                    clanStore.delete(clanId);
                } else {
                    if (leaving != null && leaving.role() == Clan.ROLE_LEADER) {
                        Clan.Member successor = pickSuccessor(clan);
                        if (successor != null) {
                            successor.setRole(Clan.ROLE_LEADER);
                        }
                    }
                    clanStore.save(clan);
                }
            }
        }
        state.replaceAccount(state.account().withClanProfile(0, "", 0, 0, 1));
    }

    private void handleEditAllianceSettings(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14316");
        if (plaintext == null) {
            return;
        }
        String description;
        int badgeId;
        int type;
        int requiredTrophies;
        int warFrequency;
        int origin;
        int warStatus;
        try {
            ByteReader reader = new ByteReader(plaintext);
            description = reader.readString();
            if (reader.remaining() >= 4) {
                reader.readInt(); // unknown
            }
            badgeId = reader.readInt();
            type = reader.readInt();
            requiredTrophies = reader.readInt();
            warFrequency = reader.readInt();
            origin = reader.readInt();
            warStatus = reader.readByte();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14316 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState state = player;
        Clan clan = clanStore.find(state.account().clanId()).orElse(null);
        if (clan == null) {
            LOG.warn("14316 userId={}: not in a clan", state.account().userId());
            return;
        }
        byte[] settingChanged;
        byte[] eventBody;
        synchronized (clan) {
            clan.setDescription(cleanString(description, "", 128));
            clan.setBadgeId(badgeId);
            clan.setType(type);
            clan.setRequiredTrophies(Math.max(0, requiredTrophies));
            clan.setWarFrequency(warFrequency);
            clan.setOrigin(origin != 0 ? origin : clan.origin());
            applyWarStatus(clan, warStatus);
            Clan.ChatMessage event = clanEvent(clan, Clan.EVENT_SETTINGS, state);
            clan.addChatMessage(event);
            clanStore.save(clan);
            eventBody = AllianceStreamEntryMessage.encode(event, System.currentTimeMillis() / 1000L);
            settingChanged = AvailableServerCommandMessage.allianceSettingChanged(clan);
        }
        syncClanProfile(state);
        accountStore.savePlayerNow(state);
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, settingChanged);
        chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, eventBody,
                state.account().userId());
        LOG.info("14316 ChangeAllianceSettings: userId={}, clan={}", state.account().userId(), clan.id());
    }

    private void handleAllianceChat(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14315");
        if (plaintext == null) {
            return;
        }
        String message;
        try {
            message = new ByteReader(plaintext).readString();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14315 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        if (message == null || message.isEmpty() || message.length() >= 420) {
            return;
        }
        PlayerState state = player;
        Clan clan = clanStore.find(state.account().clanId()).orElse(null);
        if (clan == null) {
            return;
        }
        byte[] body;
        synchronized (clan) {
            Clan.ChatMessage entry = new Clan.ChatMessage(Clan.STREAM_CHAT);
            entry.setId(clan.nextChatMessageId());
            setSender(entry, state, clan);
            entry.setMessage(message);
            clan.addChatMessage(entry);
            clanStore.save(clan);
            body = AllianceStreamEntryMessage.encode(entry, System.currentTimeMillis() / 1000L);
        }
        chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, body, 0L);
        LOG.info("14315 ClanChat: userId={}, clan={}, '{}'", state.account().userId(), clan.id(), message);
    }

    private void handleRequestAllianceUnits(PlayerState state, String message) {
        Clan clan = clanStore.find(state.account().clanId()).orElse(null);
        if (clan == null) {
            return;
        }
        int capacity;
        synchronized (state) {
            capacity = state.village().resourceCaps().castleCapacity();
        }
        if (capacity <= 0) {
            return;
        }
        int used = state.allianceHousingUsed(GameData.getDefault());
        if (used >= capacity) {
            return;
        }
        long now = System.currentTimeMillis() / 1000L;
        byte[] removedBody = null;
        byte[] entryBody;
        int requestId;
        synchronized (clan) {
            List<Clan.ChatMessage> existing = new ArrayList<>(clan.chatMessages());
            for (Clan.ChatMessage old : existing) {
                if (old.type() == Clan.STREAM_TROOP_REQUEST
                        && old.senderId() == state.account().userId()) {
                    clan.removeChatMessage(old);
                    removedBody = AllianceStreamEntryRemovedMessage.encode(old.id());
                    break;
                }
            }
            requestId = clan.nextChatMessageId();
            Clan.ChatMessage request = new Clan.ChatMessage(Clan.STREAM_TROOP_REQUEST);
            request.setId(requestId);
            setSender(request, state, clan);
            request.setMessage(message == null ? "" : cleanString(message, "", 120));
            request.setMaxTroop(capacity);
            request.setMaxSpell(0);
            request.setDonatedTroop(used);
            request.setDonatedSpell(0);
            clan.addChatMessage(request);
            clanStore.save(clan);
            entryBody = AllianceStreamEntryMessage.encode(request, now);
        }
        if (removedBody != null) {
            chatHub.broadcastToClan(clan.id(), AllianceStreamEntryRemovedMessage.ID, removedBody, 0L);
        }
        chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, entryBody, 0L);
        LOG.info("511 RequestAllianceUnits: userId={}, clan={}, capacity={}, used={}, message='{}'",
                state.account().userId(), clan.id(), capacity, used, message);
        if (!chatHub.isClanMemberOnline(clan.id(), state.account().userId())) {
            long userId = state.account().userId();
            if (context != null && context.channel().isActive()) {
                context.executor().schedule(() -> autoDonate(userId, clan.id(), requestId),
                        2_500L, TimeUnit.MILLISECONDS);
            }
        }
    }

    private void handleRequestAllianceUnitsFrame(ChannelHandlerContext ctx, Frame frame) {
        // 14313 is not a standard 8.709.16 packet in the C# reference; consume nonce safely.
        decryptLoggedPayload(ctx, frame, "14313");
    }

    private static final int TROOP_ARCHER = 4_000_001;
    private static final int TROOP_GIANT = 4_000_003;
    private static final String BOT_NAME = "Clan Bot";

    private void autoDonate(long userId, long clanId, int requestId) {
        PlayerState state = this.player;
        if (state == null || context == null || !context.channel().isActive()
                || state.account().userId() != userId
                || state.account().clanId() != clanId) {
            return;
        }
        if (chatHub.isClanMemberOnline(clanId, userId)) {
            return;
        }
        Clan clan = clanStore.find(clanId).orElse(null);
        if (clan == null) {
            return;
        }
        GameData gameData = GameData.getDefault();
        Clan.ChatMessage request;
        synchronized (clan) {
            request = clan.findChatMessage(requestId);
            if (request == null || request.type() != Clan.STREAM_TROOP_REQUEST
                    || request.senderId() != userId) {
                return;
            }
        }
        int capacity;
        synchronized (state) {
            capacity = request.maxTroop() > 0
                    ? request.maxTroop() : state.village().resourceCaps().castleCapacity();
        }
        int used;
        synchronized (state) {
            used = state.allianceHousingUsed(gameData);
        }
        int remaining = Math.max(0, capacity - used);
        if (remaining <= 0) {
            return;
        }
        int troopId = remaining >= 5 ? TROOP_GIANT : TROOP_ARCHER;
        GameData.UnitData unit = gameData.unit(troopId);
        int housing = unit == null ? 1 : Math.max(1, unit.housingSpace());
        int count = remaining / housing;
        if (count <= 0) {
            troopId = TROOP_ARCHER;
            unit = gameData.unit(troopId);
            housing = unit == null ? 1 : Math.max(1, unit.housingSpace());
            count = remaining / housing;
        }
        if (count <= 0) {
            return;
        }
        int addedHousing = count * housing;
        long botDonorId = 900_000_000L + clanId;
        byte[] updatedBody;
        synchronized (clan) {
            request = clan.findChatMessage(requestId);
            if (request == null) {
                return;
            }
            request.addDonation(botDonorId, troopId, count, housing, 0);
            Clan.Member receiverMember = clan.member(userId);
            if (receiverMember != null) {
                receiverMember.setReceived(receiverMember.received() + addedHousing);
            }
            clanStore.save(clan);
            updatedBody = AllianceStreamEntryMessage.encode(request,
                    System.currentTimeMillis() / 1000L);
        }
        byte[] receivedCommand;
        synchronized (state) {
            state.addAllianceUnit(botDonorId, troopId, count, 0);
            state.replaceAccount(state.account()
                    .withClanStats(state.account().clanDonated(),
                            state.account().clanReceived() + addedHousing));
            state.markDirty();
            receivedCommand = AvailableServerCommandMessage.receivedAllianceUnit(
                    BOT_NAME, troopId, 0);
        }
        accountStore.savePlayerNow(state);
        chatHub.broadcastToClan(clanId, AllianceStreamEntryMessage.ID, updatedBody, 0L);
        chatHub.deliverToPlayer(userId, AvailableServerCommandMessage.ID, receivedCommand);
        LOG.info("Auto-donate bot filled CC for userId={}, clan={}, request={}: troop={}, count={}, housing={}",
                userId, clanId, requestId, troopId, count, addedHousing);
    }

    private void handleDonateAllianceUnit(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14310");
        if (plaintext == null) {
            return;
        }
        int troopId;
        int messageId;
        int buyTroop;
        try {
            ByteReader reader = new ByteReader(plaintext);
            reader.readInt(); // unknown/home id
            troopId = reader.readInt();
            reader.readInt(); // unknown
            messageId = reader.readInt();
            buyTroop = reader.readByte();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14310 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState donor = player;
        Clan clan = clanStore.find(donor.account().clanId()).orElse(null);
        if (clan == null) {
            return;
        }
        GameData gameData = GameData.getDefault();
        GameData.UnitData unit = gameData.unit(troopId);
        if (unit == null) {
            return;
        }
        int housing = Math.max(1, unit.housingSpace());
        if (housing <= 0) {
            return;
        }
        byte[] donatedCommand;
        byte[] receivedCommand = null;
        byte[] updatedBody;
        long receiverId;
        synchronized (donor) {
            synchronized (clan) {
                Clan.ChatMessage request = clan.findChatMessage(messageId);
                if (request == null || request.type() != Clan.STREAM_TROOP_REQUEST) {
                    return;
                }
                receiverId = request.senderId();
                if (receiverId == donor.account().userId()) {
                    return;
                }
                if (request.donatedTroop() + housing > request.maxTroop()) {
                    return;
                }
                if (buyTroop >= 1) {
                    if (!donor.hasEnoughDiamonds(1)) {
                        return;
                    }
                    donor.useDiamonds(1);
                } else {
                    if (donor.unitCount(troopId) <= 0) {
                        return;
                    }
                    donor.consumeTroop(troopId, 1);
                }
                int level = 0;
                request.addDonation(donor.account().userId(), troopId, 1, housing, level);
                Clan.Member donorMember = clan.member(donor.account().userId());
                if (donorMember != null) {
                    donorMember.setDonated(donorMember.donated() + housing);
                }
                donor.replaceAccount(donor.account().withClanStats(
                        donor.account().clanDonated() + housing,
                        donor.account().clanReceived()));
                donor.markDirty();
                clan.addExperienceForDonation(housing);
                PlayerState receiver = accountStore.findOrLoadPlayer(receiverId);
                if (receiver != null) {
                    synchronized (receiver) {
                        receiver.addAllianceUnit(donor.account().userId(), troopId, 1, level);
                        receiver.replaceAccount(receiver.account().withClanStats(
                                receiver.account().clanDonated(),
                                receiver.account().clanReceived() + housing));
                        receiver.markDirty();
                        Clan.Member receiverMember = clan.member(receiverId);
                        if (receiverMember != null) {
                            receiverMember.setReceived(receiverMember.received() + housing);
                        }
                    }
                    accountStore.savePlayerNow(receiver);
                }
                clanStore.save(clan);
                donatedCommand = AvailableServerCommandMessage.donatedAllianceUnit(
                        messageId, troopId);
                receivedCommand = AvailableServerCommandMessage.receivedAllianceUnit(
                        donor.account().name(), troopId, level);
                updatedBody = AllianceStreamEntryMessage.encode(request,
                        System.currentTimeMillis() / 1000L);
            }
            accountStore.savePlayerNow(donor);
        }
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, donatedCommand);
        if (receivedCommand != null) {
            chatHub.deliverToPlayer(receiverId, AvailableServerCommandMessage.ID, receivedCommand);
        }
        chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, updatedBody, 0L);
        LOG.info("14310 DonateAllianceUnit: donor={}, receiver={}, troop={}, messageId={}",
                donor.account().userId(), receiverId, troopId, messageId);
    }

    private void handleVisitHome(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14113");
        if (plaintext == null) {
            return;
        }
        long targetId;
        try {
            targetId = new ByteReader(plaintext).readLong();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14113 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState visitor = player;
        PlayerState target = targetId == visitor.account().userId()
                ? visitor : accountStore.findOrLoadPlayer(targetId);
        if (target == null) {
            LOG.warn("14113 userId={}: target {} not found", visitor.account().userId(), targetId);
            return;
        }
        byte[] body;
        synchronized (target) {
            syncClanProfile(target);
            syncClanProfile(visitor);
            target.village().tick();
            target.refreshShieldTimes(target.village().lastTickSaved());
            body = VisitedHomeDataMessage.encode(target, visitor, target.village().toJson());
        }
        sendEncrypted(ctx, VisitedHomeDataMessage.ID, body);
        LOG.info("14113 VisitHome: visitor={}, target={}", visitor.account().userId(), targetId);
    }

    private void handleChallengeCommand(PlayerState state, String message, int layoutId) {
        Clan clan = clanStore.find(state.account().clanId()).orElse(null);
        if (clan == null) {
            return;
        }
        long now = System.currentTimeMillis() / 1000L;
        byte[] removedBody = null;
        byte[] entryBody;
        synchronized (clan) {
            List<Clan.ChatMessage> existing = new ArrayList<>(clan.chatMessages());
            for (Clan.ChatMessage old : existing) {
                if (old.type() == Clan.STREAM_CHALLENGE) {
                    clan.removeChatMessage(old);
                    removedBody = AllianceStreamEntryRemovedMessage.encode(old.id());
                    break;
                }
            }
            Clan.ChatMessage challenge = new Clan.ChatMessage(Clan.STREAM_CHALLENGE);
            challenge.setId(clan.nextChatMessageId());
            setSender(challenge, state, clan);
            challenge.setMessage(message == null || message.trim().isEmpty()
                    ? "Friendly Challenge" : cleanString(message, "Friendly Challenge", 120));
            challenge.setLayoutId(Math.max(0, Math.min(5, layoutId)));
            clan.addChatMessage(challenge);
            clanStore.save(clan);
            entryBody = AllianceStreamEntryMessage.encode(challenge, now);
        }
        if (removedBody != null) {
            chatHub.broadcastToClan(clan.id(), AllianceStreamEntryRemovedMessage.ID, removedBody, 0L);
        }
        chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, entryBody, 0L);
        LOG.info("574 FriendlyChallenge: userId={}, clan={}, layout={}, message='{}'",
                state.account().userId(), clan.id(), layoutId, message);
    }

    private Clan.ChatMessage findChallenge(PlayerState state, int messageId) {
        Clan clan = clanStore.find(state.account().clanId()).orElse(null);
        if (clan == null) {
            return null;
        }
        return clan.findChatMessage(messageId);
    }

    private void handleChallengeAttack(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14120");
        if (plaintext == null) {
            return;
        }
        int messageId;
        try {
            ByteReader reader = new ByteReader(plaintext);
            reader.readInt(); // unknown
            messageId = reader.readInt();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14120 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState visitor = player;
        Clan.ChatMessage challenge = findChallenge(visitor, messageId);
        if (challenge == null) {
            LOG.warn("14120 userId={}: challenge message {} not found", visitor.account().userId(), messageId);
            return;
        }
        long ownerId = challenge.senderId();
        PlayerState owner = ownerId == visitor.account().userId()
                ? visitor : accountStore.findOrLoadPlayer(ownerId);
        if (owner == null) {
            LOG.warn("14120 userId={}: challenge owner {} not found", visitor.account().userId(), ownerId);
            return;
        }
        byte[] body;
        BattleSession.BattleTarget target;
        synchronized (visitor) {
            if (battle == null) {
                battle = new BattleSession(visitor, accountStore);
            }
            target = battle.startFriendly(owner, challenge.layoutId());
            if (target == null) {
                return;
            }
            body = EnemyHomeDataMessage.encode(target, visitor);
        }
        sendEncrypted(ctx, EnemyHomeDataMessage.ID, body);
        LOG.info("14120 FriendlyChallengeAttack: attacker={}, owner={}, layout={}, messageId={}",
                visitor.account().userId(), ownerId, challenge.layoutId(), messageId);
    }

    private void handleChallengeVisit(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14111");
        if (plaintext == null) {
            return;
        }
        int messageId;
        try {
            ByteReader reader = new ByteReader(plaintext);
            reader.readInt(); // unknown
            messageId = reader.readInt();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14111 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState visitor = player;
        Clan.ChatMessage challenge = findChallenge(visitor, messageId);
        if (challenge == null) {
            return;
        }
        PlayerState owner = challenge.senderId() == visitor.account().userId()
                ? visitor : accountStore.findOrLoadPlayer(challenge.senderId());
        if (owner == null) {
            return;
        }
        byte[] body;
        synchronized (owner) {
            syncClanProfile(owner);
            owner.village().tick();
            owner.refreshShieldTimes(owner.village().lastTickSaved());
            String villageJson = owner.village().toJsonForLayout(challenge.layoutId());
            body = VisitedHomeDataMessage.encode(owner, visitor, villageJson);
        }
        sendEncrypted(ctx, VisitedHomeDataMessage.ID, body);
    }

    private void handleChallengeCancel(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14125");
        if (plaintext == null) {
            return;
        }
        PlayerState state = player;
        Clan clan = clanStore.find(state.account().clanId()).orElse(null);
        if (clan == null) {
            return;
        }
        int removedId = -1;
        synchronized (clan) {
            List<Clan.ChatMessage> existing = new ArrayList<>(clan.chatMessages());
            for (Clan.ChatMessage old : existing) {
                if (old.type() == Clan.STREAM_CHALLENGE) {
                    clan.removeChatMessage(old);
                    removedId = old.id();
                    break;
                }
            }
            if (removedId >= 0) {
                clanStore.save(clan);
            }
        }
        if (removedId >= 0) {
            broadcastStreamRemoved(clan, removedId);
        }
    }

    private void handleAllianceWarHistory(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14336");
        if (plaintext == null) {
            return;
        }
        // AskForAllianceWarHistoryMessage carries (long AllianceID, long WarID); as in C# the
        // reply always uses the requester's current alliance.
        Clan clan = clanStore.find(player.account().clanId()).orElse(null);
        if (clan == null || clan.member(player.account().userId()) == null) {
            LOG.info("14336 AskForAllianceWarHistory: userId={} has no clan, no 24338 sent",
                    player.account().userId());
            return;
        }
        byte[] body = AllianceWarHistoryMessage.encode(clan);
        sendEncrypted(ctx, AllianceWarHistoryMessage.ID, body);
        LOG.info("14336 AskForAllianceWarHistory: userId={}, clanId={}, bytes={}, payloadBytes={}",
                player.account().userId(), clan.id(), body.length, plaintext.length);
    }

    private void handleTopAlliances(ChannelHandlerContext ctx, Frame frame, boolean allowLocalFlag) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, String.valueOf(frame.messageId()));
        if (plaintext == null) {
            return;
        }
        // C# TopGlobalAlliancesMessage reads a trailing/only flag byte: 0 -> global, else local.
        // 14402 TopLocalAlliancesMessage always answers with LocalAlliancesMessage.
        boolean local = !allowLocalFlag;
        if (allowLocalFlag) {
            if (plaintext.length >= 10) {
                local = plaintext[9] != 0;
            } else if (plaintext.length >= 1) {
                local = plaintext[0] != 0;
            }
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        int messageId = local
                ? LeaderboardMessages.LOCAL_ALLIANCES_ID : LeaderboardMessages.GLOBAL_ALLIANCES_ID;
        byte[] body;
        try {
            List<Clan> clans = clanStore.all();
            body = local
                    ? LeaderboardMessages.localAlliances(clans)
                    : LeaderboardMessages.globalAlliances(clans, nowSeconds);
        } catch (RuntimeException e) {
            LOG.warn("{} TopAlliances failed for userId={}: {}; sending empty list",
                    frame.messageId(), player.account().userId(), e.toString());
            body = local
                    ? LeaderboardMessages.localAlliances(com.ucs.server.util.Compat.listOf())
                    : LeaderboardMessages.globalAlliances(com.ucs.server.util.Compat.listOf(), nowSeconds);
        }
        sendEncrypted(ctx, messageId, body);
        LOG.info("{} TopAlliances: userId={}, local={}, response={}, bytes={}",
                frame.messageId(), player.account().userId(), local, messageId, body.length);
    }

    private void handleTopPlayers(ChannelHandlerContext ctx, Frame frame, boolean local) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, String.valueOf(frame.messageId()));
        if (plaintext == null) {
            return;
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        int messageId = local
                ? LeaderboardMessages.LOCAL_PLAYERS_ID : LeaderboardMessages.GLOBAL_PLAYERS_ID;
        synchronized (player) {
            byte[] body;
            int accountsCount = 0;
            try {
                List<Account> accounts = accountStore.allAccounts();
                accountsCount = accounts.size();
                body = local
                        ? LeaderboardMessages.localPlayers(player.account(), accounts, clanStore, nowSeconds)
                        : LeaderboardMessages.globalPlayers(accounts, clanStore, nowSeconds);
            } catch (RuntimeException e) {
                LOG.warn("{} TopPlayers failed for userId={}: {}; sending empty list",
                        frame.messageId(), player.account().userId(), e.toString());
                body = local
                        ? LeaderboardMessages.localPlayers(player.account(), com.ucs.server.util.Compat.listOf(), clanStore, nowSeconds)
                        : LeaderboardMessages.globalPlayers(com.ucs.server.util.Compat.listOf(), clanStore, nowSeconds);
            }
            sendEncrypted(ctx, messageId, body);
            LOG.info("{} TopPlayers: userId={}, local={}, response={}, bytes={}, accounts={}",
                    frame.messageId(), player.account().userId(), local, messageId, body.length,
                    accountsCount);
        }
    }

    private void handlePreviousGlobalPlayers(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14406");
        if (plaintext == null) {
            return;
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        byte[] body = LeaderboardMessages.previousGlobalPlayers(nowSeconds);
        sendEncrypted(ctx, LeaderboardMessages.PREVIOUS_GLOBAL_PLAYERS_ID, body);
        LOG.info("14406 TopPreviousGlobalPlayers: userId={}, bytes={}",
                player.account().userId(), body.length);
    }

    private void handleTopLeaguePlayers(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14503");
        if (plaintext == null) {
            return;
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        int leagueId = player.account().leagueId();
        synchronized (player) {
            byte[] body;
            int accountsCount = 0;
            try {
                List<Account> accounts = accountStore.allAccounts();
                accountsCount = accounts.size();
                body = LeaderboardMessages.leaguePlayers(player.account(), accounts, clanStore,
                        leagueId, nowSeconds);
            } catch (RuntimeException e) {
                LOG.warn("14503 TopLeaguePlayers failed for userId={}: {}; sending empty list",
                        player.account().userId(), e.toString());
                body = LeaderboardMessages.leaguePlayers(player.account(), com.ucs.server.util.Compat.listOf(), clanStore,
                        leagueId, nowSeconds);
            }
            sendEncrypted(ctx, LeaderboardMessages.LEAGUE_PLAYERS_ID, body);
            LOG.info("14503 TopLeaguePlayers: userId={}, leagueId={}, response=24503, bytes={}, accounts={}",
                    player.account().userId(), leagueId, body.length, accountsCount);
        }
    }

    private void handleClanWarPacket(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, String.valueOf(frame.messageId()));
        if (plaintext == null) {
            return;
        }
        sendClanWarDisabled(player);
    }

    private void sendClanWarDisabled(PlayerState state) {
        if (state == null) {
            return;
        }
        long now = System.currentTimeMillis() / 1000L;
        Clan clan = clanStore.find(state.account().clanId()).orElse(null);
        Clan.ChatMessage entry = new Clan.ChatMessage(Clan.STREAM_CHAT);
        entry.setId(clan == null ? 1 : clan.nextChatMessageId());
        entry.setSenderId(0L);
        entry.setHomeId(0L);
        entry.setSenderName("System");
        entry.setSenderLevel(1);
        entry.setSenderLeagueId(0);
        entry.setSenderRole(0);
        entry.setTimestamp(now);
        entry.setMessage(WAR_DISABLED_MESSAGE);
        if (clan != null) {
            synchronized (clan) {
                clan.addChatMessage(entry);
                clanStore.save(clan);
            }
            byte[] body = AllianceStreamEntryMessage.encode(entry, now);
            chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, body, 0L);
        } else if (context != null && context.channel().isActive()) {
            byte[] body = AllianceStreamEntryMessage.encode(entry, now);
            sendEncrypted(context, AllianceStreamEntryMessage.ID, body);
        }
        LOG.info("Clan war packet stub: userId={}, message='{}'", state.account().userId(),
                WAR_DISABLED_MESSAGE);
    }

    // ------------------------------------------------------------------
    // War preference (14701 / command 570)
    // ------------------------------------------------------------------

    private void handleWarPreferencePacket(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14701");
        if (plaintext == null) {
            return;
        }
        int status = -1;
        if (plaintext.length == 0) {
            synchronized (player) {
                status = player.toggleWarPreference();
            }
        } else {
            try {
                ByteReader reader = new ByteReader(plaintext);
                if (plaintext.length == 1) {
                    status = reader.readByte() != 0 ? 1 : 0;
                } else if (plaintext.length >= 8) {
                    int first = reader.readInt();
                    int second = reader.readInt();
                    if (plaintext.length == 8 && first == 0 && second == 1) {
                        // Tolerate a single int64 status payload as well.
                        status = 1;
                    } else if (first == 0 || first == 1) {
                        status = first;
                    } else if (second == 0 || second == 1) {
                        status = second;
                    } else {
                        status = first != 0 ? 1 : 0;
                    }
                } else if (plaintext.length >= 4) {
                    int value = reader.readInt();
                    if (value == 0 || value == 1) {
                        status = value;
                    } else {
                        synchronized (player) {
                            status = player.toggleWarPreference();
                        }
                    }
                }
            } catch (RuntimeException e) {
                LOG.warn("Malformed 14701 from {}: {}", ctx.channel().remoteAddress(), e.toString());
                return;
            }
        }
        if (status >= 0) {
            applyWarPreference(player, status == 0 ? 0 : 1, true);
            LOG.info("14701 WarPreference: userId={}, status={}", player.account().userId(),
                    player.account().warPreference());
        }
    }

    private void applyWarPreference(PlayerState state, int warPreference, boolean respond) {
        if (state == null) {
            return;
        }
        int status = warPreference == 0 ? 0 : 1;
        synchronized (state) {
            state.setWarPreference(status);
            long clanId = state.account().clanId();
            if (clanId > 0) {
                Clan clan = clanStore.find(clanId).orElse(null);
                if (clan != null) {
                    synchronized (clan) {
                        Clan.Member member = clan.member(state.account().userId());
                        if (member != null && member.warOptIn() != status) {
                            member.setWarOptIn(status);
                            clanStore.save(clan);
                        }
                    }
                }
            }
            accountStore.savePlayerNow(state);
        }
        if (respond) {
            ChannelHandlerContext ctx = this.context;
            if (ctx != null && ctx.channel().isActive()) {
                sendEncrypted(ctx, AvailableServerCommandMessage.ID,
                        AvailableServerCommandMessage.warPreference(status));
            }
        }
    }

    // ------------------------------------------------------------------
    // Clash Friends (10504/10502/10507/10506 -> 20105/20106)
    // ------------------------------------------------------------------

    private static long decodeFriendId(byte[] plaintext) {
        if (plaintext == null || plaintext.length < 4) {
            return 0L;
        }
        ByteReader reader = new ByteReader(plaintext);
        if (plaintext.length >= 8) {
            return reader.readLong();
        }
        return reader.readUInt();
    }

    private void sendFriendUpdate(ChannelHandlerContext ctx, long friendId, int status) {
        sendEncrypted(ctx, FriendListUpdateMessage.ID,
                FriendListUpdateMessage.encode(friendId, status));
    }

    private void handleAskForFriendList(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, String.valueOf(frame.messageId()));
        if (plaintext == null) {
            return;
        }
        PlayerState state = player;
        byte[] body;
        synchronized (state) {
            body = FriendListMessage.encode(state, accountStore);
        }
        sendEncrypted(ctx, FriendListMessage.ID, body);
        LOG.info("{} AskForFriendList: userId={}, bytes={}", frame.messageId(),
                state.account().userId(), body.length);
    }

    private void handleAddFriend(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "10502");
        if (plaintext == null) {
            return;
        }
        long friendId = decodeFriendId(plaintext);
        PlayerState state = player;
        long selfId = state.account().userId();
        if (friendId <= 0L || friendId == selfId) {
            LOG.warn("10502 AddFriend ignored: userId={}, invalid friendId={}", selfId, friendId);
            return;
        }
        PlayerState target = accountStore.findPlayer(friendId);
        if (target == null) {
            target = accountStore.findOrLoadPlayer(friendId);
        }
        if (target == null) {
            try {
                target = accountStore.loginPlayer(friendId, 0L, null, Account.DEFAULT_REGION);
            } catch (RuntimeException e) {
                LOG.warn("10502 AddFriend: could not create target profile {}: {}",
                        friendId, e.toString());
            }
        }
        synchronized (state) {
            boolean targetChanged = false;
            if (target != null && target != state) {
                synchronized (target) {
                    boolean autoAccept = state.hasIncomingFriendRequest(friendId)
                            || target.hasOutgoingFriendRequest(selfId);
                    if (autoAccept) {
                        state.addFriend(friendId);
                        target.addFriend(selfId);
                    } else {
                        state.addOutgoingFriendRequest(friendId);
                        target.addIncomingFriendRequest(selfId);
                    }
                    targetChanged = true;
                }
                if (targetChanged) {
                    accountStore.savePlayerNow(target);
                }
            } else {
                state.addOutgoingFriendRequest(friendId);
            }
            accountStore.savePlayerNow(state);
        }
        sendFriendUpdate(ctx, friendId, FriendListUpdateMessage.STATUS_ADDED);
        LOG.info("10502 AddFriend: userId={}, friendId={}, targetFound={}", selfId, friendId,
                target != null);
    }

    private void handleAcceptFriend(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "10507");
        if (plaintext == null) {
            return;
        }
        long friendId = decodeFriendId(plaintext);
        PlayerState state = player;
        long selfId = state.account().userId();
        if (friendId <= 0L || friendId == selfId) {
            return;
        }
        PlayerState target = accountStore.findPlayer(friendId);
        if (target == null) {
            target = accountStore.findOrLoadPlayer(friendId);
        }
        synchronized (state) {
            state.addFriend(friendId);
            if (target != null && target != state) {
                synchronized (target) {
                    target.addFriend(selfId);
                }
                accountStore.savePlayerNow(target);
            }
            accountStore.savePlayerNow(state);
        }
        sendFriendUpdate(ctx, friendId, FriendListUpdateMessage.STATUS_ADDED);
        LOG.info("10507 AcceptFriend: userId={}, friendId={}", selfId, friendId);
    }

    private void handleRemoveFriend(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "10506");
        if (plaintext == null) {
            return;
        }
        long friendId = decodeFriendId(plaintext);
        PlayerState state = player;
        long selfId = state.account().userId();
        if (friendId <= 0L) {
            return;
        }
        PlayerState target = accountStore.findPlayer(friendId);
        if (target == null) {
            target = accountStore.findOrLoadPlayer(friendId);
        }
        synchronized (state) {
            boolean removedSelf = state.removeFriend(friendId);
            boolean removedTarget = false;
            if (target != null && target != state) {
                synchronized (target) {
                    removedTarget = target.removeFriend(selfId);
                }
                if (removedTarget) {
                    accountStore.savePlayerNow(target);
                }
            }
            if (removedSelf || removedTarget) {
                accountStore.savePlayerNow(state);
            }
        }
        sendFriendUpdate(ctx, friendId, FriendListUpdateMessage.STATUS_REMOVED);
        LOG.info("10506 RemoveFriend: userId={}, friendId={}", selfId, friendId);
    }

    // ------------------------------------------------------------------
    // Avatar stream deletion (14405 -> 24418)
    // ------------------------------------------------------------------

    private static long[] decodeRemoveEntryIds(byte[] plaintext) {
        if (plaintext == null || plaintext.length < 4) {
            return new long[]{0L};
        }
        if (plaintext.length < 8) {
            return new long[]{Integer.toUnsignedLong(new ByteReader(plaintext).readInt())};
        }
        if (plaintext.length >= 20) {
            try {
                ByteReader reader = new ByteReader(plaintext);
                int marker = reader.readInt();
                if (marker == 4) {
                    reader.readLong(); // userId
                    return new long[]{reader.readLong()};
                }
            } catch (RuntimeException ignored) {
                // fall through to generic decoding
            }
        }
        long first = new ByteReader(plaintext).readLong();
        long last = new ByteReader(plaintext, plaintext.length - 8, 8).readLong();
        return first == last ? new long[]{first} : new long[]{last, first};
    }

    private void handleRemoveAvatarStreamEntry(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14405");
        if (plaintext == null) {
            return;
        }
        long[] candidates = decodeRemoveEntryIds(plaintext);
        long removedId = 0L;
        boolean removed = false;
        PlayerState state = player;
        synchronized (state) {
            for (long candidate : candidates) {
                if (candidate != 0L && state.removeStreamEntry(candidate)) {
                    removedId = candidate;
                    removed = true;
                    break;
                }
            }
            if (removed) {
                accountStore.savePlayerNow(state);
            }
        }
        long responseId = removed ? removedId : candidates[0];
        sendEncrypted(ctx, AvatarStreamEntryRemovedMessage.ID,
                AvatarStreamEntryRemovedMessage.encode(responseId));
        LOG.info("14405 RemoveAvatarStreamEntry: userId={}, entryId={}, removed={}",
                state.account().userId(), responseId, removed);
    }

    // ------------------------------------------------------------------
    // Avatar stream entries: clan mail (14312 / command 537), invites
    // ------------------------------------------------------------------

    private void pushAvatarStreamEntry(long userId, PlayerState.StreamEntry entry, long nowSeconds) {
        if (userId <= 0L || entry == null) {
            return;
        }
        byte[] body = AvatarStreamMessage.encodeNewest(entry, nowSeconds);
        chatHub.deliverToPlayer(userId, AvatarStreamMessage.ID, body);
    }

    private void handleAllianceMailPacket(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14312");
        if (plaintext == null) {
            return;
        }
        String message;
        try {
            message = new ByteReader(plaintext).readString();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14312 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        handleAllianceMail(player, message);
    }

    private void handleAllianceMail(PlayerState sender, String message) {
        if (sender == null) {
            return;
        }
        String text = cleanString(message, "", 500);
        if (text.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis() / 1000L;
        Account senderAccount = sender.account();
        long clanId = senderAccount.clanId();
        Clan clan = clanId > 0 ? clanStore.find(clanId).orElse(null) : null;
        List<Long> recipients = new ArrayList<>();
        if (clan != null) {
            synchronized (clan) {
                for (Clan.Member member : clan.members()) {
                    recipients.add(member.userId());
                }
            }
        }
        if (recipients.isEmpty()) {
            recipients.add(senderAccount.userId());
        }
        String allianceName = clan != null ? clan.name() : senderAccount.clanName();
        int badgeId = clan != null ? clan.badgeId() : senderAccount.clanBadgeId();
        int delivered = 0;
        for (long recipientId : recipients) {
            PlayerState target = recipientId == senderAccount.userId()
                    ? sender : accountStore.findPlayer(recipientId);
            if (target == null) {
                target = accountStore.findOrLoadPlayer(recipientId);
            }
            if (target == null) {
                continue;
            }
            PlayerState.StreamEntry stored;
            synchronized (target) {
                stored = target.addStreamEntry(PlayerState.StreamEntry.allianceMail(
                        senderAccount.userId(), senderAccount.name(), senderAccount.avatarLevel(),
                        senderAccount.leagueId(), clanId, allianceName, badgeId, text, now));
            }
            accountStore.savePlayerNow(target);
            pushAvatarStreamEntry(recipientId, stored, now);
            delivered++;
        }
        LOG.info("Alliance mail: sender={}, clan={}, recipients={}, message='{}'",
                senderAccount.userId(), clanId, delivered, text);
    }

    private void handleAllianceInvite(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14322");
        if (plaintext == null) {
            return;
        }
        long invitedId;
        try {
            invitedId = new ByteReader(plaintext).readLong();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14322 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState inviter = player;
        Account inviterAccount = inviter.account();
        Clan clan = clanStore.find(inviterAccount.clanId()).orElse(null);
        if (clan == null || invitedId <= 0L || invitedId == inviterAccount.userId()) {
            return;
        }
        PlayerState target = accountStore.findPlayer(invitedId);
        if (target == null) {
            target = accountStore.findOrLoadPlayer(invitedId);
        }
        if (target == null) {
            try {
                target = accountStore.loginPlayer(invitedId, 0L, null, Account.DEFAULT_REGION);
            } catch (RuntimeException e) {
                LOG.warn("14322 AllianceInvite: could not create target profile {}: {}",
                        invitedId, e.toString());
            }
        }
        if (target == null) {
            LOG.warn("14322 AllianceInvite: target {} not found", invitedId);
            return;
        }
        synchronized (target) {
            for (PlayerState.StreamEntry entry : target.streamEntries()) {
                if (entry.type() == PlayerState.STREAM_TYPE_ALLIANCE_INVITE
                        && entry.senderUserId() == inviterAccount.userId()
                        && entry.allianceId() == clan.id()) {
                    return;
                }
            }
        }
        long now = System.currentTimeMillis() / 1000L;
        PlayerState.StreamEntry stored;
        synchronized (target) {
            stored = target.addStreamEntry(PlayerState.StreamEntry.allianceInvite(
                    inviterAccount.userId(), inviterAccount.name(), inviterAccount.avatarLevel(),
                    inviterAccount.leagueId(), clan.id(), clan.name(), clan.badgeId(),
                    clan.level(), now));
        }
        accountStore.savePlayerNow(target);
        pushAvatarStreamEntry(invitedId, stored, now);
        LOG.info("14322 AllianceInvite: inviter={}, target={}, clan={}", inviterAccount.userId(),
                invitedId, clan.id());
    }

    private void handleAcceptInvite(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14323");
        if (plaintext == null) {
            return;
        }
        long messageId;
        long inviterId;
        try {
            ByteReader reader = new ByteReader(plaintext);
            messageId = reader.readLong();
            inviterId = reader.readLong();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14323 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState state = player;
        PlayerState inviter = accountStore.findPlayer(inviterId);
        if (inviter == null) {
            inviter = accountStore.findOrLoadPlayer(inviterId);
        }
        if (inviter == null) {
            return;
        }
        Clan clan = clanStore.find(inviter.account().clanId()).orElse(null);
        if (clan == null) {
            return;
        }
        byte[] joinedCommand;
        byte[] roleUpdateCommand;
        byte[] streamBody;
        byte[] eventBody = null;
        synchronized (state) {
            if (state.account().clanId() > 0) {
                return;
            }
            synchronized (clan) {
                if (clan.isFull()) {
                    return;
                }
                Clan.Member member = newMember(state, Clan.ROLE_MEMBER);
                member.setOrder(clan.memberCount() + 1);
                member.setPreviousOrder(member.order());
                clan.addMember(member);
                applyClanAccount(state, clan, member);
                Clan.ChatMessage event = clanEvent(clan, Clan.EVENT_JOIN, state);
                clan.addChatMessage(event);
                clanStore.save(clan);
                long now = System.currentTimeMillis() / 1000L;
                eventBody = AllianceStreamEntryMessage.encode(event, now);
                streamBody = AllianceStreamMessage.encode(clan, now);
                joinedCommand = AvailableServerCommandMessage.joinedAlliance(clan);
                roleUpdateCommand = AvailableServerCommandMessage.allianceRoleUpdate(
                        clan, member.role());
            }
            state.removeStreamEntry(messageId);
            accountStore.savePlayerNow(state);
        }
        // C# AcceptInviteMessage: JoinedAllianceCommand, AllianceRoleUpdateCommand,
        // AllianceStreamMessage, then the join event to every online member.
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, joinedCommand);
        sendEncrypted(ctx, AvailableServerCommandMessage.ID, roleUpdateCommand);
        sendEncrypted(ctx, AllianceStreamMessage.ID, streamBody);
        if (eventBody != null) {
            chatHub.broadcastToClan(clan.id(), AllianceStreamEntryMessage.ID, eventBody, 0L);
        }
        LOG.info("14323 AcceptInvite: userId={}, clan={}, messageId={}", state.account().userId(),
                clan.id(), messageId);
    }

    private void handleDeclineInvite(ChannelHandlerContext ctx, Frame frame) {
        byte[] plaintext = decryptLoggedPayload(ctx, frame, "14418");
        if (plaintext == null) {
            return;
        }
        long messageId;
        long inviterId;
        try {
            ByteReader reader = new ByteReader(plaintext);
            messageId = reader.readLong();
            inviterId = reader.readLong();
        } catch (RuntimeException e) {
            LOG.warn("Malformed 14418 from {}: {}", ctx.channel().remoteAddress(), e.toString());
            return;
        }
        PlayerState state = player;
        synchronized (state) {
            boolean removed = state.removeStreamEntry(messageId);
            if (!removed && inviterId > 0L) {
                for (PlayerState.StreamEntry entry : state.streamEntries()) {
                    if (entry.type() == PlayerState.STREAM_TYPE_ALLIANCE_INVITE
                            && entry.senderUserId() == inviterId) {
                        removed = state.removeStreamEntry(entry.id());
                        break;
                    }
                }
            }
            if (removed) {
                accountStore.savePlayerNow(state);
            }
        }
        LOG.info("14418 DeclineInvite: userId={}, inviter={}, messageId={}",
                state.account().userId(), inviterId, messageId);
    }

    private void sendLoginFailed(ChannelHandlerContext ctx, int errorCode, String reason) {
        byte[] body = LoginFailedMessage.encode(errorCode, reason);
        byte[] encrypted = crypto.encryptLoginFailed(body);
        send(ctx, LoginFailedMessage.ID, LoginFailedMessage.HEADER_VERSION, encrypted);
    }

    private static void send(ChannelHandlerContext ctx, int messageId, int version, byte[] payload) {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Outgoing frame: messageId={}, length={}, version={}, hex={}",
                    messageId, payload.length, version, hexPrefix(payload, 32));
        }
        ctx.writeAndFlush(new Frame(messageId, version, payload));
    }

    /** Hex dump limited to {@code maxBytes} with "..." when truncated. */
    private static String hexPrefix(byte[] bytes, int maxBytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        int limit = Math.min(bytes.length, Math.max(0, maxBytes));
        StringBuilder builder = new StringBuilder(limit * 3 + 4);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                builder.append(' ');
            }
            builder.append(String.format("%02x", bytes[i] & 0xFF));
        }
        if (bytes.length > limit) {
            builder.append(" ...");
        }
        return builder.toString();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        LOG.warn("Closing connection {} after pipeline error", ctx.channel().remoteAddress(), cause);
        ctx.close();
    }
}

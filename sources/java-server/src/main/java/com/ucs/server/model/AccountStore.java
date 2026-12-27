package com.ucs.server.model;

import com.ucs.server.data.GameData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Account/village store with optional local JSON persistence.
 *
 * <p>{@link #AccountStore()} keeps players only in memory (used by unit tests).
 * {@link #open(Path)} loads/saves {@code <playersDir>/<userId>.json} for every player. The
 * starter village JSON is loaded once from the classpath resource
 * {@code /offlinedata/starting_home_with_obstacles.json} (the first C# {@code m_vHomeDefault}
 * template: TH lvl=0, 5 buildings, 49 obstacles) and is used for newly seen accounts.</p>
 */
public final class AccountStore {

    private static final Logger LOG = LoggerFactory.getLogger(AccountStore.class);

    public static final String DEFAULT_VILLAGE_RESOURCE = "/offlinedata/starting_home_with_obstacles.json";

    private final ConcurrentHashMap<Long, PlayerState> players = new ConcurrentHashMap<>();
    private final AtomicLong nextUserId = new AtomicLong(1);
    private final String villageTemplate;
    private final GameData gameData;
    private final LongSupplier clock;
    private final PlayerRepository repository;
    private final SecureRandom secureRandom = new SecureRandom();

    public AccountStore() {
        this(loadResource(DEFAULT_VILLAGE_RESOURCE), GameData.getDefault(),
                () -> System.currentTimeMillis() / 1000L, null);
    }

    AccountStore(String villageJson) {
        this(villageJson, GameData.getDefault(),
                () -> System.currentTimeMillis() / 1000L, null);
    }

    private AccountStore(String villageJson, GameData gameData, LongSupplier clock, PlayerRepository repository) {
        this.villageTemplate = Objects.requireNonNull(villageJson, "villageJson");
        if (villageJson.trim().isEmpty()) {
            throw new IllegalArgumentException("villageJson must not be blank");
        }
        this.gameData = Objects.requireNonNull(gameData, "gameData");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.repository = repository;
        if (repository != null) {
            long max = 0;
            for (Long id : repository.existingUserIds()) {
                if (id != null && id > max) {
                    max = id;
                }
            }
            nextUserId.set(max + 1);
        }
    }

    /** Opens a persistent store rooted at {@code playersDir}. */
    public static AccountStore open(Path playersDir) {
        return open(playersDir, GameData.getDefault(), () -> System.currentTimeMillis() / 1000L);
    }

    static AccountStore open(Path playersDir, GameData gameData, LongSupplier clock) {
        String village = loadResource(DEFAULT_VILLAGE_RESOURCE);
        PlayerRepository repository = new PlayerRepository(playersDir, gameData, clock);
        return new AccountStore(village, gameData, clock, repository);
    }

    /** Persistent test-friendly constructor with custom starter village and clock. */
    static AccountStore openWithTemplate(Path playersDir, String villageJson, GameData gameData, LongSupplier clock) {
        PlayerRepository repository = new PlayerRepository(playersDir, gameData, clock);
        return new AccountStore(villageJson, gameData, clock, repository);
    }

    public String villageJson() {
        return villageTemplate;
    }

    public GameData gameData() {
        return gameData;
    }

    public boolean isPersistent() {
        return repository != null;
    }

    public Path playersDirectory() {
        return repository == null ? null : repository.directory();
    }

    /**
     * Resolves the account for a login request.
     *
     * <p>ID resolution follows {@code LoginMessage.CheckClient}: non-zero {@code UserID} wins,
     * otherwise {@code Seed} is used; if both are zero a new local ID is allocated. An existing
     * account (in memory or loaded from disk) keeps its generated token when the request has no
     * token and updates its region. A new account uses the supplied token or generates one in
     * the same spirit as C# {@code LoginMessage.GenerateUserToken}.</p>
     */
    public Account login(long requestedUserId, long seed, String requestedToken, String region) {
        return loginPlayer(requestedUserId, seed, requestedToken, region).account();
    }

    public synchronized PlayerState loginPlayer(long requestedUserId, long seed,
                                                String requestedToken, String region) {
        final long userId;
        if (requestedUserId != 0) {
            userId = requestedUserId;
        } else if (seed != 0) {
            userId = seed;
        } else {
            long candidate;
            do {
                candidate = nextUserId.getAndIncrement();
            } while (players.containsKey(candidate) || (repository != null && repository.fileFor(candidate).toFile().exists()));
            userId = candidate;
        }

        String normalizedRegion = normalizeRegion(region);
        String suppliedToken = normalizeToken(requestedToken);

        PlayerState state = players.get(userId);
        if (state == null) {
            state = loadOrCreate(userId, suppliedToken, normalizedRegion);
            players.put(userId, state);
        }
        state.updateSession(suppliedToken, normalizedRegion);
        return state;
    }

    private PlayerState loadOrCreate(long userId, String suppliedToken, String normalizedRegion) {
        if (repository != null) {
            try {
                Optional<PlayerState> loaded = repository.load(userId);
                if (loaded.isPresent()) {
                    LOG.info("Loaded player {} from {}", userId, repository.fileFor(userId).toAbsolutePath());
                    return loaded.get();
                }
            } catch (IOException e) {
                throw new IllegalStateException("Failed to load player " + userId, e);
            }
        }
        String token = suppliedToken != null ? suppliedToken : generateUserToken(userId);
        Account account = Account.starter(userId, token, normalizedRegion);
        return PlayerState.starter(account, villageTemplate, gameData, clock);
    }

    public Account find(long userId) {
        PlayerState state = players.get(userId);
        return state == null ? null : state.account();
    }

    public PlayerState findPlayer(long userId) {
        return players.get(userId);
    }

    /**
     * Returns an online player or loads the player from disk on demand (profile requests for
     * offline players). Returns {@code null} if the player does not exist.
     */
    public synchronized PlayerState findOrLoadPlayer(long userId) {
        PlayerState state = players.get(userId);
        if (state != null) {
            return state;
        }
        if (repository != null) {
            try {
                Optional<PlayerState> loaded = repository.load(userId);
                if (loaded.isPresent()) {
                    PlayerState value = loaded.get();
                    players.putIfAbsent(userId, value);
                    return value;
                }
            } catch (IOException e) {
                LOG.error("Failed to load player {} for profile request", userId, e);
            }
        }
        return null;
    }

    /**
     * Snapshot of every known account for leaderboards: in-memory players plus every
     * {@code players/*.json} file not loaded yet. Unreadable files are skipped so a corrupt
     * save cannot break the leaderboard packets.
     */
    public synchronized List<Account> allAccounts() {
        List<Account> result = new ArrayList<>();
        for (PlayerState state : players.values()) {
            if (state != null) {
                result.add(state.account());
            }
        }
        if (repository != null) {
            for (Long id : repository.existingUserIds()) {
                if (id == null || players.containsKey(id)) {
                    continue;
                }
                try {
                    Optional<PlayerState> loaded = repository.load(id);
                    if (loaded.isPresent()) {
                        PlayerState state = loaded.get();
                        PlayerState existing = players.putIfAbsent(id, state);
                        result.add((existing != null ? existing : state).account());
                    }
                } catch (IOException | RuntimeException e) {
                    LOG.warn("Skipping unreadable player {} for leaderboard: {}", id, e.getMessage());
                }
            }
        }
        return result;
    }

    /**
     * Returns other accounts whose Town Hall level is within one level of the attacker
     * ({@code [attackerTH - 1, attackerTH + 1]}, clamped to TH1..TH11). Includes players
     * currently in memory as well as players stored on disk.
     */
    public synchronized List<PlayerState> matchmakingCandidates(PlayerState attacker) {
        List<PlayerState> candidates = new ArrayList<>();
        if (attacker == null) {
            return candidates;
        }
        long attackerId = attacker.account().userId();
        int attackerTownHall = attacker.account().townHallLevel();
        for (PlayerState state : players.values()) {
            if (state.account().userId() == attackerId) {
                continue;
            }
            if (Math.abs(state.account().townHallLevel() - attackerTownHall) <= 1) {
                candidates.add(state);
            }
        }
        if (repository != null) {
            for (Long id : repository.existingUserIds()) {
                if (id == null || id == attackerId || players.containsKey(id)) {
                    continue;
                }
                try {
                    Optional<PlayerState> loaded = repository.load(id);
                    if (loaded.isPresent()) {
                        PlayerState state = loaded.get();
                        if (Math.abs(state.account().townHallLevel() - attackerTownHall) <= 1) {
                            players.putIfAbsent(id, state);
                            candidates.add(state);
                        }
                    }
                } catch (IOException e) {
                    LOG.warn("Skipping unreadable matchmaking candidate {}: {}", id, e.getMessage());
                }
            }
        }
        return candidates;
    }

    public Account put(Account account) {
        Objects.requireNonNull(account, "account");
        PlayerState existing = players.get(account.userId());
        if (existing != null) {
            existing.replaceAccount(account);
        } else {
            players.put(account.userId(), PlayerState.starter(account, villageTemplate, gameData, clock));
        }
        return account;
    }

    public int size() {
        return players.size();
    }

    /**
     * Removes a player from the in-memory cache and deletes {@code players/<userId>.json}.
     * The next login for this user id creates a fresh starter profile.
     */
    public synchronized boolean deletePlayer(long userId) {
        PlayerState removed = players.remove(userId);
        boolean deletedFile = false;
        if (repository != null) {
            try {
                deletedFile = repository.delete(userId);
            } catch (IOException e) {
                LOG.error("Failed to delete player file {}", repository.fileFor(userId).toAbsolutePath(), e);
            }
        }
        LOG.info("Deleted player {} (memory={}, file={})", userId, removed != null, deletedFile);
        return removed != null || deletedFile;
    }

    /** Persists one player immediately (atomic write) if the store has a repository. */
    public void savePlayerNow(PlayerState state) {
        if (repository == null || state == null) {
            return;
        }
        synchronized (state) {
            try {
                state.village().tick();
                repository.save(state);
                state.clearDirty();
            } catch (IOException | RuntimeException e) {
                LOG.error("Failed to save player {} to {}", state.account().userId(),
                        repository.fileFor(state.account().userId()).toAbsolutePath(), e);
            }
        }
    }

    /** Periodic save pass: writes only players with unsaved changes. */
    public void saveDirtyPlayers() {
        if (repository == null) {
            return;
        }
        for (PlayerState state : new ArrayList<>(players.values())) {
            if (state.dirty()) {
                savePlayerNow(state);
            }
        }
    }

    /** Shutdown save pass: writes every loaded player. */
    public void saveAllLoadedPlayers() {
        if (repository == null) {
            return;
        }
        List<PlayerState> snapshot = new ArrayList<>(players.values());
        for (PlayerState state : snapshot) {
            savePlayerNow(state);
        }
    }

    /** Returns the upper-case region prefix, e.g. {@code "ru-RU"} -> {@code "RU"}. */
    public static String normalizeRegion(String region) {
        if (region == null || region.trim().isEmpty()) {
            return Account.DEFAULT_REGION;
        }
        int dash = region.indexOf('-');
        String prefix = (dash >= 0 ? region.substring(0, dash) : region).trim();
        return prefix.isEmpty() ? Account.DEFAULT_REGION : prefix.toUpperCase(Locale.ROOT);
    }

    private static String normalizeToken(String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        return token;
    }

    private String generateUserToken(long userId) {
        byte[] random = new byte[16];
        secureRandom.nextBytes(random);
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha256.digest(Long.toString(userId).getBytes(StandardCharsets.UTF_8));
            String deterministic = hex(digest).substring(0, 20);
            String suffix = hex(random).substring(0, 20);
            return deterministic + suffix;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** Android API 31 has no {@code java.util.HexFormat}; matches its lower-case format. */
    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >>> 4) & 0xF, 16));
            out.append(Character.forDigit(b & 0xF, 16));
        }
        return out.toString();
    }

    private static String loadResource(String resourcePath) {
        try (InputStream in = AccountStore.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalStateException("Classpath resource not found: " + resourcePath);
            }
            return new String(com.ucs.server.util.IoCompat.readAllBytes(in), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read classpath resource: " + resourcePath, e);
        }
    }
}

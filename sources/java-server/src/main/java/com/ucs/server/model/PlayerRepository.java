package com.ucs.server.model;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Stores one JSON file per player in {@code <playersDir>/<userId>.json} containing both the
 * account profile and the village JSON. Writes go to a temporary file in the same directory,
 * are flushed to disk and then atomically moved over the target file.
 */
public final class PlayerRepository {

    public static final int FORMAT_VERSION = 1;

    private final Path directory;
    private final GameData gameData;
    private final LongSupplier clock;

    public PlayerRepository(Path directory, GameData gameData, LongSupplier clock) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.gameData = Objects.requireNonNull(gameData, "gameData");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Path directory() {
        return directory;
    }

    public Path fileFor(long userId) {
        return directory.resolve(Long.toString(userId) + ".json");
    }

    /** Deletes the persisted JSON file for {@code userId}; returns true if a file was removed. */
    public boolean delete(long userId) throws IOException {
        return Files.deleteIfExists(fileFor(userId));
    }

    public List<Long> existingUserIds() {
        List<Long> ids = new ArrayList<>();
        if (!Files.isDirectory(directory)) {
            return ids;
        }
        try (var stream = Files.list(directory)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                String name = path.getFileName().toString();
                if (name.endsWith(".json")) {
                    String base = name.substring(0, name.length() - ".json".length());
                    try {
                        ids.add(Long.parseLong(base));
                    } catch (NumberFormatException ignored) {
                        // Not a player file.
                    }
                }
            });
        } catch (IOException ignored) {
            // Directory scan is only an optimization for auto-generated IDs.
        }
        return ids;
    }

    public Optional<PlayerState> load(long userId) throws IOException {
        Path file = fileFor(userId);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        Map<String, Object> root;
        try {
            root = Json.parseObject(text);
        } catch (RuntimeException e) {
            throw new IOException("Invalid player JSON in " + file + ": " + e.getMessage(), e);
        }
        Map<String, Object> accountMap = Json.getObject(root, "account");
        Map<String, Object> villageMap = Json.getObject(root, "village");
        if (accountMap == null || villageMap == null) {
            throw new IOException("Player file " + file + " is missing account or village section");
        }

        long storedUserId = Json.getLong(accountMap, "userId", userId);
        if (storedUserId != userId) {
            throw new IOException("Player file " + file + " contains userId " + storedUserId
                    + " instead of " + userId);
        }
        int storedTutorialSteps = Json.getInt(accountMap, "tutorialSteps", Account.DEFAULT_TUTORIAL_STEPS);
        int villageTutorialSteps = readTutorialCount(villageMap);
        int tutorialSteps = Math.max(storedTutorialSteps, villageTutorialSteps);
        Account account = new Account(
                storedUserId,
                Json.getString(accountMap, "userToken", ""),
                Json.getString(accountMap, "name", Account.DEFAULT_NAME),
                Json.getString(accountMap, "region", Account.DEFAULT_REGION),
                Json.getInt(accountMap, "townHallLevel", Account.DEFAULT_TOWN_HALL_LEVEL),
                Json.getInt(accountMap, "avatarLevel", Account.DEFAULT_AVATAR_LEVEL),
                Json.getInt(accountMap, "experience", Account.DEFAULT_EXPERIENCE),
                Json.getInt(accountMap, "gems", Account.DEFAULT_GEMS),
                Json.getInt(accountMap, "gold", Account.DEFAULT_GOLD),
                Json.getInt(accountMap, "elixir", Account.DEFAULT_ELIXIR),
                Json.getInt(accountMap, "darkElixir", Account.DEFAULT_DARK_ELIXIR),
                Json.getInt(accountMap, "trophies", Account.DEFAULT_TROPHIES),
                tutorialSteps,
                Json.getBoolean(accountMap, "nameChosen", Account.DEFAULT_NAME_CHOSEN),
                Json.getBoolean(accountMap, "banned", Account.DEFAULT_BANNED),
                Json.getInt(accountMap, "leagueId", Account.DEFAULT_LEAGUE_ID),
                Json.getInt(accountMap, "attacksWon", Account.DEFAULT_ATTACKS_WON),
                Json.getInt(accountMap, "defensesWon", Account.DEFAULT_DEFENSES_WON),
                Json.getInt(accountMap, "attacksLost", Account.DEFAULT_ATTACKS_LOST),
                Json.getLong(accountMap, "clanId", Account.DEFAULT_CLAN_ID),
                Json.getInt(accountMap, "clanRole", Account.DEFAULT_CLAN_ROLE),
                Json.getString(accountMap, "clanName", Account.DEFAULT_CLAN_NAME),
                Json.getInt(accountMap, "clanBadgeId", Account.DEFAULT_CLAN_BADGE_ID),
                Json.getInt(accountMap, "clanLevel", Account.DEFAULT_CLAN_LEVEL),
                Json.getInt(accountMap, "clanDonated", Account.DEFAULT_CLAN_DONATED),
                Json.getInt(accountMap, "clanReceived", Account.DEFAULT_CLAN_RECEIVED),
                Json.getInt(accountMap, "warPreference", Account.DEFAULT_WAR_PREFERENCE));
        int nameChangesLeft = Json.getInt(accountMap, "nameChangesLeft", PlayerState.LOADED_NAME_CHANGES_LEFT);
        Map<String, Object> armyMap = Json.getObject(root, "army");
        Map<Integer, Integer> troops = readCountMap(armyMap == null ? null : Json.getArray(armyMap, "units"));
        Map<Integer, Integer> spells = readCountMap(armyMap == null ? null : Json.getArray(armyMap, "spells"));
        Map<Integer, Integer> unitUpgrades = readUpgradeMap(root == null ? null : root.get("unit_upgrades"));
        if (unitUpgrades.isEmpty() && armyMap != null) {
            unitUpgrades = readUpgradeMap(armyMap.get("unit_upgrades"));
        }
        Map<Integer, Integer> spellUpgrades = readUpgradeMap(root == null ? null : root.get("spell_upgrades"));
        if (spellUpgrades.isEmpty() && armyMap != null) {
            spellUpgrades = readUpgradeMap(armyMap.get("spell_upgrades"));
        }
        Map<Integer, Integer> heroUpgrades = readHeroMap(root == null ? null : root.get("hero_upgrades"));
        if (heroUpgrades.isEmpty() && root != null) {
            heroUpgrades = readHeroMap(root.get("hero_upgrade_levels"));
        }
        Map<Integer, Integer> heroStates = readHeroMap(root == null ? null : root.get("hero_states"));
        if (heroStates.isEmpty() && root != null) {
            heroStates = readHeroMap(root.get("hero_state"));
        }
        Map<Integer, Integer> heroHealth = readHeroMap(root == null ? null : root.get("hero_health"));
        Map<Integer, PlayerState.NpcProgress> npcProgress = readNpcProgress(Json.getObject(root, "npc"));
        Set<Integer> claimedAchievements = readClaimedAchievements(Json.getObject(root, "achievements"));
        Map<Integer, Integer> achievementProgress = readAchievementProgress(Json.getObject(root, "achievements"));
        int shieldTime = Json.getInt(accountMap, "shieldTime", 0);
        int shieldTimeValue = Json.getInt(accountMap, "shieldTimeValue", shieldTime);
        long shieldTimestamp = Json.getLong(accountMap, "shieldTimestamp", 0L);
        int protectionTime = Json.getInt(accountMap, "protectionTime", 0);
        int protectionTimeValue = Json.getInt(accountMap, "protectionTimeValue", protectionTime);
        long protectionTimestamp = Json.getLong(accountMap, "protectionTimestamp", 0L);
        PlayerState.ShieldState shieldState = new PlayerState.ShieldState(
                shieldTime, shieldTimeValue, shieldTimestamp,
                protectionTime, protectionTimeValue, protectionTimestamp);
        List<PlayerState.AllianceUnit> allianceUnits = readAllianceUnits(Json.getObject(root, "clan"));
        Set<Long> friends = readFriends(root);
        Map<String, Set<Long>> friendRequests = readFriendRequests(root);
        List<PlayerState.StreamEntry> streamEntries = readStreamEntries(root);
        long nowSeconds = clock.getAsLong();
        long lastTickSavedSeconds = readLastTickSeconds(root, accountMap, nowSeconds);
        PlayerState state = PlayerState.load(account, villageMap, gameData, clock, nameChangesLeft,
                troops, spells, npcProgress, claimedAchievements, shieldState, achievementProgress,
                allianceUnits, friends, friendRequests.get("incoming"),
                friendRequests.get("outgoing"), streamEntries, unitUpgrades, spellUpgrades,
                heroUpgrades, heroStates, heroHealth, lastTickSavedSeconds);
        state.restoreBookmarkedClans(readBookmarkIds(root));
        return Optional.of(state);
    }

    /** Reads C# {@code "bookmark":[{"id":...}]}; also tolerates bare id arrays. */
    private static Set<Long> readBookmarkIds(Map<String, Object> root) {
        Object token = root == null ? null : root.get("bookmark");
        if (token == null && root != null) {
            token = root.get("bookmarks");
        }
        List<Object> array = Json.asArray(token);
        Set<Long> result = new LinkedHashSet<>();
        if (array == null) {
            return result;
        }
        for (Object element : array) {
            Map<String, Object> map = Json.asObject(element);
            long id = map != null ? Json.getLong(map, "id", 0L) : Json.longValue(element, 0L);
            if (id > 0L) {
                result.add(id);
            }
        }
        return result;
    }

    private static List<Object> writeBookmarkIds(Set<Long> ids) {
        List<Object> result = new ArrayList<>();
        if (ids != null) {
            for (Long id : ids) {
                if (id != null && id > 0L) {
                    Map<String, Object> slot = new LinkedHashMap<>();
                    slot.put("id", id);
                    result.add(slot);
                }
            }
        }
        return result;
    }

    /**
     * Reads the Unix-seconds timestamp of the previous save. Accepts {@code lastTickSaved},
     * {@code lastLogin} and the C# key {@code last_tick_save} (number or ISO string). Missing,
     * malformed, millisecond-scaled, pre-2001 or future timestamps fall back to {@code nowSeconds}.
     */
    static long readLastTickSeconds(Map<String, Object> root, Map<String, Object> accountMap,
                                    long nowSeconds) {
        Object value = root == null ? null : root.get("lastTickSaved");
        if (value == null && root != null) {
            value = root.get("lastLogin");
        }
        if (value == null && root != null) {
            value = root.get("last_tick_save");
        }
        if (value == null && accountMap != null) {
            value = accountMap.get("lastLogin");
        }
        if (value == null && accountMap != null) {
            value = accountMap.get("lastTickSaved");
        }
        Long parsed = parseTimestampSeconds(value);
        if (parsed == null) {
            return nowSeconds;
        }
        long seconds = parsed;
        if (seconds > 10_000_000_000L) {
            seconds /= 1000L; // tolerate millisecond timestamps
        }
        if (seconds < 1_000_000_000L || seconds > nowSeconds) {
            return nowSeconds;
        }
        return seconds;
    }

    private static Long parseTimestampSeconds(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (!(value instanceof String string) || string.trim().isEmpty()) {
            return null;
        }
        String trimmed = string.trim();
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ignored) {
            // try ISO-8601 below
        }
        try {
            return Instant.parse(trimmed).getEpochSecond();
        } catch (DateTimeException ignored) {
            // try offset date-time below
        }
        try {
            return OffsetDateTime.parse(trimmed).toInstant().getEpochSecond();
        } catch (DateTimeException ignored) {
            // try legacy offset-less date-time as UTC below
        }
        try {
            return LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).getEpochSecond();
        } catch (DateTimeException ignored) {
            return null;
        }
    }

    private static Set<Long> readFriends(Map<String, Object> root) {
        Object token = root == null ? null : root.get("friends");
        List<Object> array = Json.asArray(token);
        if (array == null) {
            Map<String, Object> map = Json.asObject(token);
            if (map != null) {
                array = Json.getArray(map, "friends");
                if (array == null) {
                    array = Json.getArray(map, "accepted");
                }
            }
        }
        return readIdSet(array);
    }

    private static Map<String, Set<Long>> readFriendRequests(Map<String, Object> root) {
        Set<Long> incoming = new LinkedHashSet<>();
        Set<Long> outgoing = new LinkedHashSet<>();
        Map<String, Object> requests = Json.getObject(root, "friendRequests");
        if (requests == null) {
            requests = Json.getObject(root, "requests");
        }
        if (requests != null) {
            List<Object> in = Json.getArray(requests, "incoming");
            if (in == null) {
                in = Json.getArray(requests, "received");
            }
            List<Object> out = Json.getArray(requests, "outgoing");
            if (out == null) {
                out = Json.getArray(requests, "sent");
            }
            incoming = readIdSet(in);
            outgoing = readIdSet(out);
        }
        Map<String, Set<Long>> result = new LinkedHashMap<>();
        result.put("incoming", incoming);
        result.put("outgoing", outgoing);
        return result;
    }

    private static Set<Long> readIdSet(List<Object> array) {
        Set<Long> result = new LinkedHashSet<>();
        if (array == null) {
            return result;
        }
        for (Object element : array) {
            long id = Json.longValue(element, 0L);
            if (id > 0L) {
                result.add(id);
            }
        }
        return result;
    }

    private static List<PlayerState.StreamEntry> readStreamEntries(Map<String, Object> root) {
        List<Object> array = null;
        Map<String, Object> stream = Json.getObject(root, "stream");
        if (stream != null) {
            array = Json.getArray(stream, "entries");
            if (array == null) {
                array = Json.getArray(stream, "messages");
            }
        }
        if (array == null) {
            array = Json.getArray(root, "messages");
        }
        if (array == null) {
            array = Json.getArray(root, "avatarStream");
        }
        List<PlayerState.StreamEntry> result = new ArrayList<>();
        if (array == null) {
            return result;
        }
        for (Object element : array) {
            Map<String, Object> map = Json.asObject(element);
            if (map == null) {
                continue;
            }
            long timestamp = Json.getLong(map, "timestampSeconds",
                    Json.getLong(map, "timestamp", Json.getLong(map, "creationTime", 0L)));
            PlayerState.StreamEntry entry = new PlayerState.StreamEntry(
                    Json.getInt(map, "type", 0),
                    Json.getLong(map, "id", 0L),
                    Json.getLong(map, "senderId", 0L),
                    Json.getString(map, "senderName", ""),
                    Json.getInt(map, "senderLevel", 1),
                    Json.getInt(map, "senderLeagueId", 0),
                    timestamp,
                    Json.getInt(map, "isNew", 0),
                    Json.getString(map, "resultJson", ""),
                    Json.getLong(map, "allianceId", 0L),
                    Json.getString(map, "allianceName", ""),
                    Json.getInt(map, "allianceBadgeId", 0),
                    Json.getInt(map, "allianceLevel", 0),
                    Json.getLong(map, "senderUserId", Json.getLong(map, "senderId", 0L)),
                    Json.getString(map, "message", ""));
            result.add(entry);
        }
        return result;
    }

    private static List<Object> writeIdList(Set<Long> ids) {
        return new ArrayList<>(ids == null ? com.ucs.server.util.Compat.listOf() : ids);
    }

    private static List<Object> writeStreamEntries(List<PlayerState.StreamEntry> entries) {
        List<Object> result = new ArrayList<>();
        if (entries == null) {
            return result;
        }
        for (PlayerState.StreamEntry entry : entries) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("type", entry.type());
            map.put("id", entry.id());
            map.put("senderId", entry.senderId());
            map.put("senderName", entry.senderName());
            map.put("senderLevel", entry.senderLevel());
            map.put("senderLeagueId", entry.senderLeagueId());
            map.put("timestampSeconds", entry.timestampSeconds());
            map.put("isNew", entry.isNew());
            map.put("resultJson", entry.resultJson());
            map.put("allianceId", entry.allianceId());
            map.put("allianceName", entry.allianceName());
            map.put("allianceBadgeId", entry.allianceBadgeId());
            map.put("allianceLevel", entry.allianceLevel());
            map.put("senderUserId", entry.senderUserId());
            map.put("message", entry.message());
            result.add(map);
        }
        return result;
    }

    private static List<PlayerState.AllianceUnit> readAllianceUnits(Map<String, Object> clanMap) {
        List<PlayerState.AllianceUnit> result = new ArrayList<>();
        if (clanMap == null) {
            return result;
        }
        List<Object> units = Json.getArray(clanMap, "units");
        if (units == null) {
            return result;
        }
        for (Object element : units) {
            Map<String, Object> map = Json.asObject(element);
            if (map == null) {
                continue;
            }
            int troopId = Json.getInt(map, "troopId", 0);
            int count = Json.getInt(map, "count", 0);
            if (troopId > 0 && count > 0) {
                result.add(new PlayerState.AllianceUnit(
                        Json.getLong(map, "donorId", 0L),
                        troopId, count, Json.getInt(map, "level", 0)));
            }
        }
        return result;
    }

    private static List<Object> writeAllianceUnits(List<PlayerState.AllianceUnit> units) {
        List<Object> result = new ArrayList<>();
        for (PlayerState.AllianceUnit unit : units) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("donorId", unit.donorId());
            map.put("troopId", unit.troopId());
            map.put("count", unit.count());
            map.put("level", unit.level());
            result.add(map);
        }
        return result;
    }

    private static Map<Integer, Integer> readAchievementProgress(Map<String, Object> achievementsMap) {
        Map<Integer, Integer> result = new LinkedHashMap<>();
        if (achievementsMap == null) {
            return result;
        }
        Map<String, Object> progress = Json.getObject(achievementsMap, "progress");
        if (progress == null) {
            return result;
        }
        for (Map.Entry<String, Object> entry : progress.entrySet()) {
            try {
                int id = Integer.parseInt(entry.getKey());
                int value = Json.intValue(entry.getValue(), 0);
                if (id >= 0 && value > 0) {
                    result.put(id, value);
                }
            } catch (NumberFormatException ignored) {
                // Skip non-numeric keys.
            }
        }
        return result;
    }

    private static int readTutorialCount(Map<String, Object> villageMap) {
        if (villageMap == null) {
            return 0;
        }
        List<Object> tutorials = Json.getArray(villageMap, "tutorials");
        if (tutorials == null) {
            return 0;
        }
        int count = 0;
        for (Object element : tutorials) {
            int id = Json.intValue(element, -1);
            if (id >= Account.TUTORIAL_STEP_FIRST_GLOBAL_ID) {
                count++;
            }
        }
        return count;
    }

    private static Set<Integer> readClaimedAchievements(Map<String, Object> achievementsMap) {
        Set<Integer> result = new LinkedHashSet<>();
        if (achievementsMap == null) {
            return result;
        }
        List<Object> claimed = Json.getArray(achievementsMap, "claimed");
        if (claimed == null) {
            return result;
        }
        for (Object element : claimed) {
            int id = Json.intValue(element, -1);
            if (id >= 0) {
                result.add(id);
            }
        }
        return result;
    }

    private static Map<Integer, PlayerState.NpcProgress> readNpcProgress(Map<String, Object> npcMap) {
        Map<Integer, PlayerState.NpcProgress> result = new LinkedHashMap<>();
        if (npcMap == null) {
            return result;
        }
        List<Object> levels = Json.getArray(npcMap, "levels");
        if (levels == null) {
            return result;
        }
        for (Object element : levels) {
            Map<String, Object> map = Json.asObject(element);
            if (map == null) {
                continue;
            }
            int index = Json.getInt(map, "index", -1);
            if (index < 0) {
                continue;
            }
            int stars = Json.getInt(map, "stars", 0);
            int gold = Json.getInt(map, "gold", 0);
            int elixir = Json.getInt(map, "elixir", 0);
            if (stars > 0 || gold > 0 || elixir > 0) {
                result.put(index, new PlayerState.NpcProgress(stars, gold, elixir));
            }
        }
        return result;
    }

    private static List<Object> writeNpcProgress(Map<Integer, PlayerState.NpcProgress> progress) {
        List<Object> result = new ArrayList<>();
        for (Map.Entry<Integer, PlayerState.NpcProgress> entry : progress.entrySet()) {
            PlayerState.NpcProgress value = entry.getValue();
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("index", entry.getKey());
            map.put("stars", value.stars());
            map.put("gold", value.lootedGold());
            map.put("elixir", value.lootedElixir());
            result.add(map);
        }
        return result;
    }

    private static Map<String, Object> writeUpgradeMap(Map<Integer, Integer> levels) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (levels == null) {
            return map;
        }
        for (Map.Entry<Integer, Integer> entry : levels.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                map.put(Integer.toString(entry.getKey()), entry.getValue());
            }
        }
        return map;
    }

    private static Map<String, Object> writeHeroMap(Map<Integer, Integer> values) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (values == null) {
            return map;
        }
        for (Map.Entry<Integer, Integer> entry : values.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null
                    && com.ucs.server.data.GameData.isHeroGlobalId(entry.getKey())) {
                map.put(Integer.toString(entry.getKey()), Math.max(0, entry.getValue()));
            }
        }
        return map;
    }

    /** Reads hero maps (object {@code {"28000000":1}} or DataSlot-like array). Keeps zero values. */
    private static Map<Integer, Integer> readHeroMap(Object token) {
        Map<Integer, Integer> result = new LinkedHashMap<>();
        if (token == null) {
            return result;
        }
        Map<String, Object> map = Json.asObject(token);
        if (map != null) {
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                try {
                    int id = Integer.parseInt(entry.getKey());
                    int value = Json.intValue(entry.getValue(), 0);
                    if (com.ucs.server.data.GameData.isHeroGlobalId(id) && value >= 0) {
                        result.put(id, value);
                    }
                } catch (NumberFormatException ignored) {
                    // Skip non-numeric keys.
                }
            }
            return result;
        }
        List<Object> array = Json.asArray(token);
        if (array != null) {
            for (Object element : array) {
                Map<String, Object> slot = Json.asObject(element);
                if (slot == null) {
                    continue;
                }
                int id = Json.getInt(slot, "global_id", Json.getInt(slot, "id", -1));
                int value = Json.getInt(slot, "value", Json.getInt(slot, "lvl",
                        Json.getInt(slot, "level", 0)));
                if (com.ucs.server.data.GameData.isHeroGlobalId(id) && value >= 0) {
                    result.put(id, value);
                }
            }
        }
        return result;
    }

    /**
     * Reads upgrade levels from either a JSON object ({@code "4000000":1}) or an array of
     * objects ({@code {"id":4000000,"level":1}} / {@code "lvl"} / {@code "cnt"}).
     */
    private static Map<Integer, Integer> readUpgradeMap(Object token) {
        Map<Integer, Integer> result = new LinkedHashMap<>();
        if (token == null) {
            return result;
        }
        Map<String, Object> map = Json.asObject(token);
        if (map != null) {
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                try {
                    int id = Integer.parseInt(entry.getKey());
                    int level = Json.intValue(entry.getValue(), 0);
                    if (id > 0 && level > 0) {
                        result.put(id, level);
                    }
                } catch (NumberFormatException ignored) {
                    // Skip non-numeric keys.
                }
            }
            return result;
        }
        List<Object> array = Json.asArray(token);
        if (array != null) {
            for (Object element : array) {
                Map<String, Object> slot = Json.asObject(element);
                if (slot == null) {
                    continue;
                }
                int id = Json.getInt(slot, "id", -1);
                int level = Json.getInt(slot, "level",
                        Json.getInt(slot, "lvl", Json.getInt(slot, "cnt",
                                Json.getInt(slot, "value", 0))));
                if (id > 0 && level > 0) {
                    result.put(id, level);
                }
            }
        }
        return result;
    }

    private static Map<Integer, Integer> readCountMap(List<Object> array) {
        Map<Integer, Integer> result = new LinkedHashMap<>();
        if (array == null) {
            return result;
        }
        for (Object element : array) {
            Map<String, Object> map = Json.asObject(element);
            if (map == null) {
                continue;
            }
            int id = Json.getInt(map, "id", -1);
            int count = Json.getInt(map, "cnt", 0);
            if (id >= 0 && count > 0) {
                result.put(id, count);
            }
        }
        return result;
    }

    private static List<Object> writeCountMap(Map<Integer, Integer> counts) {
        List<Object> result = new ArrayList<>();
        for (Map.Entry<Integer, Integer> entry : counts.entrySet()) {
            Map<String, Object> slot = new LinkedHashMap<>();
            slot.put("id", entry.getKey());
            slot.put("cnt", entry.getValue());
            result.add(slot);
        }
        return result;
    }

    public void save(PlayerState player) throws IOException {
        Objects.requireNonNull(player, "player");
        Account account;
        int nameChangesLeft;
        String villageJson;
        long lastTickSavedSeconds;
        Map<Integer, Integer> troops;
        Map<Integer, Integer> spells;
        Map<Integer, Integer> unitUpgrades;
        Map<Integer, Integer> spellUpgrades;
        Map<Integer, Integer> heroUpgrades;
        Map<Integer, Integer> heroStates;
        Map<Integer, Integer> heroHealth;
        Map<Integer, PlayerState.NpcProgress> npcProgress;
        Set<Integer> claimedAchievements;
        Map<Integer, Integer> achievementProgress;
        List<PlayerState.AllianceUnit> allianceUnits;
        PlayerState.ShieldState shieldState;
        Set<Long> bookmarkedClans;
        Set<Long> friends;
        Set<Long> incomingFriendRequests;
        Set<Long> outgoingFriendRequests;
        List<PlayerState.StreamEntry> streamEntries;
        synchronized (player) {
            account = player.account();
            nameChangesLeft = player.nameChangesLeft();
            player.syncAchievements(gameData);
            villageJson = player.village().toJson();
            // Serialized relative timers (const_t, unit_prod.t, hero_upg.t, clear_t, ...) are
            // anchored to lastTickSaved; persist the same Unix-seconds timestamp so loading can
            // anchor them to the save time and advance them by the offline elapsed seconds.
            lastTickSavedSeconds = player.village().lastTickSaved();
            troops = player.units();
            spells = player.spells();
            unitUpgrades = player.unitUpgrades();
            spellUpgrades = player.spellUpgrades();
            heroUpgrades = player.heroUpgrades();
            heroStates = player.heroStates();
            heroHealth = player.heroHealth();
            npcProgress = player.npcProgressMap();
            claimedAchievements = player.claimedAchievements();
            achievementProgress = player.achievementProgressMap();
            allianceUnits = player.allianceUnits();
            bookmarkedClans = player.bookmarkedClans();
            friends = player.friends();
            incomingFriendRequests = player.incomingFriendRequests();
            outgoingFriendRequests = player.outgoingFriendRequests();
            streamEntries = player.streamEntries();
            player.refreshShieldTimes(clock.getAsLong());
            shieldState = player.shieldState();
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", FORMAT_VERSION);
        root.put("lastLogin", lastTickSavedSeconds);
        root.put("lastTickSaved", lastTickSavedSeconds);

        Map<String, Object> accountMap = new LinkedHashMap<>();
        accountMap.put("userId", account.userId());
        accountMap.put("userToken", account.userToken());
        accountMap.put("name", account.name());
        accountMap.put("region", account.region());
        accountMap.put("townHallLevel", account.townHallLevel());
        accountMap.put("avatarLevel", account.avatarLevel());
        accountMap.put("experience", account.experience());
        accountMap.put("gems", account.gems());
        accountMap.put("gold", account.gold());
        accountMap.put("elixir", account.elixir());
        accountMap.put("darkElixir", account.darkElixir());
        accountMap.put("trophies", account.trophies());
        accountMap.put("tutorialSteps", account.tutorialSteps());
        accountMap.put("nameChosen", account.nameChosen());
        accountMap.put("banned", account.banned());
        accountMap.put("leagueId", account.leagueId());
        accountMap.put("attacksWon", account.attacksWon());
        accountMap.put("defensesWon", account.defensesWon());
        accountMap.put("attacksLost", account.attacksLost());
        accountMap.put("clanId", account.clanId());
        accountMap.put("clanRole", account.clanRole());
        accountMap.put("clanName", account.clanName());
        accountMap.put("clanBadgeId", account.clanBadgeId());
        accountMap.put("clanLevel", account.clanLevel());
        accountMap.put("clanDonated", account.clanDonated());
        accountMap.put("clanReceived", account.clanReceived());
        accountMap.put("warPreference", account.warPreference());
        accountMap.put("nameChangesLeft", nameChangesLeft);
        accountMap.put("shieldTime", shieldState.shieldTime());
        accountMap.put("shieldTimeValue", shieldState.shieldTimeValue());
        accountMap.put("shieldTimestamp", shieldState.shieldTimestamp());
        accountMap.put("protectionTime", shieldState.protectionTime());
        accountMap.put("protectionTimeValue", shieldState.protectionTimeValue());
        accountMap.put("protectionTimestamp", shieldState.protectionTimestamp());
        root.put("account", accountMap);
        root.put("village", Json.parseObject(villageJson));

        Map<String, Object> armyMap = new LinkedHashMap<>();
        armyMap.put("units", writeCountMap(troops));
        armyMap.put("spells", writeCountMap(spells));
        root.put("army", armyMap);
        root.put("unit_upgrades", writeUpgradeMap(unitUpgrades));
        root.put("spell_upgrades", writeUpgradeMap(spellUpgrades));
        root.put("hero_upgrades", writeHeroMap(heroUpgrades));
        root.put("hero_states", writeHeroMap(heroStates));
        root.put("hero_health", writeHeroMap(heroHealth));

        Map<String, Object> clanSection = new LinkedHashMap<>();
        clanSection.put("units", writeAllianceUnits(allianceUnits));
        root.put("clan", clanSection);

        root.put("bookmark", writeBookmarkIds(bookmarkedClans));
        root.put("friends", writeIdList(friends));
        Map<String, Object> friendRequestsMap = new LinkedHashMap<>();
        friendRequestsMap.put("incoming", writeIdList(incomingFriendRequests));
        friendRequestsMap.put("outgoing", writeIdList(outgoingFriendRequests));
        root.put("friendRequests", friendRequestsMap);

        List<Object> streamArray = writeStreamEntries(streamEntries);
        Map<String, Object> streamSection = new LinkedHashMap<>();
        streamSection.put("entries", streamArray);
        root.put("stream", streamSection);
        root.put("messages", streamArray);

        Map<String, Object> npcMap = new LinkedHashMap<>();
        npcMap.put("levels", writeNpcProgress(npcProgress));
        root.put("npc", npcMap);

        Map<String, Object> achievementsMap = new LinkedHashMap<>();
        achievementsMap.put("claimed", new ArrayList<Object>(claimedAchievements));
        Map<String, Object> progressMap = new LinkedHashMap<>();
        for (Map.Entry<Integer, Integer> entry : achievementProgress.entrySet()) {
            progressMap.put(Integer.toString(entry.getKey()), entry.getValue());
        }
        achievementsMap.put("progress", progressMap);
        root.put("achievements", achievementsMap);

        byte[] bytes = Json.stringify(root).getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(directory);
        Path target = fileFor(account.userId());
        Path temp = Files.createTempFile(directory, account.userId() + "-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | UnsupportedOperationException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}

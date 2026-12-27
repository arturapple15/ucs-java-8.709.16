package com.ucs.server.testsupport;

import com.ucs.server.model.Account;
import com.ucs.server.packets.ClientAvatarEncoder;
import com.ucs.server.packets.ClientHome;
import com.ucs.server.packets.LoginFailedMessage;
import com.ucs.server.packets.LoginOkMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.protocol.ByteReader;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test-side parsers for the server response payloads. They duplicate the expected wire layout
 * independently of the production encoders, so a missing/reordered field fails the test.
 */
public final class PacketTestSupport {

    private PacketTestSupport() {
    }

    public record Slot(int id, int value) {
    }

    public record LoginOkInfo(long userId, String userToken, String region, int major, int build, int content) {
    }

    public record LoginFailedInfo(int errorCode, String updateUrl, String reason, int remainingTime) {
    }

    public record AvatarInfo(
            long userId,
            long currentHomeId,
            int townHallLevel,
            String name,
            int avatarLevel,
            int gems,
            int gold,
            int elixir,
            int darkElixir,
            List<Slot> resourceCaps,
            List<Slot> resources,
            List<Slot> units,
            List<Slot> spells,
            int tutorialSteps,
            int npcCount,
            List<Slot> npcLootedGold,
            List<Slot> npcLootedElixir) {
    }

    public record OwnHomeInfo(
            long unixTime,
            long homeId,
            int shieldTime,
            int protectionTime,
            int timeout,
            String villageJson,
            String eventsJson,
            AvatarInfo avatar,
            int warMode,
            long[] trailingLongs) {
    }

    public record ClientHomeInfo(
            long homeId,
            int shieldTime,
            int protectionTime,
            int timeout,
            String villageJson,
            String eventsJson) {
    }

    public record NpcDataInfo(
            long unixTime,
            ClientHomeInfo home,
            AvatarInfo avatar,
            int levelId) {
    }

    public record EnemyHomeInfo(
            int delaySeconds,
            int secondField,
            long ownerLastTick,
            ClientHomeInfo home,
            AvatarInfo owner,
            AvatarInfo visitor,
            int mode,
            int trailingInt,
            int trailingByte) {
    }

    public static LoginOkInfo parseLoginOkBody(byte[] body, long expectedUserId, String expectedToken,
                                               String expectedRegion, int expectedMajor, int expectedBuild,
                                               int expectedContent) {
        ByteReader reader = new ByteReader(body);

        assertEquals(expectedUserId, reader.readLong());
        assertEquals(expectedUserId, reader.readLong());
        assertEquals(expectedToken, reader.readString());
        assertNull(reader.readString());
        assertNull(reader.readString());

        assertEquals(expectedMajor, reader.readInt());
        assertEquals(expectedBuild, reader.readInt());
        assertEquals(expectedContent, reader.readInt());
        assertEquals("prod", reader.readString());
        assertEquals(3, reader.readInt());
        assertEquals(490, reader.readInt());
        assertEquals(0, reader.readInt());
        assertEquals(LoginOkMessage.FACEBOOK_APPLICATION_ID, reader.readString());
        assertEquals(LoginOkMessage.CLIENT_TIMESTAMP_1, reader.readString());
        assertEquals(LoginOkMessage.CLIENT_TIMESTAMP_2, reader.readString());
        assertEquals(0, reader.readInt());
        assertNull(reader.readString());
        assertEquals(expectedRegion, reader.readString());
        assertNull(reader.readString());
        assertEquals(1, reader.readInt());

        assertTrue(reader.endOfStream(), "LoginOk body has unconsumed bytes");
        return new LoginOkInfo(expectedUserId, expectedToken, expectedRegion, expectedMajor, expectedBuild, expectedContent);
    }

    public static LoginFailedInfo parseLoginFailedBody(byte[] body) {
        ByteReader reader = new ByteReader(body);

        int errorCode = reader.readInt();
        assertNull(reader.readString(), "ResourceFingerprintData");
        assertNull(reader.readString(), "RedirectDomain");
        assertNull(reader.readString(), "ContentUrl");
        String updateUrl = reader.readString();
        String reason = reader.readString();
        int remainingTime = reader.readInt();
        assertEquals(-1, reader.readInt());
        assertEquals(0, reader.readByte());
        for (int i = 0; i < 4; i++) {
            assertEquals(-1, reader.readInt());
        }

        assertTrue(reader.endOfStream(), "LoginFailed body has unconsumed bytes");
        return new LoginFailedInfo(errorCode, updateUrl, reason, remainingTime);
    }

    public static OwnHomeInfo parseOwnHomeData(byte[] payload, Account account) {
        return parseOwnHomeData(payload, account, List.of(), List.of());
    }

    public static OwnHomeInfo parseOwnHomeData(byte[] payload, Account account,
                                               List<Slot> expectedUnits, List<Slot> expectedSpells) {
        return parseOwnHomeData(payload, account, expectedUnits, expectedSpells, Map.of());
    }

    public static OwnHomeInfo parseOwnHomeData(byte[] payload, Account account,
                                               List<Slot> expectedUnits, List<Slot> expectedSpells,
                                               Map<Integer, Integer> expectedNpcStars) {
        return parseOwnHomeData(payload, account, expectedUnits, expectedSpells, expectedNpcStars,
                Map.of(), Map.of());
    }

    public static OwnHomeInfo parseOwnHomeData(byte[] payload, Account account,
                                               List<Slot> expectedUnits, List<Slot> expectedSpells,
                                               Map<Integer, Integer> expectedNpcStars,
                                               Map<Integer, Integer> expectedNpcLootedGold,
                                               Map<Integer, Integer> expectedNpcLootedElixir) {
        return parseOwnHomeData(payload, account, expectedUnits, expectedSpells, expectedNpcStars,
                expectedNpcLootedGold, expectedNpcLootedElixir, List.of(), Map.of());
    }

    public static OwnHomeInfo parseOwnHomeData(byte[] payload, Account account,
                                               List<Slot> expectedUnits, List<Slot> expectedSpells,
                                               Map<Integer, Integer> expectedNpcStars,
                                               Map<Integer, Integer> expectedNpcLootedGold,
                                               Map<Integer, Integer> expectedNpcLootedElixir,
                                               List<Integer> expectedAchievements,
                                               Map<Integer, Integer> expectedAchievementProgress) {
        ByteReader reader = new ByteReader(payload);

        assertEquals(0, reader.readInt());
        assertEquals(-1, reader.readInt());
        long unixTime = Integer.toUnsignedLong(reader.readInt());

        ClientHomeInfo clientHome = readClientHome(reader);
        long homeId = clientHome.homeId();
        assertEquals(account.userId(), homeId);
        int shieldTime = clientHome.shieldTime();
        assertEquals(OwnHomeDataMessage.DEFAULT_SHIELD_TIME, shieldTime);
        int protectionTime = clientHome.protectionTime();
        assertEquals(OwnHomeDataMessage.DEFAULT_PROTECTION_TIME, protectionTime);
        int timeout = clientHome.timeout();
        assertTrue(timeout <= OwnHomeDataMessage.DEFAULT_TIME_OUT
                        && timeout >= OwnHomeDataMessage.DEFAULT_TIME_OUT - 5,
                "OwnHomeData TimeOut is 7200 - (now - loginTimestamp): " + timeout);

        String villageJson = clientHome.villageJson();
        String eventsJson = clientHome.eventsJson();
        assertEquals(ClientHome.EMPTY_EVENTS_JSON, eventsJson);

        AvatarInfo avatar = parseAvatar(reader, account, expectedUnits, expectedSpells,
                expectedNpcStars, expectedAchievements, expectedNpcLootedGold, expectedNpcLootedElixir,
                expectedAchievementProgress);

        int warMode = reader.readInt();
        assertEquals(0, warMode);
        assertEquals(0, reader.readInt());
        long[] trailing = {reader.readLong(), reader.readLong(), reader.readLong()};
        assertArrayEquals(new long[]{0L, 0L, 0L}, trailing);

        assertTrue(reader.endOfStream(), "OwnHomeData payload has unconsumed bytes");
        return new OwnHomeInfo(unixTime, homeId, shieldTime, protectionTime, timeout,
                villageJson, eventsJson, avatar, warMode, trailing);
    }

    public static AvatarInfo parseAvatar(ByteReader reader, Account account) {
        return parseAvatar(reader, account, List.of(), List.of());
    }

    public static AvatarInfo parseAvatar(ByteReader reader, Account account,
                                        List<Slot> expectedUnits, List<Slot> expectedSpells) {
        return parseAvatar(reader, account, expectedUnits, expectedSpells, Map.of(), List.of());
    }

    public static AvatarInfo parseAvatar(ByteReader reader, Account account,
                                        List<Slot> expectedUnits, List<Slot> expectedSpells,
                                        Map<Integer, Integer> expectedNpcStars) {
        return parseAvatar(reader, account, expectedUnits, expectedSpells, expectedNpcStars, List.of());
    }

    public static AvatarInfo parseAvatar(ByteReader reader, Account account,
                                        List<Slot> expectedUnits, List<Slot> expectedSpells,
                                        Map<Integer, Integer> expectedNpcStars,
                                        List<Integer> expectedAchievements) {
        return parseAvatar(reader, account, expectedUnits, expectedSpells, expectedNpcStars,
                expectedAchievements, Map.of(), Map.of());
    }

    public static AvatarInfo parseAvatar(ByteReader reader, Account account,
                                        List<Slot> expectedUnits, List<Slot> expectedSpells,
                                        Map<Integer, Integer> expectedNpcStars,
                                        List<Integer> expectedAchievements,
                                        Map<Integer, Integer> expectedNpcLootedGold,
                                        Map<Integer, Integer> expectedNpcLootedElixir) {
        return parseAvatar(reader, account, expectedUnits, expectedSpells, expectedNpcStars,
                expectedAchievements, expectedNpcLootedGold, expectedNpcLootedElixir, Map.of());
    }

    public static AvatarInfo parseAvatar(ByteReader reader, Account account,
                                        List<Slot> expectedUnits, List<Slot> expectedSpells,
                                        Map<Integer, Integer> expectedNpcStars,
                                        List<Integer> expectedAchievements,
                                        Map<Integer, Integer> expectedNpcLootedGold,
                                        Map<Integer, Integer> expectedNpcLootedElixir,
                                        Map<Integer, Integer> expectedAchievementProgress) {
        return parseAvatar(reader, account, expectedUnits, expectedSpells, expectedNpcStars,
                expectedAchievements, expectedNpcLootedGold, expectedNpcLootedElixir,
                expectedAchievementProgress, Map.of(), Map.of());
    }

    public static AvatarInfo parseAvatar(ByteReader reader, Account account,
                                        List<Slot> expectedUnits, List<Slot> expectedSpells,
                                        Map<Integer, Integer> expectedNpcStars,
                                        List<Integer> expectedAchievements,
                                        Map<Integer, Integer> expectedNpcLootedGold,
                                        Map<Integer, Integer> expectedNpcLootedElixir,
                                        Map<Integer, Integer> expectedAchievementProgress,
                                        Map<Integer, Integer> expectedUnitUpgrades,
                                        Map<Integer, Integer> expectedSpellUpgrades) {
        assertEquals(account.userId(), reader.readLong());
        assertEquals(account.userId(), reader.readLong()); // CurrentHomeId

        int allianceFlag = reader.readByte();
        if (account.clanId() > 0) {
            assertEquals(1, allianceFlag, "AllianceId > 0 writes the alliance-present flag");
            assertEquals(account.clanId(), reader.readLong(), "alliance id");
            assertEquals(account.clanName(), reader.readString(), "alliance name");
            assertEquals(account.clanBadgeId(), reader.readInt(), "alliance badge");
            assertEquals(account.clanRole(), reader.readInt(), "alliance role");
            assertEquals(account.clanLevel(), reader.readInt(), "alliance level");
        } else {
            assertEquals(0, allianceFlag, "AllianceId == 0 writes a single zero flag");
        }
        boolean inClan = account.clanId() > 0;
        if (inClan) {
            assertEquals(0, reader.readByte(), "trailing alliance flag byte after alliance block");
        }
        for (int i = 0; i < 11; i++) {
            assertEquals(0, reader.readInt(), "league-22 fallback int #" + i);
        }

        assertEquals(account.leagueId(), reader.readInt(), "m_vLeagueId");
        int castleLevel = reader.readInt();
        int castleTotal = reader.readInt();
        assertTrue(castleLevel >= 0, "Alliance Castle level");
        assertTrue(castleTotal >= 0, "Alliance Castle total capacity");
        assertTrue(reader.readInt() >= 0, "Alliance Castle used capacity");
        assertEquals(0, reader.readInt());
        assertEquals(-1, reader.readInt());
        assertEquals(account.townHallLevel(), reader.readInt());
        assertEquals(account.name(), reader.readString());
        assertNull(reader.readString(), "FacebookId");
        assertEquals(account.avatarLevel(), reader.readInt());
        assertEquals(account.experience(), reader.readInt());
        assertEquals(account.gems(), reader.readInt());
        assertEquals(account.gems(), reader.readInt());
        assertEquals(1200, reader.readInt());
        assertEquals(60, reader.readInt());
        assertEquals(account.trophies(), reader.readInt());
        assertEquals(account.attacksWon(), reader.readInt()); // attacks won
        assertEquals(inClan ? account.clanDonated() : 0, reader.readInt()); // donated
        assertEquals(0, reader.readInt(), "C# writes literal 0 here (not attacksLost)");
        assertEquals(inClan ? account.clanReceived() : 0, reader.readInt()); // received

        assertEquals(0, reader.readInt()); // alliance gold
        assertEquals(0, reader.readInt()); // alliance elixir
        assertEquals(0, reader.readInt()); // alliance dark elixir
        assertEquals(0, reader.readInt());
        assertEquals(1, reader.readByte());
        assertEquals(946720861000L, reader.readLong());
        assertEquals(account.nameChosen() ? 1 : 0, reader.readByte());

        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readInt());
        assertEquals(account.warPreference(), reader.readInt()); // war preference (1 green, 0 red)
        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readByte());

        List<Slot> caps = readDataSlots(reader);
        assertResourceCapsShape(caps);

        List<Slot> resources = readDataSlots(reader);
        assertEquals(List.of(
                new Slot(ClientAvatarEncoder.RESOURCE_GOLD, account.gold()),
                new Slot(ClientAvatarEncoder.RESOURCE_ELIXIR, account.elixir()),
                new Slot(ClientAvatarEncoder.RESOURCE_DARK_ELIXIR, account.darkElixir()),
                new Slot(ClientAvatarEncoder.RESOURCE_DIAMONDS, account.gems())), resources);

        List<Slot> units = readDataSlots(reader);
        assertEquals(expectedUnits, units, "units DataSlot list");
        List<Slot> spells = readDataSlots(reader);
        assertEquals(expectedSpells, spells, "spells DataSlot list");
        List<Slot> unitUpgrades = readDataSlots(reader);
        assertEquals(expectedUpgradeSlots(expectedUnitUpgrades), unitUpgrades,
                "unit upgrade DataSlot list");
        List<Slot> spellUpgrades = readDataSlots(reader);
        assertEquals(expectedUpgradeSlots(expectedSpellUpgrades), spellUpgrades,
                "spell upgrade DataSlot list");
        // hero upgrades, hero health, hero state
        for (int i = 0; i < 3; i++) {
            assertTrue(readDataSlots(reader).isEmpty(), "empty DataSlot list #" + i);
        }

        int allianceUnitCount = reader.readInt();
        assertTrue(allianceUnitCount >= 0, "AllianceUnits.Count");
        for (int i = 0; i < allianceUnitCount; i++) {
            assertTrue(reader.readInt() > 0, "alliance unit id");
            assertTrue(reader.readInt() > 0, "alliance unit count");
            assertTrue(reader.readInt() >= 0, "alliance unit level");
        }

        int tutorialSteps = reader.readInt();
        assertEquals(account.tutorialSteps(), tutorialSteps);
        for (int i = 0; i < tutorialSteps; i++) {
            assertEquals(0x01406F40 + i, reader.readInt(), "tutorial step global id #" + i);
        }

        assertEquals(expectedAchievements.size(), reader.readInt(), "Achievements.Count");
        for (Integer expectedId : expectedAchievements) {
            assertEquals(expectedId.intValue(), reader.readInt(), "Achievements id");
        }
        assertEquals(expectedAchievements.size(), reader.readInt(), "Achievements progress count");
        for (Integer expectedId : expectedAchievements) {
            assertEquals(expectedId.intValue(), reader.readInt(), "Achievements progress id");
            assertEquals(expectedAchievementProgress.getOrDefault(expectedId, 0),
                    reader.readInt(), "Achievements progress value");
        }

        int npcCount = reader.readInt();
        assertEquals(50, npcCount, "ObjectManager.NpcLevels.Count");
        for (int i = 0; i < npcCount; i++) {
            assertEquals(0x01036640 + i, reader.readInt(), "NPC global id #" + i);
            assertEquals(expectedNpcStars.getOrDefault(i, 0), reader.readInt(), "NPC stars #" + i);
        }

        // NpcLootedGold, NpcLootedElixir and four more empty DataSlot lists.
        List<Slot> npcLootedGold = readDataSlots(reader);
        assertEquals(expectedLootedSlots(expectedNpcLootedGold), npcLootedGold, "NpcLootedGold");
        List<Slot> npcLootedElixir = readDataSlots(reader);
        assertEquals(expectedLootedSlots(expectedNpcLootedElixir), npcLootedElixir,
                "NpcLootedElixir");
        for (int i = 0; i < 4; i++) {
            assertTrue(readDataSlots(reader).isEmpty(), "post-NPC empty DataSlot list #" + i);
        }

        // QuickTrain1, QuickTrain2, QuickTrain3 and QuickTrain1 again.
        assertEquals(0, reader.readInt(), "QuickTrain1");
        assertEquals(0, reader.readInt(), "QuickTrain2");
        assertEquals(0, reader.readInt(), "QuickTrain3");
        assertEquals(0, reader.readInt(), "QuickTrain1 duplicate");

        assertTrue(readDataSlots(reader).isEmpty(), "final empty DataSlot list");

        return new AvatarInfo(account.userId(), account.userId(), account.townHallLevel(), account.name(),
                account.avatarLevel(), account.gems(), account.gold(), account.elixir(), account.darkElixir(),
                caps, resources, units, spells, tutorialSteps, npcCount,
                npcLootedGold, npcLootedElixir);
    }

    private static List<Slot> expectedUpgradeSlots(Map<Integer, Integer> levelsById) {
        List<Slot> result = new ArrayList<>();
        if (levelsById == null) {
            return result;
        }
        for (Map.Entry<Integer, Integer> entry : levelsById.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                result.add(new Slot(entry.getKey(), entry.getValue()));
            }
        }
        return result;
    }

    private static List<Slot> expectedLootedSlots(Map<Integer, Integer> lootedByIndex) {
        List<Slot> result = new ArrayList<>();
        if (lootedByIndex == null || lootedByIndex.isEmpty()) {
            return result;
        }
        List<Map.Entry<Integer, Integer>> entries = new ArrayList<>(lootedByIndex.entrySet());
        entries.sort(Map.Entry.comparingByKey());
        for (Map.Entry<Integer, Integer> entry : entries) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                result.add(new Slot(0x01036640 + entry.getKey(), entry.getValue()));
            }
        }
        return result;
    }

    public static ClientHomeInfo readClientHome(ByteReader reader) {
        long homeId = reader.readLong();
        int shieldTime = reader.readInt();
        int protectionTime = reader.readInt();
        int timeout = reader.readInt();
        String villageJson = readCompressedString(reader);
        String eventsJson = readCompressedString(reader);
        assertEquals(ClientHome.EMPTY_EVENTS_JSON, eventsJson);
        return new ClientHomeInfo(homeId, shieldTime, protectionTime, timeout, villageJson, eventsJson);
    }

    public static NpcDataInfo parseNpcData(byte[] payload, Account visitor,
                                           List<Slot> expectedUnits, List<Slot> expectedSpells,
                                           Map<Integer, Integer> expectedNpcStars, int expectedLevelId) {
        ByteReader reader = new ByteReader(payload);
        assertEquals(0, reader.readInt());
        long unixTime = Integer.toUnsignedLong(reader.readInt());
        ClientHomeInfo home = readClientHome(reader);
        assertEquals(expectedLevelId, home.homeId(),
                "NpcData ClientHome.Id is the NPC level id");
        assertEquals(0, home.timeout(), "NpcData ClientHome TimeOut defaults to 0");
        ParsedAvatar parsedAvatar = parseAvatarDynamic(reader, expectedUnits, expectedSpells,
                expectedNpcStars);
        AvatarInfo avatar = parsedAvatar.info();
        assertEquals(expectedLevelId, avatar.userId(),
                "NPC ClientAvatar.UserId is the level id");
        assertEquals(expectedLevelId, avatar.currentHomeId(),
                "NPC ClientAvatar.CurrentHomeId is the level id");
        assertTrue(avatar.userId() != visitor.userId(),
                "NPC avatar id must not collide with attacker id");
        assertEquals(expectedLevelId, reader.readInt(), "NpcData trailing LevelId");
        assertTrue(reader.endOfStream(), "NpcData payload has unconsumed bytes");
        return new NpcDataInfo(unixTime, home, avatar, expectedLevelId);
    }

    public static EnemyHomeInfo parseEnemyHomeData(byte[] payload,
                                                   Account expectedOwner, Account expectedVisitor,
                                                   List<Slot> ownerUnits, List<Slot> ownerSpells,
                                                   List<Slot> visitorUnits, List<Slot> visitorSpells,
                                                   Map<Integer, Integer> visitorNpcStars) {
        ByteReader reader = new ByteReader(payload);
        int delay = reader.readInt();
        assertEquals(100, delay, "search delay seconds");
        int second = reader.readInt();
        assertEquals(-1, second);
        long ownerLastTick = Integer.toUnsignedLong(reader.readInt());
        ClientHomeInfo home = readClientHome(reader);
        assertEquals(expectedOwner.userId(), home.homeId());
        assertEquals(0, home.timeout(), "EnemyHomeData ClientHome TimeOut defaults to 0");
        AvatarInfo owner = parseAvatar(reader, expectedOwner, ownerUnits, ownerSpells, Map.of());
        AvatarInfo visitor = parseAvatar(reader, expectedVisitor, visitorUnits, visitorSpells, visitorNpcStars);
        int mode = reader.readInt();
        assertEquals(3, mode, "PvP mode marker");
        int trailingInt = reader.readInt();
        assertEquals(0, trailingInt);
        int trailingByte = reader.readByte();
        assertEquals(0, trailingByte);
        assertTrue(reader.endOfStream(), "EnemyHomeData payload has unconsumed bytes");
        return new EnemyHomeInfo(delay, second, ownerLastTick, home, owner, visitor, mode,
                trailingInt, trailingByte);
    }

    public record ParsedAvatar(Account account, AvatarInfo info) {
    }

    /**
     * Parses a ClientAvatar block whose account values are not known in advance (used to probe
     * synthetic offline opponent profiles before re-parsing the whole packet strictly).
     */
    public record BattleStreamInfo(
            int count,
            int type,
            long id,
            int marker1,
            int opponentHighId,
            int opponentLowId,
            String opponentName,
            int opponentLevel,
            int unknown,
            int ageSeconds,
            int newFlag,
            String resultJson,
            int tail0,
            int tailMarker1,
            int versionMajor,
            int versionMinor,
            int versionContent,
            int tailMarker2,
            long tailLong,
            int tailMax) {
    }

    /** Parses 24411 AvatarStreamMessage in C# update=false layout (count=1 + one entry). */
    public static BattleStreamInfo parseBattleStream(byte[] payload) {
        ByteReader reader = new ByteReader(payload);
        int count = reader.readInt();
        if (count == 0) {
            assertTrue(reader.endOfStream(), "count=0 AvatarStream has trailing bytes");
            return new BattleStreamInfo(0, 0, 0L, 0, 0, 0, null, 0, 0, 0, 0, null,
                    0, 0, 0, 0, 0, 0, 0L, 0);
        }
        assertEquals(1, count, "GoHome multiplayer AvatarStream count");
        int type = reader.readInt();
        long id = reader.readLong();
        int marker1 = reader.readUnsignedByte();
        int high = reader.readInt();
        int low = reader.readInt();
        String name = reader.readString();
        int level = reader.readInt();
        int unknown = reader.readInt();
        int age = reader.readInt();
        int newFlag = reader.readUnsignedByte();
        String json = reader.readString();
        int tail0 = reader.readInt();
        int tailMarker1 = reader.readUnsignedByte();
        int v8 = reader.readInt();
        int v709 = reader.readInt();
        int v0 = reader.readInt();
        int tailMarker2 = reader.readUnsignedByte();
        long tailLong = reader.readLong();
        int tailMax = reader.readInt();
        assertTrue(reader.endOfStream(), "AvatarStream battle entry has trailing bytes");
        assertEquals(1, marker1, "AvatarStream entry marker 1");
        assertEquals(0, unknown, "AvatarStream entry unknown");
        assertEquals(0, tail0, "AvatarStream entry tail int 0");
        assertEquals(1, tailMarker1, "AvatarStream entry tail byte 1");
        assertEquals(8, v8, "AvatarStream entry client major");
        assertEquals(709, v709, "AvatarStream entry client minor");
        assertEquals(0, v0, "AvatarStream entry tail int 0 #2");
        assertEquals(1, tailMarker2, "AvatarStream entry tail byte 1 #2");
        assertEquals(1L, tailLong, "AvatarStream entry tail long 1");
        assertEquals(Integer.MAX_VALUE, tailMax, "AvatarStream entry tail max int");
        return new BattleStreamInfo(count, type, id, marker1, high, low, name, level, unknown, age,
                newFlag, json, tail0, tailMarker1, v8, v709, v0, tailMarker2, tailLong, tailMax);
    }

    public static ParsedAvatar parseAvatarDynamic(ByteReader reader,
                                                  List<Slot> expectedUnits,
                                                  List<Slot> expectedSpells,
                                                  Map<Integer, Integer> expectedNpcStars) {
        long userId = reader.readLong();
        assertEquals(userId, reader.readLong(), "CurrentHomeId");
        assertEquals(0, reader.readByte(), "AllianceId == 0 writes a single zero flag");
        for (int i = 0; i < 11; i++) {
            assertEquals(0, reader.readInt(), "league-22 fallback int #" + i);
        }
        int leagueId = reader.readInt();
        int castleLevel = reader.readInt();
        int castleTotal = reader.readInt();
        assertTrue(castleLevel >= 0, "Alliance Castle level");
        assertTrue(castleTotal >= 0, "Alliance Castle total capacity");
        assertEquals(0, reader.readInt(), "Alliance Castle used capacity");
        assertEquals(0, reader.readInt());
        assertEquals(-1, reader.readInt());
        int townHall = reader.readInt();
        String name = reader.readString();
        assertNull(reader.readString(), "FacebookId");
        int avatarLevel = reader.readInt();
        int experience = reader.readInt();
        int gems = reader.readInt();
        assertEquals(gems, reader.readInt());
        assertEquals(1200, reader.readInt());
        assertEquals(60, reader.readInt());
        int trophies = reader.readInt();
        int attacksWon = reader.readInt();
        assertEquals(0, reader.readInt(), "donated");
        int attacksLost = reader.readInt();
        assertEquals(0, reader.readInt(), "received");
        for (int i = 0; i < 4; i++) {
            assertEquals(0, reader.readInt(), "alliance resource/unused #" + i);
        }
        assertEquals(1, reader.readByte());
        assertEquals(946720861000L, reader.readLong());
        int nameChosenByte = reader.readByte();
        assertTrue(nameChosenByte == 0 || nameChosenByte == 1);
        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readInt());
        int warPreference = reader.readInt();
        assertTrue(warPreference == 0 || warPreference == 1, "war preference");
        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readByte());

        List<Slot> caps = readDataSlots(reader);
        assertResourceCapsShape(caps);
        List<Slot> resources = readDataSlots(reader);
        assertEquals(4, resources.size(), "Gold, Elixir, DarkElixir, Diamonds");
        assertEquals(ClientAvatarEncoder.RESOURCE_GOLD, resources.get(0).id());
        assertEquals(ClientAvatarEncoder.RESOURCE_ELIXIR, resources.get(1).id());
        assertEquals(ClientAvatarEncoder.RESOURCE_DARK_ELIXIR, resources.get(2).id());
        assertEquals(ClientAvatarEncoder.RESOURCE_DIAMONDS, resources.get(3).id());
        int gold = resources.get(0).value();
        int elixir = resources.get(1).value();
        int darkElixir = resources.get(2).value();
        assertEquals(gems, resources.get(3).value());
        List<Slot> units = readDataSlots(reader);
        assertEquals(expectedUnits, units, "units DataSlot list");
        List<Slot> spells = readDataSlots(reader);
        assertEquals(expectedSpells, spells, "spells DataSlot list");
        for (int i = 0; i < 5; i++) {
            assertTrue(readDataSlots(reader).isEmpty(), "empty DataSlot list #" + i);
        }
        assertEquals(0, reader.readInt(), "AllianceUnits.Count");
        int tutorialSteps = reader.readInt();
        for (int i = 0; i < tutorialSteps; i++) {
            assertEquals(0x01406F40 + i, reader.readInt(), "tutorial step global id #" + i);
        }
        int achievementCount = reader.readInt();
        int[] achievementIds = new int[achievementCount];
        for (int i = 0; i < achievementCount; i++) {
            achievementIds[i] = reader.readInt();
        }
        assertEquals(achievementCount, reader.readInt(), "Achievements progress count");
        for (int i = 0; i < achievementCount; i++) {
            assertEquals(achievementIds[i], reader.readInt(), "Achievements progress id");
            assertEquals(0, reader.readInt(), "Achievements progress value");
        }
        int npcCount = reader.readInt();
        assertEquals(50, npcCount, "ObjectManager.NpcLevels.Count");
        for (int i = 0; i < npcCount; i++) {
            assertEquals(0x01036640 + i, reader.readInt(), "NPC global id #" + i);
            assertEquals(expectedNpcStars.getOrDefault(i, 0), reader.readInt(), "NPC stars #" + i);
        }
        for (int i = 0; i < 6; i++) {
            assertTrue(readDataSlots(reader).isEmpty(), "post-NPC empty DataSlot list #" + i);
        }
        assertEquals(0, reader.readInt(), "QuickTrain1");

        assertEquals(0, reader.readInt(), "QuickTrain2");
        assertEquals(0, reader.readInt(), "QuickTrain3");
        assertEquals(0, reader.readInt(), "QuickTrain1 duplicate");
        assertTrue(readDataSlots(reader).isEmpty(), "final empty DataSlot list");

        Account account = new Account(userId, "dynamic-token", name == null ? "Unknown" : name, "EN",
                townHall, avatarLevel, experience, gems, gold, elixir, darkElixir, trophies,
                tutorialSteps, nameChosenByte == 1, false,
                leagueId, attacksWon, 0, attacksLost, 0L, 0).withWarPreference(warPreference);
        AvatarInfo info = new AvatarInfo(userId, userId, townHall, account.name(), avatarLevel, gems,
                gold, elixir, darkElixir, caps, resources, units, spells, tutorialSteps, npcCount,
                List.of(), List.of());
        return new ParsedAvatar(account, info);
    }

    private static void assertResourceCapsShape(List<Slot> caps) {
        assertEquals(6, caps.size(), "resource caps slot count");
        int[] ids = {
                ClientAvatarEncoder.RESOURCE_GOLD,
                ClientAvatarEncoder.RESOURCE_ELIXIR,
                ClientAvatarEncoder.RESOURCE_DARK_ELIXIR,
                ClientAvatarEncoder.RESOURCE_WAR_GOLD,
                ClientAvatarEncoder.RESOURCE_WAR_ELIXIR,
                ClientAvatarEncoder.RESOURCE_WAR_DARK_ELIXIR};
        for (int i = 0; i < ids.length; i++) {
            assertEquals(ids[i], caps.get(i).id(), "resource cap id #" + i);
            assertTrue(caps.get(i).value() >= 0, "resource cap value #" + i);
        }
    }

    public static List<Slot> readDataSlots(ByteReader reader) {
        int count = reader.readInt();
        assertTrue(count >= 0, "negative DataSlot count: " + count);
        List<Slot> slots = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            slots.add(new Slot(reader.readInt(), reader.readInt()));
        }
        return slots;
    }

    public static String readCompressedString(ByteReader reader) {
        return readCompressedString(reader, true);
    }

    public static String readCompressedString(ByteReader reader, boolean expectLeadingBoolean) {
        if (expectLeadingBoolean) {
            assertTrue(reader.readBoolean(), "AddCompressed leading boolean");
        }
        int blockLength = reader.readInt();
        byte[] lengthLe = reader.readBytes(4);
        int declaredCharLength = (lengthLe[0] & 0xFF)
                | ((lengthLe[1] & 0xFF) << 8)
                | ((lengthLe[2] & 0xFF) << 16)
                | ((lengthLe[3] & 0xFF) << 24);
        assertTrue(blockLength >= 4, "compressed block length must include the 4-byte length field");

        byte[] compressed = reader.readBytes(blockLength - 4);
        String value = new String(inflate(compressed), StandardCharsets.UTF_8);
        // C# AddCompressed writes String.Length (UTF-16 code units) in little-endian.
        assertEquals(value.length(), declaredCharLength, "AddCompressed uncompressed length field");
        return value;
    }

    public static byte[] inflate(byte[] compressed) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] chunk = new byte[1024];
            while (!inflater.finished()) {
                int count = inflater.inflate(chunk);
                if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                output.write(chunk, 0, count);
            }
            assertTrue(inflater.finished(), "zlib stream is incomplete");
            return output.toByteArray();
        } catch (Exception e) {
            throw new AssertionError("Failed to inflate zlib data", e);
        } finally {
            inflater.end();
        }
    }
}

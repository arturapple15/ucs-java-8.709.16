package com.ucs.server.packets;

import com.ucs.server.game.Village;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.model.PlayerState.AllianceUnit;
import com.ucs.server.protocol.ByteWriter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Minimal port of the modern (MinorVersion >= 551) {@code ClientAvatar.Encode()} from
 * {@code Logic/ClientAvatar.cs}. Live {@link PlayerState} encoding derives resource caps and
 * Alliance Castle values from the village buildings; the account-only overload keeps the legacy
 * TH11 fallback capacities.
 *
 * <p>The field order exactly follows the C# method. Lists that are empty for a fresh account
 * (units, spells, upgrades, heroes, achievements, looted NPC resources, quick train) are still
 * written as zero-length sections because the client expects every section to be present.</p>
 *
 * <p>Resource caps and Alliance Castle values are derived from {@code level-th11.json}:
 * Town Hall lvl 10, four Gold Storages lvl 11 (2,000,000 each), four Elixir Storages lvl 11,
 * one Dark Elixir Storage lvl 5 (180,000), and Alliance Castle lvl 5 (35 housing space,
 * 2,000,000 / 2,000,000 / 10,000 war storage).</p>
 */
public final class ClientAvatarEncoder {

    public static final int RESOURCE_DIAMONDS = 3_000_000;
    public static final int RESOURCE_GOLD = 3_000_001;
    public static final int RESOURCE_ELIXIR = 3_000_002;
    public static final int RESOURCE_DARK_ELIXIR = 3_000_003;
    public static final int RESOURCE_WAR_GOLD = 3_000_004;
    public static final int RESOURCE_WAR_ELIXIR = 3_000_005;
    public static final int RESOURCE_WAR_DARK_ELIXIR = 3_000_006;

    public static final int TUTORIAL_STEP_FIRST_ID = Account.TUTORIAL_STEP_FIRST_GLOBAL_ID; // 21,000,000
    public static final int NPC_LEVEL_FIRST_ID = 0x01036640;    // 17,000,000
    public static final int NPC_LEVEL_COUNT = 50;

    // Values matching the TH11 village from level-th11.json (see class Javadoc).
    public static final int CASTLE_LEVEL = 5;
    public static final int CASTLE_TOTAL_CAPACITY = 35;
    public static final int CASTLE_USED_CAPACITY = 0;
    private static final int GOLD_CAP = 10_000_000;
    private static final int ELIXIR_CAP = 10_000_000;
    private static final int DARK_ELIXIR_CAP = 200_000;
    private static final int WAR_GOLD_CAP = 2_000_000;
    private static final int WAR_ELIXIR_CAP = 2_000_000;
    private static final int WAR_DARK_ELIXIR_CAP = 10_000;

    private ClientAvatarEncoder() {
    }

    public static byte[] encode(Account account) {
        return encode(account, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf());
    }

    public static byte[] encode(Account account, Map<Integer, Integer> units, Map<Integer, Integer> spells) {
        return encode(account, units, spells, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf());
    }

    public static byte[] encode(Account account,
                                Map<Integer, Integer> units,
                                Map<Integer, Integer> spells,
                                Map<Integer, Integer> unitUpgrades,
                                Map<Integer, Integer> spellUpgrades) {
        return encode(account, units, spells, unitUpgrades, spellUpgrades, com.ucs.server.util.Compat.mapOf());
    }

    /**
     * Encodes a live player including trained army, achievements and goblin campaign stars.
     *
     * <p>C# {@code GoHomeMessage.ResourcesNpc} only updates {@code NpcLevels[].Stars}; the
     * {@code NpcLootedGold}/{@code NpcLootedElixir} DataSlot lists stay empty (they are never
     * populated by the reference implementation), so they are encoded as empty lists here.
     * No experience is granted by GoHome either.</p>
     */
    public static byte[] encode(PlayerState player) {
        Objects.requireNonNull(player, "player");
        List<DataSlot> caps;
        int castleLevel;
        int castleTotal;
        int castleUsed;
        synchronized (player) {
            Village.ResourceCaps rc = player.village().resourceCaps();
            caps = com.ucs.server.util.Compat.listOf(
                    new DataSlot(RESOURCE_GOLD, rc.gold()),
                    new DataSlot(RESOURCE_ELIXIR, rc.elixir()),
                    new DataSlot(RESOURCE_DARK_ELIXIR, rc.darkElixir()),
                    new DataSlot(RESOURCE_WAR_GOLD, rc.warGold()),
                    new DataSlot(RESOURCE_WAR_ELIXIR, rc.warElixir()),
                    new DataSlot(RESOURCE_WAR_DARK_ELIXIR, rc.warDarkElixir()));
            castleLevel = rc.castleLevel();
            castleTotal = rc.castleCapacity();
            castleUsed = rc.castleUsed();
        }
        List<AllianceUnit> allianceUnits;
        Map<Integer, Integer> heroUpgrades;
        Map<Integer, Integer> heroStates;
        Map<Integer, Integer> heroHealth;
        synchronized (player) {
            allianceUnits = player.allianceUnits();
            heroUpgrades = player.heroUpgrades();
            heroStates = player.heroStates();
            heroHealth = player.heroHealth();
        }
        return encodeInternal(player.account(), player.account().userId(),
                player.account().userId(), player.account().name(),
                player.units(), player.spells(),
                player.unitUpgrades(), player.spellUpgrades(),
                heroUpgrades, heroStates, heroHealth,
                player.npcStars(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(),
                player.claimedAchievements(), player.achievementProgressMap(), caps,
                castleLevel, castleTotal, castleUsed, allianceUnits);
    }

    /**
     * Encodes the defending goblin NPC avatar for {@code NpcDataMessage}. The avatar keeps the
     * attacker's army/spells and campaign progress, but uses the NPC level id as both
     * {@code UserId} and {@code CurrentHomeId} and the NPC name from {@code npcs.csv}, so the
     * native client never sees the attacker and defender sharing the same global id.
     */
    public static byte[] encodeNpc(PlayerState player, long npcId, String npcName) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(npcName, "npcName");
        List<DataSlot> caps;
        int castleLevel;
        int castleTotal;
        int castleUsed;
        synchronized (player) {
            Village.ResourceCaps rc = player.village().resourceCaps();
            caps = com.ucs.server.util.Compat.listOf(
                    new DataSlot(RESOURCE_GOLD, rc.gold()),
                    new DataSlot(RESOURCE_ELIXIR, rc.elixir()),
                    new DataSlot(RESOURCE_DARK_ELIXIR, rc.darkElixir()),
                    new DataSlot(RESOURCE_WAR_GOLD, rc.warGold()),
                    new DataSlot(RESOURCE_WAR_ELIXIR, rc.warElixir()),
                    new DataSlot(RESOURCE_WAR_DARK_ELIXIR, rc.warDarkElixir()));
            castleLevel = rc.castleLevel();
            castleTotal = rc.castleCapacity();
            castleUsed = rc.castleUsed();
        }
        Map<Integer, Integer> stars = new LinkedHashMap<>();
        Map<Integer, Integer> lootedGold = new LinkedHashMap<>();
        Map<Integer, Integer> lootedElixir = new LinkedHashMap<>();
        synchronized (player) {
            for (Map.Entry<Integer, PlayerState.NpcProgress> entry : player.npcProgressMap().entrySet()) {
                int index = entry.getKey();
                PlayerState.NpcProgress progress = entry.getValue();
                if (index < 0 || progress == null) {
                    continue;
                }
                if (progress.stars() > 0) {
                    stars.put(index, progress.stars());
                }
                if (progress.lootedGold() > 0) {
                    lootedGold.put(index, progress.lootedGold());
                }
                if (progress.lootedElixir() > 0) {
                    lootedElixir.put(index, progress.lootedElixir());
                }
            }
        }
        List<AllianceUnit> allianceUnits;
        Map<Integer, Integer> heroUpgrades;
        Map<Integer, Integer> heroStates;
        Map<Integer, Integer> heroHealth;
        synchronized (player) {
            allianceUnits = player.allianceUnits();
            heroUpgrades = player.heroUpgrades();
            heroStates = player.heroStates();
            heroHealth = player.heroHealth();
        }
        return encodeInternal(player.account(), npcId, npcId, npcName,
                player.units(), player.spells(),
                player.unitUpgrades(), player.spellUpgrades(),
                heroUpgrades, heroStates, heroHealth,
                stars, lootedGold, lootedElixir,
                player.claimedAchievements(), player.achievementProgressMap(), caps,
                castleLevel, castleTotal, castleUsed, allianceUnits);
    }

    public static byte[] encode(Account account,
                                Map<Integer, Integer> units,
                                Map<Integer, Integer> spells,
                                Map<Integer, Integer> unitUpgrades,
                                Map<Integer, Integer> spellUpgrades,
                                Map<Integer, Integer> npcStars) {
        return encode(account, units, spells, unitUpgrades, spellUpgrades, npcStars, com.ucs.server.util.Compat.setOf());
    }

    public static byte[] encode(Account account,
                                Map<Integer, Integer> units,
                                Map<Integer, Integer> spells,
                                Map<Integer, Integer> unitUpgrades,
                                Map<Integer, Integer> spellUpgrades,
                                Map<Integer, Integer> npcStars,
                                Set<Integer> claimedAchievements) {
        return encodeInternal(account, account.userId(), account.userId(), account.name(),
                units, spells, unitUpgrades, spellUpgrades, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(),
                npcStars, com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(),
                claimedAchievements, com.ucs.server.util.Compat.mapOf(), resourceCaps(), CASTLE_LEVEL,
                CASTLE_TOTAL_CAPACITY, CASTLE_USED_CAPACITY, com.ucs.server.util.Compat.listOf());
    }

    /** Encodes an account avatar with explicit hero slots (used for 24107 defender avatars). */
    public static byte[] encode(Account account,
                                Map<Integer, Integer> units,
                                Map<Integer, Integer> spells,
                                Map<Integer, Integer> unitUpgrades,
                                Map<Integer, Integer> spellUpgrades,
                                Map<Integer, Integer> heroUpgrades,
                                Map<Integer, Integer> heroStates,
                                Map<Integer, Integer> heroHealth) {
        return encodeInternal(account, account.userId(), account.userId(), account.name(),
                units, spells, unitUpgrades, spellUpgrades,
                heroUpgrades, heroStates, heroHealth,
                com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.mapOf(), com.ucs.server.util.Compat.setOf(), com.ucs.server.util.Compat.mapOf(), resourceCaps(), CASTLE_LEVEL,
                CASTLE_TOTAL_CAPACITY, CASTLE_USED_CAPACITY, com.ucs.server.util.Compat.listOf());
    }

    private static byte[] encodeInternal(Account account,
                                         long avatarUserId,
                                         long currentHomeId,
                                         String avatarName,
                                         Map<Integer, Integer> units,
                                         Map<Integer, Integer> spells,
                                         Map<Integer, Integer> unitUpgrades,
                                         Map<Integer, Integer> spellUpgrades,
                                         Map<Integer, Integer> heroUpgrades,
                                         Map<Integer, Integer> heroStates,
                                         Map<Integer, Integer> heroHealth,
                                         Map<Integer, Integer> npcStars,
                                         Map<Integer, Integer> npcLootedGold,
                                         Map<Integer, Integer> npcLootedElixir,
                                         Set<Integer> claimedAchievements,
                                         Map<Integer, Integer> achievementProgress,
                                         List<DataSlot> resourceCaps,
                                         int castleLevel,
                                         int castleTotal,
                                         int castleUsed,
                                         List<AllianceUnit> allianceUnits) {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(avatarName, "avatarName");

        ByteWriter data = new ByteWriter(512);

        // UserId, CurrentHomeId.
        data.writeLong(avatarUserId);
        data.writeLong(currentHomeId);

        // C# ClientAvatar.Encode: alliance flag + fields followed by the trailing zero byte.
        boolean inClan = account.clanId() > 0;
        if (inClan) {
            data.writeByte(1);
            data.writeLong(account.clanId());
            data.writeString(account.clanName());
            data.writeInt(account.clanBadgeId());
            data.writeInt(account.clanRole());
            data.writeInt(account.clanLevel());
        }
        data.writeByte(0);

        // League 22 has a special block; every other league writes eleven zero ints.
        for (int i = 0; i < 11; i++) {
            data.writeInt(0);
        }

        data.writeInt(account.leagueId());
        data.writeInt(castleLevel);
        data.writeInt(castleTotal);
        data.writeInt(castleUsed);
        data.writeInt(0);
        data.writeInt(-1);
        data.writeInt(account.townHallLevel());
        data.writeString(avatarName);
        data.writeString(null); // FacebookId
        data.writeInt(account.avatarLevel());
        data.writeInt(account.experience());
        data.writeInt(account.gems());
        data.writeInt(account.gems());
        data.writeInt(1200);
        data.writeInt(60);
        data.writeInt(account.trophies());
        data.writeInt(account.attacksWon());
        data.writeInt(inClan ? account.clanDonated() : 0); // donated (C# zeroes without alliance)
        data.writeInt(0); // C# writes literal 0 here (not attacks lost)
        data.writeInt(inClan ? account.clanReceived() : 0); // received

        data.writeInt(0); // alliance gold
        data.writeInt(0); // alliance elixir
        data.writeInt(0); // alliance dark elixir
        data.writeInt(0);
        data.writeByte(1);
        data.writeLong(946720861000L);
        data.writeByte(account.nameChosen() ? 1 : 0);

        data.writeInt(0);
        data.writeInt(0);
        data.writeInt(0);
        data.writeInt(account.warPreference() == 0 ? 0 : 1); // war preference: 1 green, 0 red
        data.writeInt(0);
        data.writeInt(0);
        data.writeByte(0);

        writeDataSlots(data, resourceCaps);
        writeDataSlots(data, resources(account));
        writeDataSlots(data, toSlots(units)); // units
        writeDataSlots(data, toSlots(spells)); // spells
        writeDataSlots(data, toSlots(unitUpgrades)); // unit upgrade levels
        writeDataSlots(data, toSlots(spellUpgrades)); // spell upgrade levels
        writeDataSlots(data, toSlotsIncludingZero(heroUpgrades)); // hero upgrade levels
        writeDataSlots(data, toSlotsIncludingZero(heroHealth)); // hero health
        writeDataSlots(data, toSlotsIncludingZero(heroStates)); // hero state

        // AllianceUnits: (ID, Count, UnitLevel) triplets.
        List<AllianceUnit> donatedUnits = allianceUnits == null ? com.ucs.server.util.Compat.listOf() : allianceUnits;
        data.writeInt(donatedUnits.size());
        for (AllianceUnit unit : donatedUnits) {
            data.writeInt(unit.troopId());
            data.writeInt(unit.count());
            data.writeInt(unit.level());
        }

        // TutorialStepsCount (uint32) followed by completed tutorial step global IDs.
        data.writeInt(account.tutorialSteps());
        for (int i = 0; i < account.tutorialSteps(); i++) {
            data.writeInt(TUTORIAL_STEP_FIRST_ID + i);
        }

        // Completed/claimed achievement IDs followed by progress pairs (id, progress value).
        List<Integer> achievements = claimedAchievements == null
                ? com.ucs.server.util.Compat.listOf() : new ArrayList<>(claimedAchievements);
        data.writeInt(achievements.size());
        for (Integer id : achievements) {
            data.writeInt(id);
        }
        data.writeInt(achievements.size());
        for (Integer id : achievements) {
            data.writeInt(id);
            // C# ClientAvatar.Encode writes literal 0 for every achievement progress value.
            data.writeInt(0);
        }

        // NpcLevels: 50 pairs of (global id, stars) as initialized by ClientAvatar().
        data.writeInt(NPC_LEVEL_COUNT);
        for (int i = 0; i < NPC_LEVEL_COUNT; i++) {
            data.writeInt(NPC_LEVEL_FIRST_ID + i);
            data.writeInt(npcStars != null ? npcStars.getOrDefault(i, 0) : 0);
        }

        // NpcLootedGold, NpcLootedElixir, then four empty DataSlot lists as in C#
        // ClientAvatar.Encode. OwnHome keeps these empty; the NPC battle avatar carries progress.
        writeDataSlots(data, npcLootedSlots(npcLootedGold));
        writeDataSlots(data, npcLootedSlots(npcLootedElixir));
        for (int i = 0; i < 4; i++) {
            writeDataSlots(data, com.ucs.server.util.Compat.listOf());
        }

        // QuickTrain1, QuickTrain2, QuickTrain3 and QuickTrain1 again (as in C#).
        data.writeInt(0);
        data.writeInt(0);
        data.writeInt(0);
        data.writeInt(0);

        // Final empty DataSlot list.
        writeDataSlots(data, com.ucs.server.util.Compat.listOf());

        return data.toByteArray();
    }

    private static List<DataSlot> resourceCaps() {
        return com.ucs.server.util.Compat.listOf(
                new DataSlot(RESOURCE_GOLD, GOLD_CAP),
                new DataSlot(RESOURCE_ELIXIR, ELIXIR_CAP),
                new DataSlot(RESOURCE_DARK_ELIXIR, DARK_ELIXIR_CAP),
                new DataSlot(RESOURCE_WAR_GOLD, WAR_GOLD_CAP),
                new DataSlot(RESOURCE_WAR_ELIXIR, WAR_ELIXIR_CAP),
                new DataSlot(RESOURCE_WAR_DARK_ELIXIR, WAR_DARK_ELIXIR_CAP));
    }

    private static List<DataSlot> resources(Account account) {
        // Order matches ClientAvatar constructor: Gold, Elixir, DarkElixir, Diamonds.
        return com.ucs.server.util.Compat.listOf(
                new DataSlot(RESOURCE_GOLD, account.gold()),
                new DataSlot(RESOURCE_ELIXIR, account.elixir()),
                new DataSlot(RESOURCE_DARK_ELIXIR, account.darkElixir()),
                new DataSlot(RESOURCE_DIAMONDS, account.gems()));
    }

    private static List<DataSlot> npcLootedSlots(Map<Integer, Integer> byIndex) {
        List<DataSlot> slots = new ArrayList<>();
        if (byIndex != null) {
            for (Map.Entry<Integer, Integer> entry : byIndex.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null
                        && entry.getKey() >= 0 && entry.getValue() > 0) {
                    slots.add(new DataSlot(NPC_LEVEL_FIRST_ID + entry.getKey(), entry.getValue()));
                }
            }
        }
        return slots;
    }

    private static List<DataSlot> toSlots(Map<Integer, Integer> counts) {
        List<DataSlot> slots = new ArrayList<>();
        if (counts != null) {
            for (Map.Entry<Integer, Integer> entry : counts.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    slots.add(new DataSlot(entry.getKey(), entry.getValue()));
                }
            }
        }
        return slots;
    }

    private static List<DataSlot> toSlotsIncludingZero(Map<Integer, Integer> values) {
        List<DataSlot> slots = new ArrayList<>();
        if (values != null) {
            for (Map.Entry<Integer, Integer> entry : values.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() >= 0) {
                    slots.add(new DataSlot(entry.getKey(), entry.getValue()));
                }
            }
        }
        return slots;
    }

    private static void writeDataSlots(ByteWriter writer, List<DataSlot> slots) {
        writer.writeInt(slots.size());
        for (DataSlot slot : slots) {
            writer.writeInt(slot.id());
            writer.writeInt(slot.value());
        }
    }

    public record DataSlot(int id, int value) {
    }
}

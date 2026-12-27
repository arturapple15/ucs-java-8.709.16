package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeroTrapLayoutAuditTest {

    private static final long START = 1_800_000_000L;
    private static final int TH = 500_000_000;
    private static final int BARRACK = 500_000_010;
    private static final int LAB = 500_000_012;
    private static final int SPELL_FORGE = 500_000_109;
    private static final int TRAP = 504_000_000;
    private static final int DEFENSE = 500_000_021;
    private static final int ALTAR_BK = 500_000_022;
    private static final int ALTAR_AQ = 500_000_025;

    private MutableClock clock;

    private PlayerState newPlayer() {
        GameData data = GameData.getDefault();
        int trapData = data.traps().get(0).globalId();
        int defenseData = 1_000_021;
        String village = String.format("""
                {
                  "exp_ver": 1,
                  "active_layout": 0,
                  "buildings": [
                    {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                    {"data":1000006,"id":500000010,"lvl":2,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                    {"data":1000007,"id":500000012,"lvl":1,"x":8,"y":8},
                    {"data":1000020,"id":500000109,"lvl":1,"x":15,"y":15,"units":[],"unit_prod":{"unit_type":1}},
                    {"data":1000021,"id":500000021,"lvl":1,"x":12,"y":12,"ammo":0,"needs_repair":true},
                    {"data":1000022,"id":500000022,"lvl":0,"x":16,"y":16},
                    {"data":1000025,"id":500000025,"lvl":0,"x":18,"y":18,"hero_health":50}
                  ],
                  "obstacles": [],
                  "traps": [
                    {"data":%d,"id":504000000,"lvl":0,"x":4,"y":4,"needs_repair":true}
                  ],
                  "decos": []
                }
                """, trapData);
        clock = new MutableClock(START);
        Account account = Account.starter(900_001L, "token", "EN")
                .withResources(5_000_000, 5_000_000, 0)
                .withGems(50_000);
        return PlayerState.starter(account, village, data, clock);
    }

    private static byte[] frame(int count, byte[] commands) {
        return new ByteWriter().writeInt(100).writeInt(0).writeInt(count).writeBytes(commands).toByteArray();
    }

    private static CommandDispatcher.Result process(PlayerState player, int count, byte[] commands) {
        return CommandDispatcher.process(ExecuteCommandsMessage.decode(frame(count, commands)), player);
    }

    private static Building building(PlayerState player, int id) {
        for (Building building : player.village().buildings()) {
            if (building.id() == id) {
                return building;
            }
        }
        return null;
    }

    private static Map<String, Object> buildingJson(PlayerState player, int id) {
        Map<String, Object> village = Json.parseObject(player.village().toJson());
        for (Object element : Json.getArray(village, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null && Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return Map.of();
    }

    private static Map<String, Object> trapJson(PlayerState player, int id) {
        Map<String, Object> village = Json.parseObject(player.village().toJson());
        for (Object element : Json.getArray(village, "traps")) {
            Map<String, Object> map = Json.asObject(element);
            if (map != null && Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        return Map.of();
    }

    @Test
    void rearmTrap515AndRearmWeapon544ResetRepairAndAmmoAndPersistDeductions() {
        PlayerState player = newPlayer();

        byte[] trap515 = new ByteWriter()
                .writeInt(515).writeInt(1).writeInt(TRAP).writeInt(123)
                .toByteArray();
        CommandDispatcher.Result r1 = process(player, 1, trap515);
        assertEquals(1, r1.processed());
        assertTrue(r1.immediateSaveRequested());
        assertFalse(Json.getBoolean(trapJson(player, TRAP), "needs_repair", false),
                "515 clears needs_repair on trap");
        assertTrue(player.account().gold() < 5_000_000, "trap rearm charges gold");

        int elixirBefore = player.account().elixir();
        byte[] weapon544 = new ByteWriter()
                .writeInt(544).writeInt(1).writeInt(DEFENSE).writeInt(124)
                .toByteArray();
        CommandDispatcher.Result r2 = process(player, 1, weapon544);
        assertEquals(1, r2.processed());
        Building defense = building(player, DEFENSE);
        assertNotNull(defense);
        assertEquals(1500, defense.ammo(), "544 restores full Bow ammo");
        assertFalse(Json.getBoolean(buildingJson(player, DEFENSE), "needs_repair", false));
        assertTrue(player.account().elixir() < elixirBefore, "weapon rearm charges elixir");
    }

    @Test
    void layoutCommandsMoveSerializeAndSwitchAllLayouts() {
        PlayerState player = newPlayer();

        byte[] moves = new ByteWriter()
                .writeInt(533).writeInt(2)
                .writeInt(30).writeInt(31).writeInt(TH)
                .writeInt(32).writeInt(33).writeInt(BARRACK)
                .writeInt(200)
                .toByteArray();
        assertEquals(1, process(player, 1, moves).processed());
        assertEquals(30, building(player, TH).x());
        assertEquals(31, building(player, TH).y());
        assertEquals(32, building(player, BARRACK).x());
        assertEquals(33, building(player, BARRACK).y());

        byte[] edit546 = new ByteWriter()
                .writeInt(546).writeInt(40).writeInt(41).writeInt(TH).writeInt(2).writeInt(201)
                .toByteArray();
        assertEquals(1, process(player, 1, edit546).processed());
        Map<String, Object> saved = buildingJson(player, TH);
        assertEquals(40, Json.getInt(saved, "l2_x", -1));
        assertEquals(41, Json.getInt(saved, "l2_y", -1));

        byte[] edit546b = new ByteWriter()
                .writeInt(546).writeInt(42).writeInt(43).writeInt(BARRACK).writeInt(1).writeInt(202)
                .toByteArray();
        assertEquals(1, process(player, 1, edit546b).processed());
        Map<String, Object> barrackJson = buildingJson(player, BARRACK);
        assertEquals(42, Json.getInt(barrackJson, "l1_x", -1));
        assertEquals(43, Json.getInt(barrackJson, "l1_y", -1));

        byte[] setActive = new ByteWriter().writeInt(567).writeInt(2).toByteArray();
        assertEquals(1, process(player, 1, setActive).processed());
        assertEquals(2, player.village().activeLayout());
        assertEquals(40, building(player, TH).x());
        assertEquals(41, building(player, TH).y());

        // Prompt-compatible 521 MoveMultipleBuildings layout.
        byte[] move521 = new ByteWriter()
                .writeInt(521).writeInt(1).writeInt(44).writeInt(45).writeInt(TH).writeInt(203)
                .toByteArray();
        assertEquals(1, process(player, 1, move521).processed());
        assertEquals(44, building(player, TH).x());
        assertEquals(45, building(player, TH).y());

        byte[] tick553 = new ByteWriter().writeInt(553).writeInt(0).writeInt(204).toByteArray();
        assertEquals(1, process(player, 1, tick553).processed());
    }

    @Test
    void heroCommandsUseAltarsAnd504SpeedUpFinishesUpgrade() {
        PlayerState player = newPlayer();

        int elixirBefore = player.account().elixir();
        byte[] upgrade527 = new ByteWriter()
                .writeInt(527).writeInt(ALTAR_BK).writeInt(300)
                .toByteArray();
        assertEquals(1, process(player, 1, upgrade527).processed());
        Building altar = building(player, ALTAR_BK);
        assertNotNull(altar);
        assertTrue(altar.isUpgradingHero());
        assertTrue(player.account().elixir() < elixirBefore);

        int gemsBefore = player.account().gems();
        byte[] speed504 = new ByteWriter()
                .writeInt(504).writeInt(ALTAR_BK).writeInt(301)
                .toByteArray();
        assertEquals(1, process(player, 1, speed504).processed());
        assertFalse(altar.isUpgradingHero());
        assertEquals(1, player.unitUpgradeLevel(1_000_022));
        assertTrue(player.account().gems() < gemsBefore);

        byte[] sleep529 = new ByteWriter()
                .writeInt(529).writeInt(ALTAR_AQ).writeByte(1).writeInt(302)
                .toByteArray();
        assertEquals(1, process(player, 1, sleep529).processed());
        Building queenAltar = building(player, ALTAR_AQ);
        assertNotNull(queenAltar);
        assertTrue(queenAltar.heroSleeping());
        assertTrue(Json.getBoolean(buildingJson(player, ALTAR_AQ), "sleeping", false));

        // Prompt-compatible 525 guard/sleep layout: building id + byte flag + tick.
        byte[] sleep525 = new ByteWriter()
                .writeInt(525).writeInt(ALTAR_AQ).writeByte(0).writeInt(303)
                .toByteArray();
        assertEquals(1, process(player, 1, sleep525).processed());
        assertFalse(queenAltar.heroSleeping());

        // 526 hero heal layout: building id + tick restores health to full.
        assertEquals(50, Json.getInt(buildingJson(player, ALTAR_AQ), "hero_health", -1));
        byte[] heal526 = new ByteWriter()
                .writeInt(526).writeInt(ALTAR_AQ).writeInt(304)
                .toByteArray();
        assertEquals(1, process(player, 1, heal526).processed());
        assertEquals(100, Json.getInt(buildingJson(player, ALTAR_AQ), "hero_health", -1));

        byte[] toggle572 = new ByteWriter()
                .writeInt(572).writeInt(ALTAR_AQ).writeByte(0).writeInt(305).writeInt(306)
                .toByteArray();
        assertEquals(1, process(player, 1, toggle572).processed());
        assertTrue(queenAltar.attackMode());

        // 528 speed up hero upgrade, 530 no-op, 531 cancel upgrade.
        byte[] upgrade527b = new ByteWriter()
                .writeInt(527).writeInt(ALTAR_AQ).writeInt(307)
                .toByteArray();
        assertEquals(1, process(player, 1, upgrade527b).processed());
        byte[] speed528 = new ByteWriter()
                .writeInt(528).writeInt(ALTAR_AQ).writeInt(308)
                .toByteArray();
        assertEquals(1, process(player, 1, speed528).processed());
        assertEquals(1, player.unitUpgradeLevel(1_000_025));

        byte[] upgrade527c = new ByteWriter()
                .writeInt(527).writeInt(ALTAR_AQ).writeInt(309)
                .toByteArray();
        assertEquals(1, process(player, 1, upgrade527c).processed());
        byte[] cancel531 = new ByteWriter()
                .writeInt(531).writeInt(ALTAR_AQ).writeInt(310)
                .toByteArray();
        assertEquals(1, process(player, 1, cancel531).processed());
        assertFalse(queenAltar.isUpgradingHero());

        // C# 8.709.16 SpeedUpHeroHealthCommand (530) only decodes two ints and has no Process();
        // it must not heal or change hero/village state.
        queenAltar.setHeroHealthValue(50);
        byte[] noop530 = new ByteWriter()
                .writeInt(530).writeInt(ALTAR_AQ).writeInt(311)
                .toByteArray();
        assertEquals(1, process(player, 1, noop530).processed());
        assertEquals(50, queenAltar.heroHealth());
    }

    @Test
    void realLog518EmbeddedCommandAndAll5xxBatchStayAligned() {
        PlayerState player = newPlayer();

        // Real server.log frame: top-level 500 + 41-byte 518 with embedded 500.
        byte[] realLog = new ByteWriter()
                .writeInt(500).writeInt(16).writeInt(17).writeInt(1_000_022).writeUInt(1933)
                .writeInt(518).writeInt(7500).writeInt(3_000_003)
                .writeInt(0).writeByte(1) // Unknown1=0, embedded=true
                .writeInt(500).writeInt(16).writeInt(17).writeInt(1_000_022).writeUInt(0xFFFFFFFFL)
                .writeInt(1971) // final 518 tick
                .toByteArray();
        CommandDispatcher.Result logResult = process(player, 2, realLog);
        assertEquals(2, logResult.processed(), "real embedded 518 must consume embedded command and tick");
        assertFalse(logResult.ownHomeDataRequested());

        // Batch every 5xx command with exact C#/Commands payload lengths (plus final sentinel).
        List<byte[]> cmds = new ArrayList<>();
        cmds.add(words(500, 10, 11, 1_000_004, 0));
        cmds.add(words(501, 12, 13, TH, 0));
        cmds.add(concat(ints(502, TH), bytes((byte) 0), ints(0)));
        cmds.add(words(503, TH, 0));
        cmds.add(words(504, TH, 0));
        cmds.add(words(505, TH, 0));
        cmds.add(words(506, TH, 0));
        cmds.add(words(507, 1, 0));
        cmds.add(words(508, BARRACK, 0, 4_000_000, 1, 0, 400));
        cmds.add(words(509, BARRACK, 0, 4_000_000, 1, 0, 0));
        cmds.add(words(510, 1, 1, 12_000_000, 0));
        cmds.add(concat(ints(511, 0), bytes((byte) 0), str("hi"), str("")));
        cmds.add(words(512, 2, 2, 18_000_000, 0));
        cmds.add(concat(ints(513, BARRACK), bytes((byte) 0), ints(401)));
        cmds.add(words(514, 1, 0));
        cmds.add(words(515, 1, TRAP, 402));
        cmds.add(words(516, LAB, 0, 4_000_000, 403));
        cmds.add(words(517, LAB, 404));
        cmds.add(concat(ints(518, 1, 3_000_001), ints(0), bytes((byte) 0), ints(405)));
        cmds.add(words(519, 1, 406));
        cmds.add(words(520, 500_000_999, 0));
        cmds.add(concat(ints(521, 10), bytes((byte) 0)));
        cmds.add(words(522, 20_000_000, 407));
        cmds.add(words(523, 1, 0));
        cmds.add(concat(words(524, ALTAR_AQ), bytes((byte) 0), ints(408, 409)));
        cmds.add(words(525, 1, DEFENSE, 410));
        cmds.add(words(526, 1, BARRACK));
        cmds.add(words(527, ALTAR_BK, 411));
        cmds.add(words(528, ALTAR_BK, 412));
        cmds.add(concat(ints(529, ALTAR_BK), bytes((byte) 1), ints(413)));
        cmds.add(words(530, ALTAR_BK, 414));
        cmds.add(words(531, ALTAR_BK, 415));
        cmds.add(words(532, 0, 0, 0, 0));
        cmds.add(words(533, 1, 31, 32, TH, 416));
        cmds.add(words(534, 417));
        cmds.add(concat(ints(537), str("mail"), ints(418)));
        cmds.add(ints(538));
        cmds.add(words(539, 1, 2));
        cmds.add(concat(ints(540, 0), bytes((byte) 0), str(""), str("")));
        cmds.add(ints(542));
        cmds.add(concat(ints(543), longs(900_001L), bytes((byte) 0), str("kick"), ints(419)));
        cmds.add(words(544, 1, DEFENSE, 420));
        cmds.add(words(545, 1, TRAP, 421));
        cmds.add(words(546, 33, 34, TH, 1, 422));
        cmds.add(concat(ints(548, 0, 0, 20_000), bytes((byte) 0)));
        cmds.add(concat(ints(549), bytes((byte) 0), ints(1, TH, 423)));
        cmds.add(words(550, 0));
        cmds.add(concat(ints(552, 0, 0, 20_000), bytes((byte) 0)));
        cmds.add(words(553, 0, 424));
        cmds.add(words(554, TH, 0, 425));
        cmds.add(words(556, 1, 1, 1, 0));
        cmds.add(words(558, 0, 0));
        cmds.add(words(559, 0, 426));
        cmds.add(words(560, 427));
        cmds.add(words(563, 428));
        cmds.add(words(567, 0));
        cmds.add(words(568, 429, 1, 2));
        cmds.add(words(569, 0, 0));
        cmds.add(words(570, 0, 430));
        cmds.add(ints(571));
        cmds.add(concat(words(572, ALTAR_BK), bytes((byte) 0), ints(431, 432)));
        cmds.add(words(573, 0, 433));
        cmds.add(concat(ints(574), str("challenge"), bytes((byte) 0)));
        cmds.add(words(577, TH, BARRACK, 434));
        cmds.add(words(579, 435, 0, 0));
        cmds.add(concat(ints(584), longs(436L)));
        cmds.add(words(585, 0, 0, 0, 0, 437));
        cmds.add(concat(ints(586, 0), str("qt"), ints(438)));
        cmds.add(words(590, 0, 439));
        // 604 has no mandatory battle action here; include sentinel 539 to verify alignment.
        cmds.add(words(539, 1, 2));

        ByteWriter all = new ByteWriter();
        for (byte[] cmd : cmds) {
            all.writeBytes(cmd);
        }
        CommandDispatcher.Result batch = process(player, cmds.size(), all.toByteArray());
        assertEquals(cmds.size(), batch.processed(),
                "all 5xx commands must consume their exact payload and not stop the batch");
    }

    private static byte[] words(int... values) {
        ByteWriter w = new ByteWriter();
        for (int value : values) {
            w.writeInt(value);
        }
        return w.toByteArray();
    }

    private static byte[] ints(int... values) {
        return words(values);
    }

    private static byte[] longs(long... values) {
        ByteWriter w = new ByteWriter();
        for (long value : values) {
            w.writeLong(value);
        }
        return w.toByteArray();
    }

    private static byte[] bytes(byte... values) {
        ByteWriter w = new ByteWriter();
        for (byte value : values) {
            w.writeByte(value);
        }
        return w.toByteArray();
    }

    private static byte[] str(String value) {
        ByteWriter w = new ByteWriter();
        w.writeString(value);
        return w.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteWriter w = new ByteWriter();
        for (byte[] part : parts) {
            w.writeBytes(part);
        }
        return w.toByteArray();
    }
}

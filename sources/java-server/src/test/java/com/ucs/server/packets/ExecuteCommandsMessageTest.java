package com.ucs.server.packets;

import com.ucs.server.data.GameData;
import com.ucs.server.game.BattleSession;
import com.ucs.server.game.Building;
import com.ucs.server.game.CommandDispatcher;
import com.ucs.server.game.Deco;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecuteCommandsMessageTest {

    private static final long START = 1_800_000_000L;

    private static final String VILLAGE_JSON = """
            {
              "exp_ver": 1,
              "active_layout": 0,
              "buildings": [
                {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                {"data":1000015,"id":500000001,"lvl":0,"x":1,"y":1},
                {"data":1000015,"id":500000002,"lvl":0,"x":2,"y":1},
                {"data":1000004,"id":500000010,"lvl":0,"x":5,"y":5,"res_time":3600},
                {"data":1000008,"id":500000020,"lvl":0,"x":8,"y":8}
              ],
              "obstacles": [{"data":8000000,"id":503000000,"x":30,"y":30}],
              "traps": [],
              "decos": [{"data":18000033,"id":506000000,"x":35,"y":45}],
              "respawnVars": {"respawnSeed":1,"obstacleClearCounter":0}
            }
            """;

    private MutableClock clock;
    private PlayerState player;

    private void setUp() {
        clock = new MutableClock(START);
        Account account = Account.starter(7L, "token", "EN")
                .withResources(10_000, 10_000, 2_000)
                .withGems(15_000);
        player = PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);
    }

    private static byte[] frame(int clientTick, int checksum, int count, byte[] commandBytes) {
        return new ByteWriter()
                .writeInt(clientTick)
                .writeInt(checksum)
                .writeInt(count)
                .writeBytes(commandBytes)
                .toByteArray();
    }

    @Test
    void decreaseShield573Real13ByteDumpKeepsSearchOpponent700Aligned() {
        setUp();
        // Verbatim 29-byte real log batch:
        // 573 (13 bytes): 0000023d | 00000002 | 01 | 000000e7
        // 700 (16 bytes): 000002bc | 00000000 | 00000000 | 00000123
        byte[] commands = HexFormat.of().parseHex(
                "0000023d" + "00000002" + "01" + "000000e7"
                        + "000002bc" + "00000000" + "00000000" + "00000123");
        assertEquals(29, commands.length);
        BattleSession battle = new BattleSession(player);

        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(55, 0, 2, commands)), player, battle);

        assertEquals(2, result.processed(), "700 SearchOpponent must parse after 13-byte 573");
        assertTrue(battle.isActive(), "searchOpponent starts the multiplayer battle session");
        assertNotNull(battle.takeFoundOpponent(), "700 must produce a target for 24107");
    }

    @Test
    void buyBuilding500BombTowerWritesConstTAndCombatComponentFields() {
        setUp();
        player.replaceAccount(player.account().withResources(5_000_000, 10_000_000, 2_000));
        byte[] commands = new ByteWriter()
                .writeInt(500).writeInt(38).writeInt(7).writeInt(1000032).writeUInt(0)
                .writeInt(500).writeInt(10).writeInt(10).writeInt(1000030).writeUInt(0)
                .toByteArray();

        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(10, 0, 2, commands)), player);

        assertEquals(2, result.processed());
        assertTrue(result.immediateSaveRequested(), "500 must be persisted immediately");
        // Bomb Tower costs 2,000,000 gold and builds for 4 days; Grand Warden altar costs
        // 6,000,000 elixir and has 0 build time, so it finishes immediately at lvl 0.
        assertEquals(3_000_000, player.account().gold());
        assertEquals(4_000_000, player.account().elixir());

        String json = player.village().toJson();
        Map<String, Object> bombTower = findBuildingJson(json, 500000021);
        assertEquals(1000032, Json.getInt(bombTower, "data", -1));
        assertEquals(-1, Json.getInt(bombTower, "lvl", 99));
        assertEquals(4 * 86_400, Json.getInt(bombTower, "const_t", -1));
        assertEquals(0, Json.getInt(bombTower, "ammo", -1));
        assertEquals(false, bombTower.get("attack_mode"));
        assertEquals(false, bombTower.get("attack_mode_war"));
        assertEquals(false, bombTower.get("attack_mode_draft"));
        assertEquals(0, Json.getInt(bombTower, "aim_angle", -1));
        assertEquals(0, Json.getInt(bombTower, "aim_angle_war", -1));

        Map<String, Object> zeroTimeBuilding = findBuildingJson(json, 500000022);
        assertEquals(1000030, Json.getInt(zeroTimeBuilding, "data", -1));
        assertEquals(0, Json.getInt(zeroTimeBuilding, "lvl", -1));
        assertFalse(zeroTimeBuilding.containsKey("const_t"),
                "0-second construction finishes immediately without const_t");
    }

    private static Map<String, Object> findBuildingJson(String villageJson, int id) {
        Map<String, Object> root = Json.parseObject(villageJson);
        for (Object element : Json.getArray(root, "buildings")) {
            Map<String, Object> map = Json.asObject(element);
            if (Json.getInt(map, "id", -1) == id) {
                return map;
            }
        }
        throw new AssertionError("building not found: " + id);
    }

    @Test
    void decodesAndProcessesEmptyFiveSecondTickWithoutSubcommands() {
        setUp();
        byte[] payload = frame(12345, 0, 0, new byte[0]);

        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(payload);

        assertEquals(12345, decoded.clientTick());
        assertEquals(0, decoded.checksum());
        assertEquals(0, decoded.count());
        assertEquals(0, decoded.commandsData().length);

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);
        assertEquals(0, result.requested());
        assertEquals(0, result.processed());
        assertEquals(10_000, player.account().gold());
        assertEquals(5, player.village().buildings().size());
        assertEquals(START, player.village().lastTickSaved());

        // Count = -1 is also treated as an idle tick, as in C# (loop condition Count > -1).
        ExecuteCommandsMessage.Decoded idle = ExecuteCommandsMessage.decode(frame(12350, 0, -1, new byte[0]));
        assertEquals(-1, idle.count());
        assertEquals(0, CommandDispatcher.process(idle, player).processed());
    }

    @Test
    void decodesTruncatedOrEmptyHeaderAsIdleTick() {
        setUp();
        ExecuteCommandsMessage.Decoded empty = ExecuteCommandsMessage.decode(new byte[0]);
        assertEquals(0, empty.clientTick());
        assertEquals(0, empty.checksum());
        assertEquals(0, empty.count());
        assertEquals(0, empty.commandsData().length);
        assertEquals(0, CommandDispatcher.process(empty, player).processed());

        // Missing Count word is tolerated and treated as 0.
        byte[] shortHeader = new ByteWriter().writeInt(99).writeInt(1).toByteArray();
        ExecuteCommandsMessage.Decoded shortDecoded = ExecuteCommandsMessage.decode(shortHeader);
        assertEquals(99, shortDecoded.clientTick());
        assertEquals(0, shortDecoded.count());
        assertEquals(0, CommandDispatcher.process(shortDecoded, player).processed());
    }

    @Test
    void processesMoveAndCollectCommandsFromOne14102Packet() {
        setUp();
        byte[] commands = new ByteWriter()
                .writeInt(501) // MoveBuilding(x=12, y=13, id=500000010)
                .writeInt(12).writeInt(13).writeInt(500000010).writeUInt(0)
                .writeInt(506) // CollectResources(buildingId=500000010)
                .writeInt(500000010).writeUInt(0)
                .toByteArray();
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(555, 777, 2, commands));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(2, result.requested());
        assertEquals(2, result.processed());
        Building mine = player.village().buildings().stream()
                .filter(building -> building.id() == 500000010)
                .findFirst().orElseThrow();
        assertEquals(12, mine.x());
        assertEquals(13, mine.y());
        assertEquals(10_300, player.account().gold(), "2000 base + 300 accumulated in Gold Mine");
    }

    @Test
    void processesBuyUpgradeSpeedUpMoveMultipleClearAndDecoCommands() {
        setUp();
        int newMineId = 500000021;
        byte[] commands = new ByteWriter()
                .writeInt(500) // BuyBuilding x=10 y=11 data=1000004 (Gold Mine, 150 elixir)
                .writeInt(10).writeInt(11).writeInt(1000004).writeUInt(0)
                .writeInt(502) // UpgradeBuilding Cannon id=500000020 with elixir flag=1
                .writeInt(500000020).writeByte(1).writeUInt(0)
                .writeInt(504) // SpeedUpConstruction Cannon
                .writeInt(500000020).writeInt(0)
                .writeInt(533) // MoveMultipleBuildings: deco + new mine + worker
                .writeInt(3)
                .writeInt(3).writeInt(4).writeInt(506000000)
                .writeInt(15).writeInt(16).writeInt(newMineId)
                .writeInt(7).writeInt(8).writeInt(500000001)
                .writeInt(0)
                .writeInt(512) // BuyDeco Torch (18000001) at 11,12 (500 elixir)
                .writeInt(11).writeInt(12).writeInt(18000001).writeUInt(0)
                .writeInt(507) // ClearObstacle Pine Tree (2000 elixir)
                .writeInt(503000000).writeUInt(123)
                .writeInt(553) // ClientServerTick no-op
                .writeInt(0).writeInt(600)
                .toByteArray();

        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(600, 1, 7, commands));
        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(7, result.processed());
        assertEquals(10_000 - 150 - 1000 - 500 - 2000, player.account().elixir(),
                "Gold Mine 150 + Cannon upgrade 1000 + Torch 500 + Pine Tree 2000");
        assertEquals(10_000, player.account().gold());

        Building cannon = player.village().buildings().stream()
                .filter(building -> building.id() == 500000020)
                .findFirst().orElseThrow();
        assertFalse(cannon.isConstructing(), "speed-up finished the Cannon upgrade");
        assertEquals(1, cannon.level());

        Building mine = player.village().buildings().stream()
                .filter(building -> building.id() == newMineId)
                .findFirst().orElseThrow();
        assertEquals(15, mine.x());
        assertEquals(16, mine.y());
        assertTrue(mine.isConstructing());

        Deco deco = player.village().decos().get(0);
        assertEquals(3, deco.x());
        assertEquals(4, deco.y());
        assertEquals(506000001, player.village().decos().get(1).id());
        assertTrue(player.village().obstacles().get(0).isClearing());
        assertEquals(0, player.village().freeWorkers(),
                "new mine + obstacle occupy both builders (Cannon speed-up released its builder)");
    }

    @Test
    void processes539NewsSeenAndContinuesWithFollowingCommand() {
        setUp();
        byte[] commands = new ByteWriter()
                .writeInt(539) // NewsSeenCommand: two int32 fields
                .writeInt(123).writeInt(456)
                .writeInt(506) // CollectResources from Gold Mine
                .writeInt(500000010).writeUInt(0)
                .toByteArray();
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(10, 0, 2, commands));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(2, result.requested());
        assertEquals(2, result.processed(), "539 must be consumed so command 2/2 is still parsed");
        assertEquals(10_300, player.account().gold());
    }

    @Test
    void parsesSystemBackgroundCommandsWithoutBreakingFollowingCommand() {
        setUp();
        byte[] commands = new ByteWriter()
                .writeInt(519).writeUInt(21000001).writeUInt(600)          // MissionProgress
                .writeInt(529).writeInt(500000000).writeByte(0).writeUInt(600) // ToggleHeroSleep
                .writeInt(532).writeInt(1).writeInt(2).writeInt(3).writeInt(4) // NewShopItemsSeen
                .writeInt(553).writeInt(0).writeInt(600)                   // ClientServerTick
                .writeInt(567).writeInt(0)                                 // SetActiveVillageLayout
                .writeInt(590).writeInt(1).writeInt(600)                   // EventsSeen
                .writeInt(521).writeInt(3).writeByte(1)                    // FreeWorker + embedded 553
                    .writeInt(553).writeInt(0).writeInt(600)
                .writeInt(526).writeInt(1).writeInt(500000010)             // BoostBuilding
                .writeInt(539).writeInt(1).writeInt(2)                     // NewsSeen
                .writeInt(501).writeInt(20).writeInt(21)                   // MoveBuilding Town Hall
                    .writeInt(500000000).writeUInt(0)
                .toByteArray();
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(600, 0, 10, commands));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(10, result.requested());
        assertEquals(10, result.processed());
        Building townHall = player.village().buildings().stream()
                .filter(building -> building.id() == 500000000)
                .findFirst().orElseThrow();
        assertEquals(20, townHall.x());
        assertEquals(21, townHall.y());
    }

    @Test
    void parsesLoadTurret525AndUnknownCommand579WithoutBreakingFollowingCommands() {
        setUp();
        byte[] commands = new ByteWriter()
                .writeInt(579) // UnknownCommand: Tick + Data reference + row index
                .writeInt(123).writeInt(0).writeInt(1)
                .writeInt(525) // LoadTurret: uint32 count=1, buildingId, unknown2
                .writeUInt(1).writeInt(500000020).writeUInt(0)
                .writeInt(539).writeInt(1).writeInt(2)
                .writeInt(501).writeInt(17).writeInt(18).writeInt(500000000).writeUInt(0)
                .toByteArray();
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(800, 0, 4, commands));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(4, result.requested());
        assertEquals(4, result.processed());
        Building townHall = player.village().buildings().stream()
                .filter(building -> building.id() == 500000000)
                .findFirst().orElseThrow();
        assertEquals(17, townHall.x());
        assertEquals(18, townHall.y());
    }

    @Test
    void loadTurret525RefillsAmmoAndDeductsElixir() {
        String villageWithBow = """
                {"buildings":[{"data":1000021,"id":500000030,"lvl":0,"x":5,"y":5,"ammo":0}],
                 "obstacles":[],"traps":[],"decos":[]}
                """;
        Account rich = Account.starter(7L, "token", "EN")
                .withResources(10_000, 100_000, 2_000)
                .withGems(15_000);
        PlayerState player = PlayerState.starter(rich, villageWithBow, GameData.getDefault(),
                new MutableClock(START));

        byte[] commands = new ByteWriter()
                .writeInt(525).writeUInt(1).writeInt(500000030).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, 0, 1, commands)), player);

        assertEquals(1, result.processed());
        Building bow = player.village().buildings().get(0);
        assertEquals(1500, bow.ammo());
        assertEquals(100_000 - 18_000, player.account().elixir(), "Bow lvl 0 reload costs 18000 elixir");
        assertTrue(player.village().toJson().contains("\"ammo\":1500"));
    }

    @Test
    void upgradeMultipleBuildings549UpgradesAllListedBuildings() {
        setUp();
        byte[] commands = new ByteWriter()
                .writeInt(549)
                .writeByte(0)      // do not force elixir
                .writeInt(1)       // building count
                .writeInt(500000010)
                .writeInt(0)       // trailing unknown
                .toByteArray();
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(700, 0, 1, commands));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(1, result.processed());
        assertEquals(9_700, player.account().elixir(), "Gold Mine level 1 costs 300 elixir");
        Building mine = player.village().buildings().stream()
                .filter(building -> building.id() == 500000010)
                .findFirst().orElseThrow();
        assertTrue(mine.isConstructing());
        assertEquals(1, player.village().freeWorkers());
    }

    @Test
    void claimAchievement523InMiddleOfBatchGrantsRewardOnceAndContinues() {
        setUp();
        GameData.AchievementData achievement = GameData.getDefault().achievement(23_000_000);
        assertNotNull(achievement, "first achievements.csv row must be loaded as 23000000");
        assertEquals(2, achievement.diamondReward());
        assertEquals(10, achievement.expReward());
        int gemsBefore = player.account().gems();
        int expBefore = player.account().experience();

        byte[] commands = new ByteWriter()
                .writeInt(539).writeInt(1).writeInt(2)
                .writeInt(523).writeInt(23_000_000).writeUInt(0)
                .writeInt(501).writeInt(11).writeInt(12).writeInt(500000000).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, 0, 3, commands)), player);

        assertEquals(3, result.requested());
        assertEquals(3, result.processed(), "523 must not stop parsing the rest of the batch");
        assertTrue(result.immediateSaveRequested());
        assertEquals(gemsBefore + 2, player.account().gems());
        assertEquals(expBefore + 10, player.account().experience());
        assertTrue(player.isAchievementClaimed(23_000_000));
        Building townHall = player.village().buildings().stream()
                .filter(building -> building.id() == 500000000)
                .findFirst().orElseThrow();
        assertEquals(11, townHall.x());
        assertEquals(12, townHall.y());

        // Duplicate claim is idempotent and still processed without breaking the stream.
        byte[] duplicate = new ByteWriter().writeInt(523).writeInt(23_000_000).writeUInt(0).toByteArray();
        CommandDispatcher.Result second = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(2, 0, 1, duplicate)), player);
        assertEquals(1, second.processed());
        assertEquals(gemsBefore + 2, player.account().gems());
        assertEquals(expBefore + 10, player.account().experience());
    }

    @Test
    void sellBuilding503SellsDecoAndTrapInMiddleOfBatchAndContinues() {
        String village = """
                {
                  "exp_ver": 1,
                  "active_layout": 0,
                  "buildings": [
                    {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20}
                  ],
                  "obstacles": [],
                  "traps": [{"data":12000000,"id":504000000,"lvl":0,"x":5,"y":5}],
                  "decos": [{"data":18000001,"id":506000000,"x":35,"y":45}]
                }
                """;
        Account account = Account.starter(7L, "token", "EN")
                .withResources(1000, 1000, 0)
                .withGems(100);
        PlayerState seller = PlayerState.starter(account, village, GameData.getDefault(),
                new MutableClock(START));

        byte[] commands = new ByteWriter()
                .writeInt(539).writeInt(1).writeInt(2)
                .writeInt(503).writeInt(506000000).writeUInt(0) // Torch deco: 500 elixir -> 50 elixir
                .writeInt(503).writeInt(504000000).writeUInt(0) // Mine trap lvl0: 400 gold -> 80 gold
                .writeInt(501).writeInt(11).writeInt(12).writeInt(500000000).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, 0, 4, commands)), seller);

        assertEquals(4, result.requested());
        assertEquals(4, result.processed(), "503 must not stop parsing the rest of the batch");
        assertTrue(result.immediateSaveRequested());
        assertTrue(seller.village().decos().isEmpty(), "sold decoration is removed");
        assertTrue(seller.village().traps().isEmpty(), "sold trap is removed");
        assertEquals(1080, seller.account().gold(), "Mine sell price 80 gold");
        assertEquals(1050, seller.account().elixir(), "Torch sell price 50 elixir");
        assertEquals(100, seller.account().gems());
        Building townHall = seller.village().buildings().stream()
                .filter(building -> building.id() == 500000000)
                .findFirst().orElseThrow();
        assertEquals(11, townHall.x());
        assertEquals(12, townHall.y());
    }

    @Test
    void speedUpTraining513InMiddleOfBatchCompletesTroopsAndChargesGems() {
        String village = """
                {
                  "exp_ver": 1,
                  "active_layout": 0,
                  "buildings": [
                    {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                    {"data":1000006,"id":500000010,"lvl":0,"x":5,"y":5,"unit_prod":{"unit_type":0}},
                    {"data":1000000,"id":500000002,"lvl":0,"x":10,"y":10,"units":[]},
                    {"data":1000020,"id":500000109,"lvl":0,"x":15,"y":15,"units":[],"unit_prod":{"unit_type":1}}
                  ],
                  "obstacles": [],
                  "traps": [],
                  "decos": []
                }
                """;
        Account account = Account.starter(7L, "token", "EN")
                .withResources(10_000, 50_000, 2_000)
                .withGems(15_000);
        PlayerState trainer = PlayerState.starter(account, village, GameData.getDefault(),
                new MutableClock(START));

        byte[] commands = new ByteWriter()
                .writeInt(508).writeInt(500000010).writeUInt(0).writeInt(4000000)
                .writeInt(2).writeUInt(0).writeInt(600)
                .writeInt(513).writeInt(500000010).writeByte(0).writeInt(0)
                .writeInt(501).writeInt(11).writeInt(12).writeInt(500000000).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, 0, 3, commands)), trainer);

        assertEquals(3, result.requested());
        assertEquals(3, result.processed(), "513 must not stop parsing the rest of the batch");
        assertTrue(result.immediateSaveRequested());
        assertEquals(2, trainer.unitCount(4_000_000), "513 puts trained troops into the army immediately");
        assertTrue(trainer.village().buildings().stream()
                .filter(building -> building.id() == 500000010)
                .findFirst().orElseThrow().productionQueue().isEmpty());
        // Remaining 39s * 4 = 156s -> GetSpeedUpCost(156) = round(19*96/3540)+1 = 2 gems.
        assertEquals(14_998, trainer.account().gems(), "39 remaining seconds * 4 cost 2 gems");
        assertEquals(50_000 - 50, trainer.account().elixir());
        Building townHall = trainer.village().buildings().stream()
                .filter(building -> building.id() == 500000000)
                .findFirst().orElseThrow();
        assertEquals(11, townHall.x());
        assertEquals(12, townHall.y());

        // Spells branch (bool spells = 1).
        assertTrue(trainer.village().trainUnit(500000109, 26_000_000, 1));
        int gemsBeforeSpell = trainer.account().gems();
        byte[] spellSpeedUp = new ByteWriter()
                .writeInt(513).writeInt(500000109).writeByte(1).writeInt(0)
                .toByteArray();
        CommandDispatcher.Result spellResult = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(2, 0, 1, spellSpeedUp)), trainer);
        assertEquals(1, spellResult.processed());
        assertEquals(1, trainer.spellCount(26_000_000));
        assertTrue(trainer.village().buildings().stream()
                .filter(building -> building.id() == 500000109)
                .findFirst().orElseThrow().productionQueue().isEmpty());
        assertTrue(trainer.account().gems() < gemsBeforeSpell);
    }

    @Test
    void cancelConstruction505RefundsHalfAndRemovesNewBuilding() {
        setUp();
        byte[] buy = new ByteWriter()
                .writeInt(500).writeInt(10).writeInt(11).writeInt(1000004).writeUInt(0)
                .toByteArray();
        CommandDispatcher.process(ExecuteCommandsMessage.decode(frame(1, 0, 1, buy)), player);
        int newBuildingId = 500000021;
        Building mine = player.village().buildings().stream()
                .filter(building -> building.id() == newBuildingId)
                .findFirst().orElseThrow();
        assertTrue(mine.isConstructing());
        assertEquals(1, player.village().freeWorkers());
        int elixirAfterBuy = player.account().elixir();

        byte[] cancel = new ByteWriter()
                .writeInt(505).writeInt(newBuildingId).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(2, 0, 1, cancel)), player);

        assertEquals(1, result.processed());
        assertTrue(result.immediateSaveRequested());
        assertTrue(player.village().buildings().stream()
                .noneMatch(building -> building.id() == newBuildingId));
        assertEquals(2, player.village().freeWorkers(), "builder is released on cancel");
        assertEquals(elixirAfterBuy + 75, player.account().elixir(), "150 elixir cost refunds 50%");
    }

    @Test
    void buyResources518TickOneRequestsOwnHomeAndProcessesFollowingCommands() {
        setUp();
        // 17-byte 518: count, resourceId, embedded=0, int32 tick=1 (C# field named Unknown1).
        byte[] commands = new ByteWriter()
                .writeInt(518).writeInt(500).writeInt(3000001).writeByte(0).writeInt(1)
                .writeInt(539).writeInt(1).writeInt(2)
                .writeInt(501).writeInt(11).writeInt(12).writeInt(500000000).writeUInt(0)
                .toByteArray();
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(1, 0, 3, commands));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(3, result.processed(), "518 must not stop parsing the rest of the batch");
        assertTrue(result.ownHomeDataRequested(), "C# sends OwnHomeData when the last int32 == 1");
        assertEquals(10_500, player.account().gold(), "500 gold bought with gems");
        assertEquals(14_997, player.account().gems(), "500 gold costs 3 gems (1000->5, 100->1)");
        Building townHall = player.village().buildings().stream()
                .filter(building -> building.id() == 500000000)
                .findFirst().orElseThrow();
        assertEquals(11, townHall.x());
        assertEquals(12, townHall.y());
    }

    @Test
    void buyResources518Real17ByteLogDumpWithMove501KeepsBatchAligned() {
        clock = new MutableClock(START);
        String village = """
                {
                  "exp_ver": 1,
                  "active_layout": 0,
                  "buildings": [
                    {"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20},
                    {"data":1000015,"id":500000001,"lvl":0,"x":1,"y":1},
                    {"data":1000008,"id":500000172,"lvl":0,"x":37,"y":11}
                  ],
                  "obstacles": [],
                  "traps": [],
                  "decos": []
                }
                """;
        // Server gold is 10 higher than the client's local balance (198,357 vs 198,347):
        // the client asks for 9,801,653, the server's unused cap is 9,801,643.
        Account account = Account.starter(7L, "token", "EN")
                .withResources(198_357, 2_953, 3_582)
                .withGems(15_107);
        player = PlayerState.starter(account, village, GameData.getDefault(), clock);

        // Verbatim commandsData from real log CTick=1230 (0x04ce):
        // 518: id | count=9801653 (0x00958fb5) | resourceId=3000001 Gold | embedded=0 | tick=1130 (0x46a)
        // 501: id | x=36 | y=12 | buildingId=500000172 (0x1dcd65ac) | tick=1166 (0x48e)
        String hex = "00000206" + "00958fb5" + "002dc6c1" + "00" + "0000046a"
                + "000001f5" + "00000024" + "0000000c" + "1dcd65ac" + "0000048e";
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(
                frame(1230, 0, 2, HexFormat.of().parseHex(hex)));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(2, result.processed(), "501 after the exact 17-byte 518 must parse");
        assertFalse(result.ownHomeDataRequested(), "tick=1130 is not the C# tick==1 branch");
        assertEquals(10_000_000, player.account().gold(), "purchase clamped to unused cap and fills storage");
        assertEquals(15_107 - 2_947, player.account().gems(), "9,801,653 gold costs 2,947 gems");
        Building moved = player.village().buildings().stream()
                .filter(building -> building.id() == 500000172).findFirst().orElseThrow();
        assertEquals(36, moved.x(), "501 MoveBuilding must execute after 518");
        assertEquals(12, moved.y());
    }

    @Test
    void buyResources518RealLogDumpsForElixirAndDarkElixirClampAndChargeGems() {
        clock = new MutableClock(START);
        Account elixirAccount = Account.starter(7L, "token", "EN")
                .withResources(0, 2_953, 0)
                .withGems(15_107);
        player = PlayerState.starter(elixirAccount, VILLAGE_JSON, GameData.getDefault(), clock);

        // Verbatim real dump CTick=1496 (0x05d8):
        // 518 | count=9997054 (0x00988afe) | resourceId=3000002 Elixir | embedded=0 | tick=1433 (0x599)
        String elixirHex = "00000206" + "00988afe" + "002dc6c2" + "00" + "00000599";
        CommandDispatcher.Result elixirResult = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1496, 0, 1, HexFormat.of().parseHex(elixirHex))), player);
        assertEquals(1, elixirResult.processed());
        assertFalse(elixirResult.ownHomeDataRequested());
        // unused cap = 10,000,000 - 2,953 = 9,997,047, requested 9,997,054 -> clamp by 7.
        assertEquals(10_000_000, player.account().elixir());
        assertEquals(15_107 - 2_999, player.account().gems(), "9,997,054 elixir costs 2,999 gems");

        Account darkAccount = Account.starter(7L, "token", "EN")
                .withResources(0, 0, 3_582)
                .withGems(15_107);
        player = PlayerState.starter(darkAccount, VILLAGE_JSON, GameData.getDefault(), clock);

        // Verbatim real dump CTick=1763 (0x06e3):
        // 518 | count=196418 (0x0002ff42) | resourceId=3000003 DarkElixir | embedded=0 | tick=1700 (0x6a4)
        String darkHex = "00000206" + "0002ff42" + "002dc6c3" + "00" + "000006a4";
        CommandDispatcher.Result darkResult = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1763, 0, 1, HexFormat.of().parseHex(darkHex))), player);
        assertEquals(1, darkResult.processed());
        assertFalse(darkResult.ownHomeDataRequested());
        assertEquals(200_000, player.account().darkElixir());
        assertEquals(15_107 - 5_571, player.account().gems(), "196,418 dark elixir costs 5,571 gems");
    }

    @Test
    void buyResources518EmbeddedCommandRunsAfterPurchaseAndReadsTickAfterIt() {
        clock = new MutableClock(START);
        Account account = Account.starter(7L, "token", "EN")
                .withResources(10_000, 500, 2_000)
                .withGems(15_000);
        player = PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);

        // 518 embedded=true: count, resourceId, byte 1, embedded 502, then 518 int32 tick.
        // Cannon upgrade costs 1000 elixir, but we only have 500; buying 600 Elixir for 3 gems
        // makes the embedded upgrade affordable.
        byte[] commands = new ByteWriter()
                .writeInt(518).writeInt(600).writeInt(3000002).writeByte(1)
                .writeInt(502).writeInt(500000020).writeByte(1).writeInt(0)
                .writeInt(1234) // 518 tick after the embedded command
                .writeInt(501).writeInt(11).writeInt(12).writeInt(500000000).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, 0, 2, commands)), player);

        assertEquals(2, result.processed(), "501 after embedded 518 must stay aligned");
        assertFalse(result.ownHomeDataRequested());
        assertEquals(15_000 - 3, player.account().gems(), "600 Elixir costs 3 gems");
        assertEquals(500 + 600 - 1_000, player.account().elixir());
        Building cannon = player.village().buildings().stream()
                .filter(building -> building.id() == 500000020).findFirst().orElseThrow();
        assertTrue(cannon.isConstructing(), "embedded 502 executes after 518 bought resources");
        Building townHall = player.village().buildings().stream()
                .filter(building -> building.id() == 500000000).findFirst().orElseThrow();
        assertEquals(11, townHall.x());
        assertEquals(12, townHall.y());
    }

    @Test
    void buyResources518EmbeddedBuyBuilding500UsesPurchasedResources() {
        clock = new MutableClock(START);
        Account account = Account.starter(7L, "token", "EN")
                .withResources(10_000, 100, 2_000)
                .withGems(15_000);
        player = PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);

        // Shop-style 518 wrapping 500 BuyBuilding: buy 100 Elixir (1 gem), then place a
        // 150-elixir Gold Mine; the 518 tick follows the embedded command.
        byte[] commands = new ByteWriter()
                .writeInt(518).writeInt(100).writeInt(3000002).writeByte(1)
                .writeInt(500).writeInt(10).writeInt(11).writeInt(1000004).writeUInt(0)
                .writeInt(1234) // 518 tick
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, 0, 1, commands)), player);

        assertEquals(1, result.processed());
        assertFalse(result.ownHomeDataRequested());
        assertEquals(14_999, player.account().gems(), "100 Elixir costs 1 gem");
        assertEquals(100 + 100 - 150, player.account().elixir());
        assertEquals(6, player.village().buildings().size());
        assertEquals(1, player.village().freeWorkers());
        Building built = player.village().buildings().stream()
                .filter(building -> building.id() == 500000021).findFirst().orElseThrow();
        assertTrue(built.isConstructing());
    }

    @Test
    void buyResources518FailedPurchaseSkipsEmbeddedButKeepsFollowingCommandsAligned() {
        clock = new MutableClock(START);
        Account account = Account.starter(7L, "token", "EN")
                .withResources(10_000, 500, 2_000)
                .withGems(0);
        player = PlayerState.starter(account, VILLAGE_JSON, GameData.getDefault(), clock);

        byte[] commands = new ByteWriter()
                .writeInt(518).writeInt(600).writeInt(3000002).writeByte(1)
                .writeInt(502).writeInt(500000020).writeByte(1).writeInt(0)
                .writeInt(1234) // 518 tick
                .writeInt(501).writeInt(11).writeInt(12).writeInt(500000000).writeUInt(0)
                .toByteArray();
        CommandDispatcher.Result result = CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame(1, 0, 2, commands)), player);

        assertEquals(2, result.processed(), "following command still parsed after failed 518");
        assertFalse(result.ownHomeDataRequested());
        assertEquals(0, player.account().gems());
        assertEquals(500, player.account().elixir());
        Building cannon = player.village().buildings().stream()
                .filter(building -> building.id() == 500000020).findFirst().orElseThrow();
        assertFalse(cannon.isConstructing(), "embedded command must not execute when purchase failed");
        Building townHall = player.village().buildings().stream()
                .filter(building -> building.id() == 500000000).findFirst().orElseThrow();
        assertEquals(11, townHall.x());
        assertEquals(12, townHall.y());
    }
    @Test
    void endOfBattle603ReadsNoFieldsAndToleratesTrailingBytes() {
        setUp();
        // C# EndOfBattleCommand.Decode reads nothing; any extra bytes (e.g. a checksum) are
        // simply left unread, so a single-command packet must still be processed cleanly.
        byte[] commands = new ByteWriter()
                .writeInt(603).writeInt(0x12345678)
                .toByteArray();
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(604, 0, 1, commands));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(1, result.requested());
        assertEquals(1, result.processed());
    }

    @Test
    void stopsAtTruncatedSubcommandWithoutThrowing() {
        setUp();
        // Count says one command, but only the command ID (no payload) is present.
        byte[] commands = new ByteWriter().writeInt(501).toByteArray();
        ExecuteCommandsMessage.Decoded decoded = ExecuteCommandsMessage.decode(frame(1, 0, 1, commands));

        CommandDispatcher.Result result = CommandDispatcher.process(decoded, player);

        assertEquals(1, result.requested());
        assertEquals(0, result.processed());
        assertEquals(5, player.village().buildings().size());
    }
}

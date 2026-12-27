package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.EnemyHomeDataMessage;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.protocol.ByteReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.BufferUnderflowException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Dispatches the subcommands embedded in 14102 ExecuteCommandsMessage.
 *
 * <p>Encodings and command IDs follow the C# {@code CommandFactory} and
 * {@code Packets/Commands/Client/*Command.cs} classes plus the real 8.709.16 client dumps.</p>
 */
public final class CommandDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(CommandDispatcher.class);
    private static final int MAX_EMBEDDED_DEPTH = 10;

    private CommandDispatcher() {
    }

    public record Result(int requested, int processed, boolean immediateSaveRequested,
                         boolean ownHomeDataRequested) {
        public Result(int requested, int processed) {
            this(requested, processed, false, false);
        }

        public Result(int requested, int processed, boolean immediateSaveRequested) {
            this(requested, processed, immediateSaveRequested, false);
        }
    }

    public static Result process(ExecuteCommandsMessage.Decoded message, PlayerState player) {
        return process(message, player, new BattleSession(player), ClanCommandHooks.NONE);
    }

    public static Result process(ExecuteCommandsMessage.Decoded message, PlayerState player,
                                 BattleSession battle) {
        return process(message, player, battle, ClanCommandHooks.NONE);
    }

    public static Result process(ExecuteCommandsMessage.Decoded message, PlayerState player,
                                 BattleSession battle, ClanCommandHooks hooks) {
        return process(message, player, battle, hooks, false, false);
    }

    /**
     * @param disableTrainingCommands when true, 508/509/513 are parsed but their Village side
     *        effects are skipped (debug switch {@code DisableTrainingCommands})
     * @param disableHeroHealthCommand when true, 530 is parsed and ignored (debug switch
     *        {@code DisableHeroHealthCommand}; 530 is already a no-op as in C# 8.709.16)
     */
    public static Result process(ExecuteCommandsMessage.Decoded message, PlayerState player,
                                 BattleSession battle, ClanCommandHooks hooks,
                                 boolean disableTrainingCommands,
                                 boolean disableHeroHealthCommand) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(battle, "battle");
        ClanCommandHooks clanHooks = hooks == null ? ClanCommandHooks.NONE : hooks;
        Village village = player.village();
        boolean tickChanged = village.tick();

        int count = message.count();
        if (count < ExecuteCommandsMessage.MIN_COMMAND_COUNT || count > ExecuteCommandsMessage.MAX_COMMAND_COUNT) {
            LOG.warn("14102 userId={}: command count {} out of range, ignored",
                    player.account().userId(), count);
            return new Result(count, 0);
        }
        if (count <= 0 || message.commandsData().length == 0) {
            return new Result(count, 0, tickChanged, false);
        }

        ByteReader reader = new ByteReader(message.commandsData());
        LOG.info("14102 userId={}: CTick={}, Checksum={}, Count={}, commandsBytes={}, hex={}",
                player.account().userId(), message.clientTick(), message.checksum(), count,
                message.commandsData().length, hexPreview(message.commandsData()));
        int processed = 0;
        boolean immediateSaveRequested = tickChanged;
        boolean ownHomeDataRequested = false;
        for (int index = 0; index < count; index++) {
            if (reader.remaining() < Integer.BYTES) {
                LOG.warn("14102 userId={}: truncated before command {}/{}",
                        player.account().userId(), index + 1, count);
                break;
            }
            int commandId = reader.readInt();
            LOG.info("14102 userId={}: command {}/{} id={} (remainingBefore={})",
                    player.account().userId(), index + 1, count, commandId,
                    reader.remaining() + Integer.BYTES);
            try {
                if (!isSupported(commandId)) {
                    LOG.warn("14102 userId={}: stopping at unsupported command {} ({}/{})",
                            player.account().userId(), commandId, index + 1, count);
                    break;
                }
                boolean requestsOwnHome = readAndExecute(
                        commandId, reader, village, player, battle, clanHooks, 0, true,
                        disableTrainingCommands, disableHeroHealthCommand);
                if (requestsOwnHome) {
                    ownHomeDataRequested = true;
                }
                LOG.debug("command id={} -> response messageId={}", commandId,
                        requestsOwnHome ? OwnHomeDataMessage.ID
                                : (commandId == 700 ? EnemyHomeDataMessage.ID : "none"));
                processed++;
                if (commandId == 500 || commandId == 501 || commandId == 502 || commandId == 503
                        || commandId == 504 || commandId == 505 || commandId == 507 || commandId == 508
                        || commandId == 509 || commandId == 510 || commandId == 511 || commandId == 512
                        || commandId == 513 || commandId == 514 || commandId == 515 || commandId == 518
                        || commandId == 519 || commandId == 516 || commandId == 517 || commandId == 525
                        || commandId == 520 || commandId == 522 || commandId == 523 || commandId == 526
                        || commandId == 527 || commandId == 528 || commandId == 529
                        || commandId == 531 || commandId == 533 || commandId == 534 || commandId == 537
                        || commandId == 540 || commandId == 544 || commandId == 545 || commandId == 546
                        || commandId == 548 || commandId == 549 || commandId == 552 || commandId == 556
                        || commandId == 567 || commandId == 568 || commandId == 569 || commandId == 570
                        || commandId == 524 || commandId == 572
                        || commandId == 574 || commandId == 577 || commandId == 584 || commandId == 590) {
                    immediateSaveRequested = true;
                }
            } catch (BufferUnderflowException | IllegalArgumentException e) {
                LOG.warn("14102 userId={}: malformed command {} ({}/{}): {}",
                        player.account().userId(), commandId, index + 1, count, e.toString());
                break;
            }
        }
        if (processed > 0) {
            player.syncAchievements(GameData.getDefault());
        }
        if (processed == count && reader.remaining() > 0) {
            byte[] trailing = reader.readBytes(reader.remaining());
            LOG.warn("14102 userId={}: {} trailing bytes after all {}/{} commands: {}",
                    player.account().userId(), trailing.length, processed, count,
                    hexPreview(trailing));
        }
        return new Result(count, processed, immediateSaveRequested, ownHomeDataRequested);
    }

    private static String hexPreview(byte[] bytes) {
        StringBuilder builder = new StringBuilder();
        int limit = Math.min(bytes.length, 48);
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

    private static boolean isSupported(int commandId) {
        return switch (commandId) {
            case 500, 501, 502, 503, 504, 506, 507, 508, 509, 510, 512, 513, 515, 516, 517, 518, 520,
                 522, 523, 525, 527, 528, 530, 531, 533, 537, 542, 543, 545, 549, 579,
                 524, 550, 572, 600, 601, 603, 604, 605, 700,
                 505, 511, 514, 519, 521, 526, 529, 532, 534, 538, 539, 540, 544, 546, 548,
                 552, 553, 554, 556, 558, 559, 560, 563, 567, 568, 569, 570, 571, 573, 574, 577,
                 584, 585, 586, 590 -> true;
            default -> false;
        };
    }

    /** Returns true when the command asks the server to push 24101 OwnHomeDataMessage. */
    private static boolean readAndExecute(int commandId, ByteReader reader, Village village,
                                          PlayerState player, BattleSession battle,
                                          ClanCommandHooks hooks, int depth, boolean apply,
                                          boolean disableTrainingCommands,
                                          boolean disableHeroHealthCommand) {
        switch (commandId) {
            case 515 -> { // RearmTrapCommand (also supports CancelUpgradeUnit layout)
                int first = reader.readInt();
                if (first > 0 && first <= 10_000
                        && reader.remaining() >= (long) first * Integer.BYTES + Integer.BYTES) {
                    List<Integer> ids = new ArrayList<>(first);
                    for (int i = 0; i < first; i++) {
                        ids.add(reader.readInt());
                    }
                    reader.readUInt(); // trailing Unknown2
                    if (apply) {
                        village.rearmTraps(ids);
                    }
                } else if (reader.remaining() >= Integer.BYTES) {
                    reader.readInt();
                }
            }
            case 518 -> { // BuyResourcesCommand
                // Real 8.709.16 layout (server.log frames 41 bytes with embedded 500/502):
                //   int32 count, int32 resourceId, int32 Unknown1, byte embedded,
                //   [embedded command], int32 tick
                // Older 17-byte dumps omit the leading Unknown1 int32:
                //   int32 count, int32 resourceId, byte embedded, [embedded], int32 tick/Unknown1
                int resourceCount = reader.readInt();
                int resourceId = reader.readInt();
                boolean newLayout = false;
                int unknown1 = 0;
                if (reader.remaining() >= Integer.BYTES) {
                    int probe = reader.peekInt();
                    if (probe == 0 || probe == 1) {
                        newLayout = true;
                        unknown1 = reader.readInt();
                    }
                }
                boolean embedded = reader.readByte() != 0;
                boolean bought = false;
                if (apply) {
                    bought = village.buyResources(resourceCount, resourceId);
                }
                if (embedded) {
                    if (depth >= MAX_EMBEDDED_DEPTH) {
                        throw new IllegalArgumentException("embedded command depth exceeded");
                    }
                    int embeddedId = reader.readInt();
                    if (!isSupported(embeddedId)) {
                        throw new IllegalArgumentException("unsupported embedded command " + embeddedId);
                    }
                    readAndExecute(embeddedId, reader, village, player, battle, hooks, depth + 1,
                            apply && bought, disableTrainingCommands, disableHeroHealthCommand);
                }
                int tick = reader.readInt();
                if (!newLayout) {
                    unknown1 = tick;
                }
                if (apply) {
                    LOG.info("518 BuyResources: userId={}, count={}, resourceId={}, newLayout={}, "
                                    + "embedded={}, unknown1={}, tick={}, bought={}, gems={}, gold={}, "
                                    + "elixir={}, darkElixir={}",
                            player.account().userId(), resourceCount, resourceId, newLayout,
                            embedded, unknown1, tick, bought, player.account().gems(),
                            player.account().gold(), player.account().elixir(),
                            player.account().darkElixir());
                }
                return unknown1 == 1;
            }
            case 500 -> { // BuyBuildingCommand
                int x = reader.readInt();
                int y = reader.readInt();
                int buildingId = reader.readInt();
                reader.readUInt(); // Unknown1
                if (apply) {
                    village.buyBuilding(x, y, buildingId);
                }
            }
            case 501 -> { // MoveBuildingCommand
                int x = reader.readInt();
                int y = reader.readInt();
                int buildingId = reader.readInt();
                reader.readUInt(); // Unknown1
                if (apply) {
                    village.moveBuilding(x, y, buildingId);
                }
            }
            case 502 -> { // UpgradeBuildingCommand
                int buildingId = reader.readInt();
                boolean upgradeWithElixir = reader.readByte() == 1;
                reader.readUInt(); // Unknown
                if (apply) {
                    village.upgradeBuilding(buildingId, upgradeWithElixir);
                }
            }
            case 503 -> { // SellBuildingCommand: int32 BuildingId, uint32 Unknown
                int buildingId = reader.readInt();
                reader.readUInt(); // Unknown
                if (apply) {
                    village.sellBuilding(buildingId);
                }
            }
            case 504 -> { // SpeedUpConstructionCommand
                int buildingId = reader.readInt();
                reader.readInt(); // Unknown
                if (apply) {
                    village.speedUpConstruction(buildingId);
                }
            }
            case 505 -> { // CancelConstructionCommand: int32 BuildingId, uint32 Unknown
                int buildingId = reader.readInt();
                reader.readUInt(); // Unknown
                if (apply) {
                    village.cancelConstruction(buildingId);
                }
            }
            case 506 -> { // CollectResourcesCommand
                int buildingId = reader.readInt();
                reader.readUInt(); // Unknown1
                if (apply) {
                    village.collectResources(buildingId);
                }
            }
            case 507 -> { // ClearObstacleCommand
                int obstacleId = reader.readInt();
                reader.readUInt(); // Tick
                if (apply) {
                    village.clearObstacle(obstacleId);
                }
            }
            case 508 -> { // TrainUnitCommand (minorversion >= 551 layout)
                int buildingId = reader.readInt();
                reader.readUInt(); // slotId2
                int unitType = reader.readInt();
                int count = reader.readInt();
                reader.readUInt(); // slotId
                reader.readInt(); // Tick
                if (apply) {
                    if (disableTrainingCommands) {
                        LOG.info("508 TrainUnit skipped (DisableTrainingCommands=true): userId={}, "
                                        + "buildingId={}, unitType={}, count={}",
                                player.account().userId(), buildingId, unitType, count);
                    } else {
                        boolean trained = village.trainUnit(buildingId, unitType, count);
                        LOG.info("508 TrainUnit: userId={}, buildingId={}, unitType={}, count={}, applied={}",
                                player.account().userId(), buildingId, unitType, count, trained);
                    }
                }
            }
            case 509 -> { // CancelUnitProductionCommand
                int buildingId = reader.readInt();
                reader.readInt(); // unknown
                int unitType = reader.readInt();
                int count = reader.readInt();
                int slotId = reader.readInt();
                reader.readInt(); // unknown
                if (apply) {
                    if (disableTrainingCommands) {
                        LOG.info("509 CancelUnitProduction skipped (DisableTrainingCommands=true): userId={}, "
                                        + "buildingId={}, unitType={}, count={}, slotId={}",
                                player.account().userId(), buildingId, unitType, count, slotId);
                    } else {
                        village.cancelUnitProduction(buildingId, unitType, count, slotId);
                    }
                }
            }
            case 510 -> { // BuyTrapCommand: X, Y, TrapId, Unknown1 uint
                int x = reader.readInt();
                int y = reader.readInt();
                int trapId = reader.readInt();
                reader.readUInt(); // Unknown1
                if (apply) {
                    village.buyTrap(x, y, trapId);
                }
            }
            case 512 -> { // BuyDecoCommand
                int x = reader.readInt();
                int y = reader.readInt();
                int decoId = reader.readInt();
                reader.readUInt(); // Unknown1
                if (apply) {
                    village.buyDeco(x, y, decoId);
                }
            }
            case 513 -> { // SpeedUpTrainingCommand: int32 BuildingId, bool Spells, int32 Unknown
                int buildingId = reader.readInt(); // C# ignores it and speeds every matching building
                boolean spells = reader.readByte() != 0;
                reader.readInt(); // Unknown
                if (apply) {
                    if (disableTrainingCommands) {
                        LOG.info("513 SpeedUpTraining skipped (DisableTrainingCommands=true): userId={}, "
                                        + "buildingId={}, spells={}",
                                player.account().userId(), buildingId, spells);
                    } else {
                        village.speedUpTraining(spells);
                    }
                }
            }
            case 514 -> { // SpeedUpClearingCommand: int32 ObstacleId, int32 Tick
                int obstacleId = reader.readInt();
                reader.readInt();
                if (apply) {
                    village.speedUpClearing(obstacleId);
                }
            }
            case 516 -> { // UpgradeUnitCommand: int32 BuildingId, int32 UpgradeType, int32 DataId, int32 Tick
                int buildingId = reader.readInt();
                reader.readInt(); // upgrade type / Unknown1 (0 for Laboratory)
                int unitDataId = reader.readInt();
                reader.readInt(); // Tick
                if (apply) {
                    village.startUnitUpgrade(buildingId, unitDataId);
                }
            }
            case 517 -> { // SpeedUpUpgradeUnitCommand: int32 BuildingId, int32 Tick (C# UnitId)
                int buildingId = reader.readInt();
                reader.readInt(); // Tick / unknown unit id ignored by C#
                if (apply) {
                    village.speedUpUnitUpgrade(buildingId);
                }
            }
            case 511, 540 -> { // RequestAllianceUnitsCommand: int32, byte flag, string msg1, string msg2
                reader.readInt();
                reader.readByte();
                String message = "";
                String message2 = "";
                if (reader.remaining() >= Integer.BYTES) {
                    try {
                        message = reader.readString();
                        if (reader.remaining() >= Integer.BYTES) {
                            message2 = reader.readString();
                        }
                    } catch (BufferUnderflowException ignored) {
                        // lenient with clients that omit optional strings
                    }
                }
                String effective = message == null || message.trim().isEmpty() ? message2 : message;
                if (apply) {
                    hooks.onRequestAllianceUnits(player, effective == null ? "" : effective);
                }
            }
            case 519 -> { // MissionProgressCommand: uint32 MissionID, uint32 Tick
                long missionId = reader.readUInt();
                reader.readUInt(); // Tick
                if (apply) {
                    player.applyMissionProgress(missionId);
                }
            }
            case 520 -> { // UnlockBuildingCommand: int32 BuildingId, uint32 Unknown
                int buildingId = reader.readInt();
                reader.readUInt(); // Unknown1
                if (apply) {
                    village.unlockBuilding(buildingId);
                }
            }
            case 521 -> { // FreeWorkerCommand (also prompt 521 MoveMultipleBuildings layout)
                if (depth >= MAX_EMBEDDED_DEPTH) {
                    throw new IllegalArgumentException("embedded command depth exceeded");
                }
                int first = reader.readInt();
                if (first >= 0 && first <= 10_000
                        && reader.remaining() == (long) first * 12L + Integer.BYTES) {
                    List<Village.Move> moves = new ArrayList<>(first);
                    for (int i = 0; i < first; i++) {
                        int x = reader.readInt();
                        int y = reader.readInt();
                        int objectId = reader.readInt();
                        moves.add(new Village.Move(x, y, objectId));
                    }
                    reader.readInt(); // trailing unknown/tick
                    if (apply) {
                        village.moveMultipleBuildings(moves);
                    }
                    return false;
                }
                boolean embedded = reader.readByte() != 0;
                if (embedded) {
                    if (reader.remaining() < Integer.BYTES) {
                        throw new IllegalArgumentException("truncated embedded command id");
                    }
                    int embeddedId = reader.readInt();
                    if (!isSupported(embeddedId)) {
                        throw new IllegalArgumentException("unsupported embedded command " + embeddedId);
                    }
                    return readAndExecute(embeddedId, reader, village, player, battle, hooks, depth + 1, apply,
                            disableTrainingCommands, disableHeroHealthCommand);
                }
            }
            case 522 -> { // BuyShieldCommand: int32 ShieldId, int32 Tick
                int shieldId = reader.readInt();
                reader.readInt(); // Tick
                if (apply) {
                    GameData.ShieldData shield = GameData.getDefault().shield(shieldId);
                    player.buyShield(shield, village.lastTickSaved());
                }
            }
            case 523 -> { // ClaimAchievementRewardCommand: int32 AchievementId, uint32 Unknown1
                int achievementId = reader.readInt();
                reader.readUInt(); // Unknown1
                GameData gameData = GameData.getDefault();
                GameData.AchievementData achievement = gameData.achievement(achievementId);
                if (apply && achievement != null) {
                    player.claimAchievement(achievement.globalId(), achievement.diamondReward(),
                            achievement.expReward(), gameData);
                }
            }
            case 525 -> { // LoadTurret / RearmTrap, or hero sleep/attack-mode via building id
                int first = reader.readInt();
                if (first > 10_000) {
                    // Prompt/client compatibility: hero altar toggle layouts also reuse 525.
                    int remaining = reader.remaining();
                    if (remaining == 5) { // buildingId, byte sleeping, uint tick
                        boolean sleeping = reader.readByte() != 0;
                        reader.readUInt();
                        if (apply) {
                            village.setHeroSleep(first, sleeping);
                        }
                    } else if (remaining == 9) { // ToggleHeroAttackMode: byte + 2 ints
                        reader.readByte();
                        reader.readUInt();
                        reader.readUInt();
                        if (apply) {
                            village.toggleAttackMode(first);
                        }
                    } else if (remaining >= 1) {
                        reader.readByte();
                        if (remaining >= 5) {
                            reader.readUInt();
                        }
                        if (remaining >= 9) {
                            reader.readUInt();
                        }
                        if (apply) {
                            village.setHeroSleep(first, true);
                        }
                    }
                } else {
                    if (first < 0 || first > 10_000
                            || reader.remaining() < (long) first * Integer.BYTES + Integer.BYTES) {
                        throw new IllegalArgumentException("invalid LoadTurret count " + first);
                    }
                    List<Integer> buildingIds = new ArrayList<>(first);
                    for (int i = 0; i < first; i++) {
                        buildingIds.add(reader.readInt());
                    }
                    reader.readUInt(); // unknown2
                    if (apply) {
                        village.rearmObjects(buildingIds);
                    }
                }
            }
            case 526 -> { // BoostBuildingCommand, or hero healing (buildingId + tick)
                int first = reader.readInt();
                if (first >= 0 && first <= 10_000
                        && reader.remaining() >= (long) first * Integer.BYTES) {
                    List<Integer> buildingIds = new ArrayList<>(first);
                    for (int i = 0; i < first; i++) {
                        buildingIds.add(reader.readInt());
                    }
                    if (apply) {
                        for (int id : buildingIds) {
                            village.boostBuilding(id);
                        }
                    }
                } else {
                    reader.readUInt(); // tick
                    if (apply) {
                        village.healHero(first);
                    }
                }
            }
            case 527 -> { // UpgradeHeroCommand: int32 BuildingId, uint32 Unknown1/Tick
                int buildingId = reader.readInt();
                reader.readUInt();
                if (apply) {
                    village.upgradeHero(buildingId);
                }
            }
            case 528 -> { // SpeedUpHeroUpgradeCommand: int32 BuildingId, int32 Unknown1
                int buildingId = reader.readInt();
                reader.readInt();
                if (apply) {
                    village.speedUpHeroUpgrade(buildingId);
                }
            }
            case 529 -> { // ToggleHeroSleepCommand: int32 BuildingID, byte FlagSleep, uint32 Tick
                int buildingId = reader.readInt();
                boolean sleeping = reader.readByte() != 0;
                reader.readUInt();
                if (apply) {
                    village.setHeroSleep(buildingId, sleeping);
                }
            }
            case 530 -> { // SpeedUpHeroHealthCommand: two int32 fields, no Process() in C# 8.709.16
                int buildingId = reader.readInt();
                int tick = reader.readInt();
                if (apply) {
                    if (disableHeroHealthCommand) {
                        LOG.info("530 SpeedUpHeroHealth skipped (DisableHeroHealthCommand=true): userId={}, "
                                        + "buildingId={}, tick={}",
                                player.account().userId(), buildingId, tick);
                    } else {
                        // C# SpeedUpHeroHealthCommand only decodes two ints and does not override
                        // Process(); do not heal or otherwise mutate hero/village state.
                        LOG.debug("530 SpeedUpHeroHealth no-op (C# has no Process): userId={}, "
                                        + "buildingId={}, tick={}",
                                player.account().userId(), buildingId, tick);
                    }
                }
            }
            case 531 -> { // CancelHeroUpgradeCommand: int32 BuildingId, int32 Unknown
                int buildingId = reader.readInt();
                reader.readInt();
                if (apply) {
                    village.cancelHeroUpgrade(buildingId);
                }
            }
            case 532 -> { // NewShopItemsSeenCommand: 4 * int32
                skipInts(reader, 4);
            }
            case 533 -> { // MoveMultipleBuildingsCommand
                int buildingCount = reader.readInt();
                if (buildingCount < 0 || buildingCount > 10_000
                        || reader.remaining() < buildingCount * 12L + Integer.BYTES) {
                    throw new IllegalArgumentException("invalid MoveMultipleBuildings count " + buildingCount);
                }
                List<Village.Move> moves = new ArrayList<>(buildingCount);
                for (int i = 0; i < buildingCount; i++) {
                    int x = reader.readInt();
                    int y = reader.readInt();
                    int objectId = reader.readInt();
                    moves.add(new Village.Move(x, y, objectId));
                }
                reader.readInt(); // trailing Unknown
                if (apply) {
                    village.moveMultipleBuildings(moves);
                }
            }
            case 534 -> { // CancelShieldCommand: int32 Tick
                reader.readInt();
                if (apply) {
                    player.cancelShield(village.lastTickSaved());
                }
            }
            case 537 -> { // SendAllianceMailCommand: string MailContent, int32 Tick
                String mailContent = reader.readString();
                reader.readInt(); // Tick
                if (apply) {
                    hooks.onAllianceMail(player, mailContent == null ? "" : mailContent);
                }
            }
            case 538 -> { // MyLeagueCommand: no fields in C# Decode
            }
            case 539 -> { // NewsSeenCommand: two int32 fields
                reader.readInt();
                reader.readInt();
            }

            case 542 -> { // ShareReplayCommand: no fields in C# Decode
            }
            case 543 -> { // KickAllianceMemberCommand: int64 avatarId, byte, string, int32
                reader.readLong();
                reader.readByte();
                reader.readString();
                reader.readInt();
            }
            case 544 -> { // GetVillageLayouts (empty) or RearmWeapon payload
                if (reader.remaining() >= Integer.BYTES + Integer.BYTES) {
                    int count = reader.readInt();
                    if (count >= 0 && count <= 10_000
                            && reader.remaining() >= (long) count * Integer.BYTES + Integer.BYTES) {
                        List<Integer> ids = new ArrayList<>(count);
                        for (int i = 0; i < count; i++) {
                            ids.add(reader.readInt());
                        }
                        reader.readUInt();
                        if (apply) {
                            int repaired = village.rearmObjects(ids);
                            LOG.info("544 RearmWeapon: userId={}, count={}, repaired={}",
                                    player.account().userId(), count, repaired);
                        }
                    }
                }
            }
            case 545 -> { // RearmTrapCommand: uint32 count, count * int32 buildingId, uint32 unknown2
                int buildingCount = readCount(reader, Integer.BYTES);
                List<Integer> ids = new ArrayList<>(buildingCount);
                for (int i = 0; i < buildingCount; i++) {
                    ids.add(reader.readInt());
                }
                reader.readUInt();
                if (apply) {
                    village.rearmTraps(ids);
                }
            }
            case 546 -> { // EditVillageLayoutCommand: X, Y, BuildingID, Layout, unknown (5 * int32)
                int x = reader.readInt();
                int y = reader.readInt();
                int objectId = reader.readInt();
                int layout = reader.readInt();
                reader.readInt(); // unknown
                if (apply) {
                    village.editVillageLayout(x, y, objectId, layout);
                }
            }
            case 548, 552 -> { // SaveVillageLayoutCommand: layoutId, unknown1, unknown (int32), byte
                int layoutId = reader.readInt();
                reader.readInt(); // unknown1
                int unknown = reader.readInt();
                reader.readByte();
                if (apply) {
                    village.saveVillageLayout(layoutId, unknown);
                }
            }
            case 549 -> { // UpgradeMultipleBuildingsCommand
                boolean upgradeWithElixir = reader.readByte() == 1;
                int buildingCount = reader.readInt();
                if (buildingCount < 0 || buildingCount > 10_000
                        || reader.remaining() < buildingCount * 4L + Integer.BYTES) {
                    throw new IllegalArgumentException("invalid UpgradeMultipleBuildings count " + buildingCount);
                }
                int[] ids = new int[buildingCount];
                for (int i = 0; i < buildingCount; i++) {
                    ids[i] = reader.readInt();
                }
                reader.readInt(); // unknown1
                if (apply) {
                    for (int id : ids) {
                        village.upgradeBuilding(id, upgradeWithElixir);
                    }
                }
            }
            case 550 -> { // RemoveUnitsCommand: uint32 count, count * (5 int32)
                long count = reader.readUInt();
                if (count > 10_000 || reader.remaining() < count * 20L) {
                    throw new IllegalArgumentException("invalid RemoveUnits count " + count);
                }
                for (long i = 0; i < count; i++) {
                    int allianceUnits = reader.readInt();
                    reader.readUInt(); // unknown
                    int unitType = reader.readInt();
                    int unitCount = reader.readInt();
                    reader.readInt(); // level
                    if (allianceUnits == 1) {
                        continue;
                    }
                    String id = Integer.toString(unitType);
                    if (id.startsWith("400")) {
                        player.addTroop(unitType, -unitCount);
                    } else if (id.startsWith("260")) {
                        player.addSpell(unitType, -unitCount);
                    }
                }
            }
            case 553 -> { // ClientServerTickCommand (no-op)
                reader.readInt(); // Unknown1
                reader.readInt(); // Tick
            }
            case 554 -> { // RotateDefenseCommand: int32 BuildingID, int32 layoutId, optional trailing int32
                reader.readInt();
                reader.readInt();
                if (reader.remaining() >= Integer.BYTES) {
                    reader.readInt();
                }
            }
            case 556 -> { // MoveWholeLayoutCommand: X, Y, Layout, unknown (4 * int32)
                int x = reader.readInt();
                int y = reader.readInt();
                int layout = reader.readInt();
                reader.readInt(); // unknown
                if (apply) {
                    village.moveWholeLayout(x, y, layout);
                }
            }
            case 558 -> { // AddQuickTrainingTroopCommand: Database, TroopType, TroopType * (id, count)
                reader.readInt(); // Database
                int troopCount = readCount(reader, 2 * Integer.BYTES);
                skipInts(reader, troopCount * 2);
            }
            case 559 -> { // TrainQuickUnitsCommand: DataSlotID, unknown (2 * int32)
                skipInts(reader, 2);
            }
            case 560 -> { // StartClanWarCommand: int32 Tick
                reader.readInt();
                if (apply) {
                    hooks.onStartClanWar(player);
                }
            }
            case 563 -> { // CollectClanResourcesCommand: int32 Tick
                reader.readInt();
            }
            case 567 -> { // SetActiveVillageLayoutCommand: int32 Layout0
                int layout = reader.readInt();
                if (apply) {
                    village.setActiveLayout(layout);
                }
            }
            case 568 -> { // CopyVillageLayoutCommand: Tick, CopiedLayoutID, PasteLayoutID
                reader.readInt(); // Tick
                int copied = reader.readInt();
                int paste = reader.readInt();
                if (apply) {
                    village.copyVillageLayout(copied, paste);
                }
            }
            case 569 -> { // RemoveAllBuildingsFromLayoutCommand: ReadData (2 * int32)
                reader.readInt(); // table reference
                reader.readInt(); // row index
            }
            case 570 -> { // TogglePlayerWarStateCommand: 2 * int32
                skipInts(reader, 2);
                if (apply) {
                    int status = player.toggleWarPreference();
                    hooks.onWarPreferenceChanged(player, status);
                }
            }
            case 571 -> { // FilterChatCommand: no fields in C#
            }
            case 572 -> { // ToggleHeroAttackModeCommand: 13 bytes (uint, byte, uint, uint)
                int buildingId = (int) reader.readUInt();
                reader.readByte();
                reader.readUInt();
                reader.readUInt();
                if (apply) {
                    village.toggleAttackMode(buildingId);
                }
            }
            case 573 -> { // DecreaseShieldTimeInfo: ReadData() = 2 * int32
                reader.readInt();
                reader.readInt();
            }
            case 574 -> { // ChallangeCommand: string Message, byte layoutId
                String message = reader.readString();
                int layoutId = reader.readByte();
                if (apply) {
                    hooks.onChallenge(player, message == null ? "" : message, layoutId);
                }
            }
            case 577 -> { // MoveBuildingsCommand: MovedBuilding, ReplacedBuilding, Tick
                int moved = reader.readInt();
                int replaced = reader.readInt();
                reader.readInt(); // Tick
                if (apply) {
                    village.moveBuildings(moved, replaced);
                }
            }
            case 579 -> { // UnknownCommand fallback: int32 Tick, Data reference (2 * int32)
                skipInts(reader, 3);
            }
            case 584 -> { // BoostBarracksCommand: int64 Tick
                reader.readLong();
                if (apply) {
                    village.boostAllBarracks();
                }
            }
            case 585 -> { // LockUnitProductionCommand: 5 * int32
                reader.readInt();
                reader.readInt();
                reader.readUInt();
                reader.readUInt();
                reader.readInt();
            }
            case 586 -> { // RenameQuickTrainCommand: SlotID, string SlotName, int32 Tick
                reader.readInt();
                reader.readString();
                reader.readInt();
            }
            case 590 -> { // EventsSeenCommand per C# (UnknownID, Tick), also accepts a shield id
                int unknownId = reader.readInt();
                reader.readInt(); // Tick
                if (apply) {
                    GameData.ShieldData shield = GameData.getDefault().shield(unknownId);
                    if (shield != null) {
                        player.buyShield(shield, village.lastTickSaved());
                    }
                }
            }

            case 524 -> { // ToggleAttackModeCommand: uint32 buildingId, byte, uint32, uint32
                int buildingId = (int) reader.readUInt();
                reader.readByte();
                reader.readUInt();
                reader.readUInt();
                if (apply) {
                    village.toggleAttackMode(buildingId);
                }
            }
            case 600 -> { // PlaceAttackerCommand: X, Y, UnitID, Tick
                reader.readInt(); // X
                reader.readInt(); // Y
                int unitId = reader.readInt();
                reader.readUInt(); // Tick
                if (apply) {
                    battle.placeAttacker(unitId);
                }
            }
            case 601 -> { // PlaceAllianceTroopsCommand: 4 * int32
                skipInts(reader, 4);
                if (apply) {
                    battle.placeAllianceTroops();
                }
            }
            case 603 -> { // EndOfBattleCommand: C# Decode reads no fields
            }
            case 604 -> { // CastSpellCommand: X, Y, SpellID, bool, level, unknown
                reader.readInt(); // X
                reader.readInt(); // Y
                int spellId = reader.readInt();
                reader.readByte(); // unknown bool
                reader.readInt(); // level
                reader.readInt(); // unknown1
                if (apply) {
                    battle.castSpell(spellId);
                }
            }
            case 605 -> { // PlaceHeroCommand: X, Y, HeroID, Tick
                reader.readInt(); // X
                reader.readInt(); // Y
                int heroId = reader.readInt();
                reader.readInt(); // Tick
                if (apply) {
                    battle.placeHero(heroId);
                }
            }
            case 700 -> { // SearchOpponentCommand: uint32, int32, int32
                reader.readUInt();
                reader.readInt();
                reader.readInt();
                if (apply) {
                    battle.searchOpponent();
                }
            }
            default -> throw new IllegalArgumentException("unsupported command " + commandId);
        }
        return false;
    }

    private static int readCount(ByteReader reader, int trailingBytesPerItem) {
        int count = reader.readInt();
        if (count < 0 || count > 100_000) {
            throw new IllegalArgumentException("invalid count " + count);
        }
        long required = (long) count * trailingBytesPerItem;
        if (reader.remaining() < required) {
            throw new IllegalArgumentException("count " + count + " exceeds remaining payload");
        }
        return count;
    }

    private static void skipInts(ByteReader reader, int count) {
        for (int i = 0; i < count; i++) {
            reader.readInt();
        }
    }
}

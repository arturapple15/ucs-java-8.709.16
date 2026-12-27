package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.Clan;
import com.ucs.server.model.ClanStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.AllianceDataMessage;
import com.ucs.server.packets.AllianceStreamMessage;
import com.ucs.server.packets.AllianceListMessage;
import com.ucs.server.packets.AllianceStreamEntryMessage;
import com.ucs.server.packets.AvailableServerCommandMessage;
import com.ucs.server.packets.EnemyHomeDataMessage;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.packets.GoHomeMessage;
import com.ucs.server.packets.JoinableAllianceListMessage;
import com.ucs.server.packets.OwnHomeDataMessage;
import com.ucs.server.packets.VisitedHomeDataMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.OwnHomeInfo;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClanIntegrationTest {

    @TempDir
    Path tempDir;

    private record ParsedStream(int type, int id, long senderId, String senderName,
                                String message, int eventType, String avatarName,
                                int maxTroop, int donatedTroop) {
    }

    @Test
    void createAlliancePersistsClanChatAndEncodesClanInOwnHomeData() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        long userId = 710_001L;
        long clanId;
        try (TestClient client = new TestClient(port)) {
            login(client, userId, "token-clan-create", 24, 1);

            byte[] create = new ByteWriter()
                    .writeString("TestClan")
                    .writeString("LAN clan")
                    .writeInt(123456)
                    .writeInt(0)
                    .writeInt(0)
                    .writeInt(1)
                    .writeInt(32000001)
                    .writeByte(0)
                    .toByteArray();
            client.sendEncryptedFrame(14_301, create);

            byte[] joined = client.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            ByteReader jr = new ByteReader(joined);
            assertEquals(AvailableServerCommandMessage.CMD_JOINED_ALLIANCE, jr.readInt());
            clanId = jr.readLong();
            assertEquals(1L, clanId);
            assertEquals("TestClan", jr.readString());
            assertEquals(123456, jr.readInt());

            byte[] roleUpdate = client.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            ByteReader rr = new ByteReader(roleUpdate);
            assertEquals(AvailableServerCommandMessage.CMD_ALLIANCE_ROLE_UPDATE, rr.readInt());
            assertEquals(clanId, rr.readLong());
            assertEquals(Clan.ROLE_LEADER, rr.readInt());

            // Clan chat 14315 -> 24312 broadcast to the online member.
            client.sendEncryptedFrame(14_315,
                    new ByteWriter().writeString("hello clan").toByteArray());
            ParsedStream chat = parseStream(client.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(Clan.STREAM_CHAT, chat.type());
            assertEquals(userId, chat.senderId());
            assertEquals("hello clan", chat.message());

            PlayerState state = accountStore.findPlayer(userId);
            assertNotNull(state);
            assertEquals(clanId, state.account().clanId());
            assertEquals("TestClan", state.account().clanName());
            assertEquals(123456, state.account().clanBadgeId());
            assertEquals(Clan.ROLE_LEADER, state.account().clanRole());

            // 24101 OwnHomeData encodes the clan block when the player is in a clan.
            byte[] ownHome = OwnHomeDataMessage.encode(state, 1_800_000_000L);
            OwnHomeInfo parsedHome = PacketTestSupport.parseOwnHomeData(ownHome, state.account());
            assertEquals("NoNameYet", parsedHome.avatar().name());
        } finally {
            server.close();
        }

        assertTrue(Files.isRegularFile(clansDir.resolve(clanId + ".json")));
        Map<String, Object> saved = com.ucs.server.json.Json.parseObject(
                Files.readString(clansDir.resolve(clanId + ".json"), StandardCharsets.UTF_8));
        assertEquals(clanId, com.ucs.server.json.Json.getLong(saved, "id", -1));

        ClanStore reopened = ClanStore.open(clansDir);
        Clan loaded = reopened.find(clanId).orElseThrow();
        assertEquals("TestClan", loaded.name());
        assertEquals("LAN clan", loaded.description());
        assertEquals(1, loaded.memberCount());
        assertEquals(Clan.ROLE_LEADER, loaded.member(userId).role());
        assertEquals(1, loaded.chatMessages().size());
        assertEquals("hello clan", loaded.chatMessages().get(0).message());
    }

    @Test
    void searchJoinNotificationVisitAndLeaveTransferLeadership() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        long leaderId = 720_001L;
        long memberId = 720_002L;
        long clanId;
        try (TestClient leader = new TestClient(port);
             TestClient member = new TestClient(port)) {
            login(leader, leaderId, "token-leader", 24, 11);
            clanId = createClan(leader, "Searchable");

            login(member, memberId, "token-member", 24, 21);
            member.sendEncryptedFrame(14_303, new byte[0]);
            byte[] joinable = member.decryptNextServerFrame(JoinableAllianceListMessage.ID);
            ByteReader jr = new ByteReader(joinable);
            assertEquals(1, jr.readInt());
            assertEquals(clanId, jr.readLong());

            byte[] search = new ByteWriter()
                    .writeString("search")
                    .writeInt(0).writeInt(0).writeInt(0).writeInt(0)
                    .writeInt(0).writeByte(0).writeInt(0).writeInt(0)
                    .toByteArray();
            member.sendEncryptedFrame(14_324, search);
            byte[] listed = member.decryptNextServerFrame(AllianceListMessage.ID);
            ByteReader lr = new ByteReader(listed);
            assertEquals("search", lr.readString());
            assertEquals(1, lr.readInt());
            assertEquals(clanId, lr.readLong());

            member.sendEncryptedFrame(14_305, new ByteWriter().writeLong(clanId).toByteArray());
            // C# JoinAllianceMessage: JoinedAllianceCommand, AllianceRoleUpdateCommand, AllianceStream.
            member.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            member.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            member.decryptNextServerFrame(AllianceStreamMessage.ID);
            // The joining member also receives the join event (24312 broadcast includes self).
            consumerJoinEvent(member);

            // Leader receives the join event in the clan stream.
            ParsedStream joinEvent = parseStream(leader.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(Clan.STREAM_EVENT, joinEvent.type());
            assertEquals(Clan.EVENT_JOIN, joinEvent.eventType());
            assertEquals(memberId, joinEvent.senderId());

            // 14113 VisitHome -> 24113 VisitedHomeData.
            member.sendEncryptedFrame(14_113, new ByteWriter().writeLong(leaderId).toByteArray());
            byte[] visited = member.decryptNextServerFrame(VisitedHomeDataMessage.ID);
            ByteReader vr = new ByteReader(visited);
            assertEquals(-1, vr.readInt());
            assertEquals(100, vr.readInt());
            var visitedHome = PacketTestSupport.readClientHome(vr);
            assertEquals(leaderId, visitedHome.homeId());

            // Member leaves; file stays because leader remains.
            member.sendEncryptedFrame(14_308, new byte[0]);
            byte[] left = member.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            ByteReader lvr = new ByteReader(left);
            assertEquals(AvailableServerCommandMessage.CMD_LEFT_ALLIANCE, lvr.readInt());
            assertEquals(clanId, lvr.readLong());
            assertEquals(1, lvr.readInt());
            assertEquals(0L, accountStore.findPlayer(memberId).account().clanId());
            assertEquals(1, clanStore.find(clanId).orElseThrow().memberCount());
            ParsedStream leaveEvent = parseStream(leader.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(Clan.EVENT_LEAVE, leaveEvent.eventType());

            // The leader leaves: clan file is removed as the last member left.
            leader.sendEncryptedFrame(14_308, new byte[0]);
            byte[] leaderLeft = leader.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            assertEquals(AvailableServerCommandMessage.CMD_LEFT_ALLIANCE,
                    new ByteReader(leaderLeft).readInt());
            assertTrue(clanStore.find(clanId).isEmpty());
            assertTrue(!Files.exists(clansDir.resolve(clanId + ".json")));
        } finally {
            server.close();
        }
    }

    @Test
    void requestAllianceUnitsSoloAutoDonatesAfterDelayVia24312And24111() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        long userId = 730_001L;
        try (TestClient client = new TestClient(port)) {
            login(client, userId, "token-request", 24, 31);
            createClan(client, "SoloClan");
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1,
                    new ByteWriter().writeInt(511).writeInt(0).writeByte(1)
                            .writeString("need troops").writeString("").toByteArray()));
            ParsedStream request = parseStream(client.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(Clan.STREAM_TROOP_REQUEST, request.type());
            assertEquals(10, request.maxTroop(), "starter Clan Castle capacity");
            assertEquals(0, request.donatedTroop());
            int requestId = request.id();

            // Solo clan: virtual clan bot fills the Clan Castle after ~2.5 seconds.
            ParsedStream updated = parseStream(client.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(Clan.STREAM_TROOP_REQUEST, updated.type());
            assertEquals(requestId, updated.id());
            assertEquals(updated.maxTroop(), updated.donatedTroop());

            byte[] received = client.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            ByteReader rr = new ByteReader(received);
            assertEquals(AvailableServerCommandMessage.CMD_RECEIVED_ALLIANCE_UNIT, rr.readInt());
            assertEquals("Clan Bot", rr.readString());
            rr.readInt(); // zero
            int troopId = rr.readInt();
            assertTrue(troopId == 4_000_001 || troopId == 4_000_003);

            PlayerState player = accountStore.findPlayer(userId);
            assertNotNull(player);
            assertEquals(10, player.allianceHousingUsed(
                    com.ucs.server.data.GameData.getDefault()));
        } finally {
            server.close();
        }
    }

    @Test
    void manualDonationUpdatesStreamAndSendsReceivedCommand() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        long receiverId = 740_001L;
        long donorId = 740_002L;
        try (TestClient receiver = new TestClient(port);
             TestClient donor = new TestClient(port)) {
            login(receiver, receiverId, "token-recv", 24, 41);
            long clanId = createClan(receiver, "DonateClan");
            login(donor, donorId, "token-donor", 24, 51);
            joinClan(donor, clanId);
            consumerJoinEvent(receiver);

            accountStore.findPlayer(donorId).addTroop(4_000_001, 1);

            receiver.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1,
                    new ByteWriter().writeInt(511).writeInt(0).writeByte(1)
                            .writeString("archer pls").writeString("").toByteArray()));
            ParsedStream request = parseStream(receiver.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(Clan.STREAM_TROOP_REQUEST, request.type());
            // Donor is also online, so no bot auto-donation should occur.
            parseStream(donor.decryptNextServerFrame(AllianceStreamEntryMessage.ID));

            donor.sendEncryptedFrame(14_310, new ByteWriter()
                    .writeInt(0).writeInt(4_000_001).writeInt(0)
                    .writeInt(request.id()).writeByte(0).toByteArray());

            byte[] donorCommand = donor.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            assertEquals(AvailableServerCommandMessage.CMD_DONATED_ALLIANCE_UNIT,
                    new ByteReader(donorCommand).readInt());
            byte[] receivedCommand = receiver.decryptNextServerFrame(
                    AvailableServerCommandMessage.ID);
            ByteReader rc = new ByteReader(receivedCommand);
            assertEquals(AvailableServerCommandMessage.CMD_RECEIVED_ALLIANCE_UNIT, rc.readInt());
            assertEquals("NoNameYet", rc.readString());

            ParsedStream updatedReceiver = parseStream(receiver.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(1, updatedReceiver.donatedTroop());
            ParsedStream updatedDonor = parseStream(donor.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(1, updatedDonor.donatedTroop());

            assertEquals(1, accountStore.findPlayer(receiverId).allianceUnits().size());
            assertEquals(1, accountStore.findPlayer(donorId).account().clanDonated());
            assertEquals(1, accountStore.findPlayer(receiverId).account().clanReceived());
            assertEquals(0, accountStore.findPlayer(donorId).unitCount(4_000_001));
        } finally {
            server.close();
        }
    }

    @Test
    void friendlyChallengeAndWarStubKeepArmyTrophiesAndResourcesUnchanged() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore accountStore = AccountStore.open(playersDir);
        ClanStore clanStore = ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        long defenderId = 750_001L;
        long attackerId = 750_002L;
        try (TestClient defender = new TestClient(port);
             TestClient attacker = new TestClient(port)) {
            login(defender, defenderId, "token-def", 24, 61);
            long clanId = createClan(defender, "FriendlyClan");
            login(attacker, attackerId, "token-att", 24, 71);
            joinClan(attacker, clanId);
            consumerJoinEvent(defender);

            // 574 ChallangeCommand posts a Friendly Challenge stream entry (layout 2).
            defender.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1,
                    new ByteWriter().writeInt(574).writeString("Friendly duel")
                            .writeByte(2).toByteArray()));
            ParsedStream challenge = parseStream(defender.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(Clan.STREAM_CHALLENGE, challenge.type());
            assertEquals("Friendly duel", challenge.message());
            parseStream(attacker.decryptNextServerFrame(AllianceStreamEntryMessage.ID));

            // 14120 ChallangeAttack starts the training battle against the clanmate base.
            attacker.sendEncryptedFrame(14_120,
                    new ByteWriter().writeInt(0).writeInt(challenge.id()).toByteArray());
            byte[] enemy = attacker.decryptNextServerFrame(EnemyHomeDataMessage.ID);
            ByteReader er = new ByteReader(enemy);
            assertEquals(100, er.readInt());
            assertEquals(-1, er.readInt());
            er.readInt();
            var home = PacketTestSupport.readClientHome(er);
            assertEquals(defenderId, home.homeId());

            PlayerState attackerState = accountStore.findPlayer(attackerId);
            attackerState.addTroop(4_000_001, 2);
            attackerState.replaceAccount(attackerState.account()
                    .withResources(12_345, 23_456, 0).withTrophies(321));
            int gemsBefore = attackerState.account().gems();

            // Deploying in a Friendly Challenge does not consume the attacker's army.
            attacker.sendEncryptedFrame(ExecuteCommandsMessage.ID, executePayload(1,
                    new ByteWriter().writeInt(600).writeInt(10).writeInt(10)
                            .writeInt(4_000_001).writeUInt(0).toByteArray()));
            attacker.sendKeepAliveAndExpectOk();
            assertEquals(2, attackerState.unitCount(4_000_001));

            attacker.sendEncryptedFrame(GoHomeMessage.ID,
                    new ByteWriter().writeInt(0).toByteArray());
            // No 24411 stream entry: 24101 is the next frame directly.
            byte[] ownHome = attacker.decryptNextServerFrame(OwnHomeDataMessage.ID);
            OwnHomeInfo parsed = PacketTestSupport.parseOwnHomeData(ownHome,
                    attackerState.account(),
                    java.util.List.of(new PacketTestSupport.Slot(4_000_001, 2)),
                    java.util.List.of());
            assertEquals(12_345, parsed.avatar().gold());
            assertEquals(23_456, parsed.avatar().elixir());
            assertEquals(gemsBefore, parsed.avatar().gems());
            assertEquals(2, attackerState.unitCount(4_000_001));
            assertEquals(321, attackerState.account().trophies());

            // Safe Clan Wars stub: war packets answer with a clan-chat system message, no crash.
            defender.sendEncryptedFrame(14_317, new byte[0]);
            ParsedStream war = parseStream(defender.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals(Clan.STREAM_CHAT, war.type());
            assertEquals("System", war.senderName());
            assertEquals("Clan Wars are disabled on this LAN server. Use Friendly Challenges!",
                    war.message());

            defender.sendEncryptedFrame(14_321, new byte[0]);
            ParsedStream war2 = parseStream(defender.decryptNextServerFrame(
                    AllianceStreamEntryMessage.ID));
            assertEquals("Clan Wars are disabled on this LAN server. Use Friendly Challenges!",
                    war2.message());
        } finally {
            server.close();
        }
    }

    private static void login(TestClient client, long userId, String token, int seqLen, int seqStart)
            throws Exception {
        client.handshake();
        client.sendLogin(userId, token, "ru-RU", sequence(seqLen, seqStart));
        client.readLoginOk(userId, token, "RU", 8, 709, 16);
        client.readOwnHomeData(userId);
    }

    private static long createClan(TestClient client, String name) throws Exception {
        byte[] create = new ByteWriter()
                .writeString(name)
                .writeString("desc")
                .writeInt(1000)
                .writeInt(0)
                .writeInt(0)
                .writeInt(0)
                .writeInt(32000001)
                .writeByte(0)
                .toByteArray();
        client.sendEncryptedFrame(14_301, create);
        byte[] joined = client.decryptNextServerFrame(AvailableServerCommandMessage.ID);
        ByteReader reader = new ByteReader(joined);
        assertEquals(AvailableServerCommandMessage.CMD_JOINED_ALLIANCE, reader.readInt());
        long clanId = reader.readLong();
        byte[] roleUpdate = client.decryptNextServerFrame(AvailableServerCommandMessage.ID);
        assertEquals(AvailableServerCommandMessage.CMD_ALLIANCE_ROLE_UPDATE,
                new ByteReader(roleUpdate).readInt());
        return clanId;
    }

    private static void joinClan(TestClient client, long clanId) throws Exception {
        client.sendEncryptedFrame(14_305, new ByteWriter().writeLong(clanId).toByteArray());
        client.decryptNextServerFrame(AvailableServerCommandMessage.ID);
        client.decryptNextServerFrame(AvailableServerCommandMessage.ID);
        client.decryptNextServerFrame(AllianceStreamMessage.ID);
        consumerJoinEvent(client);
    }

    private static void consumerJoinEvent(TestClient client) throws Exception {
        byte[] body = client.decryptNextServerFrame(AllianceStreamEntryMessage.ID);
        ParsedStream event = parseStream(body);
        assertEquals(Clan.STREAM_EVENT, event.type());
        assertEquals(Clan.EVENT_JOIN, event.eventType());
    }

    private static byte[] executePayload(int count, byte[] commands) {
        return new ByteWriter()
                .writeInt(100)
                .writeInt(0)
                .writeInt(count)
                .writeBytes(commands)
                .toByteArray();
    }

    private static ParsedStream parseStream(byte[] body) {
        ByteReader r = new ByteReader(body);
        int type = r.readInt();
        assertEquals(0, r.readInt());
        int id = r.readInt();
        assertEquals(3, r.readByte());
        long senderId = r.readLong();
        long homeId = r.readLong();
        String senderName = r.readString();
        r.readInt(); // sender level
        r.readInt(); // league
        r.readInt(); // role
        r.readInt(); // age
        String message = "";
        int eventType = 0;
        String avatarName = "";
        int maxTroop = 0;
        int donatedTroop = 0;
        switch (type) {
            case Clan.STREAM_CHAT -> message = r.readString();
            case Clan.STREAM_CHALLENGE -> {
                message = r.readString();
                r.readInt();
            }
            case Clan.STREAM_EVENT -> {
                eventType = r.readInt();
                r.readLong();
                avatarName = r.readString();
            }
            case Clan.STREAM_TROOP_REQUEST -> {
                r.readInt(); // rid
                maxTroop = r.readInt();
                r.readInt(); // max spell
                donatedTroop = r.readInt();
                r.readInt(); // donated spell
                int donators = r.readInt();
                assertTrue(donators >= 0);
                for (int i = 0; i < donators; i++) {
                    r.readLong();
                    r.readInt();
                }
                int hasMessage = r.readByte();
                if (hasMessage == 1) {
                    message = r.readString();
                }
                int components = r.readInt();
                for (int i = 0; i < components; i++) {
                    r.readInt();
                    r.readInt();
                    r.readInt();
                }
            }
            default -> throw new AssertionError("unknown stream type " + type);
        }
        return new ParsedStream(type, id, senderId, senderName, message, eventType,
                avatarName, maxTroop, donatedTroop);
    }
}

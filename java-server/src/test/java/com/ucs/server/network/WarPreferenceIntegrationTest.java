package com.ucs.server.network;

import com.ucs.server.config.ServerConfig;
import com.ucs.server.data.GameData;
import com.ucs.server.json.Json;
import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.packets.AllianceDataMessage;
import com.ucs.server.packets.AvailableServerCommandMessage;
import com.ucs.server.packets.AvatarProfileMessage;
import com.ucs.server.packets.ClientAvatarEncoder;
import com.ucs.server.packets.ExecuteCommandsMessage;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.AvatarInfo;
import com.ucs.server.network.LoginFlowIntegrationTest.TestClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.ucs.server.network.LoginFlowIntegrationTest.findFreePort;
import static com.ucs.server.network.LoginFlowIntegrationTest.sequence;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WarPreferenceIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void accountWarPreferenceIsEncodedInClientAvatarAndAvatarProfile() {
        Account red = Account.starter(900_001L, "tok", "EN").withWarPreference(0);
        assertEquals(0, red.warPreference());
        assertEquals(1, Account.starter(900_002L, "tok", "EN").warPreference());
        assertEquals(1, red.withWarPreference(7).warPreference());

        PacketTestSupport.parseAvatar(
                new ByteReader(ClientAvatarEncoder.encode(red)), red);

        PlayerState player = PlayerState.starter(red, """
                {"buildings":[{"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20}],
                 "obstacles":[],"traps":[],"decos":[]}
                """, GameData.getDefault(), new MutableClock(1_800_000_000L));
        byte[] profile = AvatarProfileMessage.encode(player);
        ByteReader reader = new ByteReader(profile);
        assertEquals(0, player.account().warPreference());
        PacketTestSupport.parseAvatar(reader, player.account());
        // Remaining compressed village + trailing stats are present; just verify non-empty.
        assertTrue(reader.remaining() > 0);
    }

    @Test
    void command570TogglesAndRequestsImmediateSave() {
        PlayerState player = PlayerState.starter(Account.starter(900_003L, "tok", "EN"), """
                {"buildings":[{"data":1000001,"id":500000000,"lvl":10,"x":20,"y":20}],
                 "obstacles":[],"traps":[],"decos":[]}
                """, GameData.getDefault(), new MutableClock(1_800_000_000L));
        assertEquals(1, player.warPreference());

        byte[] commands = new ByteWriter()
                .writeInt(570).writeInt(0).writeInt(0)
                .toByteArray();
        byte[] frame = new ByteWriter()
                .writeInt(1).writeInt(0).writeInt(1).writeBytes(commands).toByteArray();
        CommandDispatcherResult result = run(frame, player);
        assertEquals(1, result.processed());
        assertTrue(result.immediateSave());
        assertEquals(0, player.warPreference());

        frame = new ByteWriter()
                .writeInt(2).writeInt(0).writeInt(1).writeBytes(commands).toByteArray();
        run(frame, player);
        assertEquals(1, player.warPreference());
    }

    @Test
    void packet14701PersistsWarPreferenceAndUpdates24111And24301() throws Exception {
        Path playersDir = tempDir.resolve("players");
        Path clansDir = tempDir.resolve("clans");
        AccountStore accountStore = AccountStore.open(playersDir);
        var clanStore = com.ucs.server.model.ClanStore.open(clansDir);
        int port = findFreePort();
        NetworkServer server = new NetworkServer(
                new ServerConfig(port, "8.709.16", 10, false), accountStore, clanStore);
        server.start();
        long userId = 910_001L;
        String token = "token-war";
        try (TestClient client = new TestClient(port)) {
            client.handshake();
            client.sendLogin(userId, token, "ru-RU", sequence(24, 51));
            client.readLoginOk(userId, token, "RU", 8, 709, 16);
            client.readOwnHomeData(userId);

            byte[] create = new ByteWriter()
                    .writeString("WarClan")
                    .writeString("desc")
                    .writeInt(1000)
                    .writeInt(0)
                    .writeInt(0)
                    .writeInt(1)
                    .writeInt(32000001)
                    .writeByte(0)
                    .toByteArray();
            client.sendEncryptedFrame(14_301, create);
            byte[] joined = client.decryptNextServerFrame(AvailableServerCommandMessage.ID);
            ByteReader joinedReader = new ByteReader(joined);
            assertEquals(AvailableServerCommandMessage.CMD_JOINED_ALLIANCE, joinedReader.readInt());
            long clanId = joinedReader.readLong();
            client.decryptNextServerFrame(AvailableServerCommandMessage.ID); // role update

            // 14701 with status 0 (red) -> 24111 command 14 + status 0.
            client.sendEncryptedFrame(14_701, new ByteWriter().writeInt(0).writeInt(0).toByteArray());
            ByteReader warStatus = new ByteReader(
                    client.decryptNextServerFrame(AvailableServerCommandMessage.ID));
            assertEquals(AvailableServerCommandMessage.CMD_WAR_PREFERENCE, warStatus.readInt());
            assertEquals(0, warStatus.readInt());
            assertEquals(0, warStatus.readInt());
            assertTrue(warStatus.endOfStream());

            Map<String, Object> saved = Json.parseObject(
                    Files.readString(playersDir.resolve(userId + ".json"), StandardCharsets.UTF_8));
            assertEquals(0, Json.getInt(Json.getObject(saved, "account"), "warPreference", -1));

            // 24301 AllianceData: member entry carries war opt-in 0.
            client.sendEncryptedFrame(14_302, new ByteWriter().writeLong(clanId).toByteArray());
            byte[] refreshed = client.decryptNextServerFrame(AllianceDataMessage.ID);
            assertEquals(0, memberWarOptIn(refreshed));

            // 24334 AvatarProfile (own profile) carries war preference 0 in ClientAvatar.
            client.sendEncryptedFrame(14_325,
                    new ByteWriter().writeLong(userId).writeBoolean(false).toByteArray());
            byte[] profile = client.decryptNextServerFrame(AvatarProfileMessage.ID);
            PlayerState state = accountStore.findPlayer(userId);
            assertEquals(0, state.account().warPreference());
            PacketTestSupport.parseAvatar(new ByteReader(profile), state.account());

            // Toggle back via 570 inside 14102 -> green 1, saved.
            byte[] commands = new ByteWriter()
                    .writeInt(570).writeInt(0).writeInt(0)
                    .toByteArray();
            byte[] execute = new ByteWriter()
                    .writeInt(3).writeInt(0).writeInt(1).writeBytes(commands).toByteArray();
            client.sendEncryptedFrame(ExecuteCommandsMessage.ID, execute);
            ByteReader back = new ByteReader(
                    client.decryptNextServerFrame(AvailableServerCommandMessage.ID));
            assertEquals(AvailableServerCommandMessage.CMD_WAR_PREFERENCE, back.readInt());
            assertEquals(1, back.readInt());
            assertEquals(0, back.readInt());
            Map<String, Object> savedAgain = Json.parseObject(
                    Files.readString(playersDir.resolve(userId + ".json"), StandardCharsets.UTF_8));
            assertEquals(1, Json.getInt(Json.getObject(savedAgain, "account"), "warPreference", -1));
            var clan = clanStore.find(clanId).orElseThrow();
            assertEquals(1, clan.member(userId).warOptIn());
        } finally {
            server.close();
        }
    }

    private record CommandDispatcherResult(int processed, boolean immediateSave) {
    }

    private static CommandDispatcherResult run(byte[] frame, PlayerState player) {
        var result = com.ucs.server.game.CommandDispatcher.process(
                ExecuteCommandsMessage.decode(frame), player);
        return new CommandDispatcherResult(result.processed(), result.immediateSaveRequested());
    }

    private static int memberWarOptIn(byte[] allianceData) {
        ByteReader r = new ByteReader(allianceData);
        r.readLong(); // id
        r.readString(); // name
        for (int i = 0; i < 15; i++) {
            r.readInt();
        }
        r.readByte(); // warLogPublic
        r.readByte(); // friendlyWar
        r.readString(); // description
        r.readInt();
        r.readByte();
        r.readInt();
        r.readByte();
        int memberCount = r.readInt();
        assertEquals(1, memberCount);
        r.readLong(); // userId
        r.readString(); // name
        r.readInt(); // role
        r.readInt(); // level
        r.readInt(); // league
        r.readInt(); // trophies
        r.readInt(); // donated
        r.readInt(); // received
        r.readInt(); // order
        r.readInt(); // previous order
        r.readInt(); // age
        r.readInt(); // cooldown
        return r.readInt();
    }
}

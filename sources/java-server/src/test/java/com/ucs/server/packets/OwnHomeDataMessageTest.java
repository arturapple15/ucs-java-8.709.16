package com.ucs.server.packets;

import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.AvatarInfo;
import com.ucs.server.testsupport.PacketTestSupport.OwnHomeInfo;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OwnHomeDataMessageTest {

    @Test
    void encodesOwnHomeData24101WithStartingHomeStarterVillage() throws IOException {
        AccountStore store = new AccountStore();
        Account account = store.login(424_242L, 0L, "token-abc", "ru-RU");
        long now = 1_800_000_000L;

        byte[] first = OwnHomeDataMessage.encode(account, store.villageJson(), now);
        byte[] second = OwnHomeDataMessage.encode(account, store.villageJson(), now);
        assertArrayEquals(first, second, "encoding must be deterministic for fixed inputs");

        OwnHomeInfo home = PacketTestSupport.parseOwnHomeData(first, account);

        assertEquals(OwnHomeDataMessage.ID, 24101);
        assertEquals(now, home.unixTime());
        assertEquals(424_242L, home.homeId());
        assertEquals(OwnHomeDataMessage.DEFAULT_SHIELD_TIME, home.shieldTime());
        assertEquals(OwnHomeDataMessage.DEFAULT_PROTECTION_TIME, home.protectionTime());
        assertEquals(OwnHomeDataMessage.DEFAULT_TIME_OUT, home.timeout());
        assertEquals(0, home.warMode());

        // Village JSON is exactly the resource copied from the client offline data.
        assertEquals(loadResource(), home.villageJson());
        assertEquals(store.villageJson(), home.villageJson());
        assertTrue(home.villageJson().contains("\"data\": 1000001"));
        assertEquals("{\"event\":[]}", home.eventsJson());

        AvatarInfo avatar = home.avatar();
        assertEquals(424_242L, avatar.userId());
        assertEquals(424_242L, avatar.currentHomeId());
        assertEquals(0, avatar.townHallLevel());
        assertEquals("NoNameYet", avatar.name());
        assertEquals(1, avatar.avatarLevel());
        assertEquals(1_000, avatar.gems());
        assertEquals(10_000, avatar.gold());
        assertEquals(10_000, avatar.elixir());
        assertEquals(0, avatar.darkElixir());
        assertEquals(0, avatar.tutorialSteps());
        assertEquals(50, avatar.npcCount());

        // Static account-only encoder has no village context, so it keeps the legacy TH11 caps.
        assertEquals(List.of(
                new PacketTestSupport.Slot(ClientAvatarEncoder.RESOURCE_GOLD, 10_000_000),
                new PacketTestSupport.Slot(ClientAvatarEncoder.RESOURCE_ELIXIR, 10_000_000),
                new PacketTestSupport.Slot(ClientAvatarEncoder.RESOURCE_DARK_ELIXIR, 200_000),
                new PacketTestSupport.Slot(ClientAvatarEncoder.RESOURCE_WAR_GOLD, 2_000_000),
                new PacketTestSupport.Slot(ClientAvatarEncoder.RESOURCE_WAR_ELIXIR, 2_000_000),
                new PacketTestSupport.Slot(ClientAvatarEncoder.RESOURCE_WAR_DARK_ELIXIR, 10_000)), avatar.resourceCaps());

        assertEquals(List.of(
                new PacketTestSupport.Slot(3_000_001, 10_000),
                new PacketTestSupport.Slot(3_000_002, 10_000),
                new PacketTestSupport.Slot(3_000_003, 0),
                new PacketTestSupport.Slot(3_000_000, 1_000)), avatar.resources());
    }

    @Test
    void clientHomeContainsTwoCompressedStrings() {
        String village = "{\"exp_ver\":1,\"buildings\":[]}";
        byte[] encoded = ClientHome.encode(7L, 0, 0, 7200, village);
        com.ucs.server.protocol.ByteReader reader = new com.ucs.server.protocol.ByteReader(encoded);

        assertEquals(7L, reader.readLong());
        assertEquals(0, reader.readInt());
        assertEquals(0, reader.readInt());
        assertEquals(7200, reader.readInt());
        assertEquals(village, PacketTestSupport.readCompressedString(reader));
        assertEquals("{\"event\":[]}", PacketTestSupport.readCompressedString(reader));
        assertTrue(reader.endOfStream());
    }

    private static String loadResource() throws IOException {
        try (InputStream in = OwnHomeDataMessageTest.class.getResourceAsStream("/offlinedata/starting_home_with_obstacles.json")) {
            assertNotNull(in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

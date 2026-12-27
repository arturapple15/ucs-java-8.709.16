package com.ucs.server.packets;

import com.ucs.server.testsupport.PacketTestSupport;
import com.ucs.server.testsupport.PacketTestSupport.BattleStreamInfo;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AvatarStreamMessageTest {

    @Test
    void loginUpdatePayloadIsEmptyBattleCount() {
        byte[] payload = AvatarStreamMessage.encodeEmpty();
        BattleStreamInfo stream = PacketTestSupport.parseBattleStream(payload);
        assertEquals(0, stream.count());
        assertEquals(4, payload.length);
    }

    @Test
    void multiplayerGoHomeEncodesUpdateFalseBattleEntryExactlyLikeCSharp() {
        String resultJson = "{\"loot\":[[3000001,50]],\"stats\":{\"townhallDestroyed\":true}}";
        AvatarStreamMessage.BattleEntry entry = AvatarStreamMessage.BattleEntry.attacked(
                1L, 0x00000001_00000002L, "Victim", 7, resultJson);

        byte[] payload = AvatarStreamMessage.encodeBattle(entry);
        BattleStreamInfo stream = PacketTestSupport.parseBattleStream(payload);

        assertEquals(1, stream.count());
        assertEquals(AvatarStreamMessage.TYPE_ATTACKED, stream.type());
        assertEquals(1L, stream.id());
        assertEquals(1, stream.opponentHighId());
        assertEquals(2, stream.opponentLowId());
        assertEquals("Victim", stream.opponentName());
        assertEquals(7, stream.opponentLevel());
        assertEquals(0, stream.ageSeconds());
        assertEquals(2, stream.newFlag());
        assertEquals(resultJson, stream.resultJson());
        assertTrue(payload.length > 60, "entry carries the C# trailer fields");
    }
}

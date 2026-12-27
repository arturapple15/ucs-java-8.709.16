package com.ucs.server.packets;

import com.ucs.server.data.GameData;
import com.ucs.server.model.Account;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteReader;
import com.ucs.server.protocol.ByteWriter;
import com.ucs.server.testsupport.MutableClock;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangeAvatarNameTest {

    private static final String EMPTY_VILLAGE = "{\"exp_ver\":1,\"buildings\":[],\"obstacles\":[],\"traps\":[],\"decos\":[]}";

    @Test
    void decodes10212NameAndValidatesLength() {
        byte[] payload = new ByteWriter().writeString("WarChief").toByteArray();
        assertEquals("WarChief", ChangeAvatarNameMessage.decode(payload));

        assertTrue(ChangeAvatarNameMessage.isValidName("A"));
        assertTrue(ChangeAvatarNameMessage.isValidName("123456789012345"));
        assertFalse(ChangeAvatarNameMessage.isValidName("1234567890123456"));
        assertFalse(ChangeAvatarNameMessage.isValidName(""));
        assertFalse(ChangeAvatarNameMessage.isValidName(null));
    }

    @Test
    void renameUpdatesProfileTutorialAndCounters() {
        MutableClock clock = new MutableClock(1_800_000_000L);
        Account account = Account.starter(424_242L, "token", "EN");
        PlayerState player = PlayerState.starter(account, EMPTY_VILLAGE, GameData.getDefault(), clock);
        assertEquals(2, player.nameChangesLeft());
        player.clearDirty();

        player.rename("WarChief");

        assertEquals("WarChief", player.account().name());
        assertEquals(13, player.account().tutorialSteps());
        assertTrue(player.account().nameChosen());
        assertEquals(1, player.nameChangesLeft());
        assertTrue(player.dirty());

        player.rename("SecondName");
        assertEquals(0, player.nameChangesLeft());
    }

    @Test
    void encodes24111AvatarNameChangeOk() {
        byte[] body = AvatarNameChangeOkMessage.encode("WarChief");
        ByteReader reader = new ByteReader(body);

        assertEquals(3, reader.readInt());
        assertEquals("WarChief", reader.readString());
        assertEquals(1, reader.readInt());
        assertEquals(-1, reader.readInt());
        assertTrue(reader.endOfStream());
    }
}

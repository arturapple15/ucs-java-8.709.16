package com.ucs.server.packets;

import com.ucs.server.model.Account;
import com.ucs.server.model.AccountStore;
import com.ucs.server.model.PlayerState;
import com.ucs.server.protocol.ByteWriter;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 20105 FriendListMessage.
 *
 * <p>For an empty list the C# reference layout is preserved exactly:
 * {@code int32 0, int32 0, int32 0} (two zero headers + empty DataSlots count). With stored
 * friends/requests the three leading integers are the section counts followed by entries:
 * friends ({@code long id, string name, int level, int league, int trophies, int warPref}),
 * incoming requests and outgoing requests ({@code long id, string name, int level, int league,
 * int trophies}).</p>
 */
public final class FriendListMessage {

    public static final int ID = 20_105;

    private FriendListMessage() {
    }

    public record FriendEntry(long userId, String name, int avatarLevel, int leagueId,
                              int trophies, int warPreference) {
        public FriendEntry {
            name = name == null ? "" : name;
            warPreference = warPreference == 0 ? 0 : 1;
        }
    }

    public static byte[] encodeEmpty() {
        return new ByteWriter(12).writeInt(0).writeInt(0).writeInt(0).toByteArray();
    }

    public static byte[] encode(List<FriendEntry> friends,
                                List<FriendEntry> incomingRequests,
                                List<FriendEntry> outgoingRequests) {
        List<FriendEntry> friendList = friends == null ? com.ucs.server.util.Compat.listOf() : friends;
        List<FriendEntry> incoming = incomingRequests == null ? com.ucs.server.util.Compat.listOf() : incomingRequests;
        List<FriendEntry> outgoing = outgoingRequests == null ? com.ucs.server.util.Compat.listOf() : outgoingRequests;
        ByteWriter data = new ByteWriter(32 + (friendList.size() + incoming.size()
                + outgoing.size()) * 48);
        data.writeInt(friendList.size());
        for (FriendEntry entry : friendList) {
            data.writeLong(entry.userId());
            data.writeString(entry.name());
            data.writeInt(entry.avatarLevel());
            data.writeInt(entry.leagueId());
            data.writeInt(entry.trophies());
            data.writeInt(entry.warPreference());
        }
        data.writeInt(incoming.size());
        for (FriendEntry entry : incoming) {
            data.writeLong(entry.userId());
            data.writeString(entry.name());
            data.writeInt(entry.avatarLevel());
            data.writeInt(entry.leagueId());
            data.writeInt(entry.trophies());
        }
        data.writeInt(outgoing.size());
        for (FriendEntry entry : outgoing) {
            data.writeLong(entry.userId());
            data.writeString(entry.name());
            data.writeInt(entry.avatarLevel());
            data.writeInt(entry.leagueId());
            data.writeInt(entry.trophies());
        }
        return data.toByteArray();
    }

    /** Builds the payload for {@code player}, resolving offline profiles from {@code store}. */
    public static byte[] encode(PlayerState player, AccountStore store) {
        if (player == null) {
            return encodeEmpty();
        }
        List<FriendEntry> friends = resolve(player.friends(), store);
        List<FriendEntry> incoming = resolve(player.incomingFriendRequests(), store);
        List<FriendEntry> outgoing = resolve(player.outgoingFriendRequests(), store);
        if (friends.isEmpty() && incoming.isEmpty() && outgoing.isEmpty()) {
            return encodeEmpty();
        }
        return encode(friends, incoming, outgoing);
    }

    private static List<FriendEntry> resolve(Set<Long> ids, AccountStore store) {
        List<FriendEntry> result = new ArrayList<>();
        if (ids == null) {
            return result;
        }
        for (Long id : ids) {
            if (id == null || id <= 0L) {
                continue;
            }
            Account account = null;
            if (store != null) {
                PlayerState state = store.findPlayer(id);
                if (state == null) {
                    state = store.findOrLoadPlayer(id);
                }
                if (state != null) {
                    account = state.account();
                }
            }
            if (account == null) {
                result.add(new FriendEntry(id, "", 1, 0, 0, 1));
            } else {
                result.add(new FriendEntry(id, account.name(), account.avatarLevel(),
                        account.leagueId(), account.trophies(), account.warPreference()));
            }
        }
        return result;
    }
}

package com.ucs.server.network;

import com.ucs.server.model.PlayerState;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Server-wide LAN chat/clan registry. Delivery schedules encryption/write on the target
 * channel's event loop so each connection's SessionCrypto nonce sequence stays serialized.
 */
final class ChatHub {

    interface Connection {
        void deliverChat(int messageId, byte[] plaintextBody);

        default long userId() {
            return 0L;
        }

        default PlayerState currentPlayer() {
            return null;
        }
    }

    private final CopyOnWriteArrayList<Connection> connections = new CopyOnWriteArrayList<>();

    void register(Connection connection) {
        if (connection != null) {
            connections.addIfAbsent(connection);
        }
    }

    void unregister(Connection connection) {
        if (connection != null) {
            connections.remove(connection);
        }
    }

    void broadcast(int messageId, byte[] plaintextBody) {
        for (Connection connection : connections) {
            try {
                connection.deliverChat(messageId, plaintextBody);
            } catch (RuntimeException ignored) {
                // A broken connection must not block delivery to other players.
            }
        }
    }

    /** Broadcasts to every online member of {@code clanId}, optionally skipping one user. */
    void broadcastToClan(long clanId, int messageId, byte[] plaintextBody, long excludeUserId) {
        if (clanId <= 0) {
            return;
        }
        for (Connection connection : connections) {
            try {
                PlayerState state = connection.currentPlayer();
                if (state != null && state.account().clanId() == clanId
                        && state.account().userId() != excludeUserId) {
                    connection.deliverChat(messageId, plaintextBody);
                }
            } catch (RuntimeException ignored) {
                // Ignore a broken recipient.
            }
        }
    }

    boolean deliverToPlayer(long userId, int messageId, byte[] plaintextBody) {
        boolean delivered = false;
        for (Connection connection : connections) {
            try {
                PlayerState state = connection.currentPlayer();
                if (state != null && state.account().userId() == userId) {
                    connection.deliverChat(messageId, plaintextBody);
                    delivered = true;
                }
            } catch (RuntimeException ignored) {
                // Ignore a broken recipient.
            }
        }
        return delivered;
    }

    boolean isClanMemberOnline(long clanId, long excludeUserId) {
        if (clanId <= 0) {
            return false;
        }
        for (Connection connection : connections) {
            PlayerState state = connection.currentPlayer();
            if (state != null && state.account().clanId() == clanId
                    && state.account().userId() != excludeUserId) {
                return true;
            }
        }
        return false;
    }

    boolean isOnline(long userId) {
        for (Connection connection : connections) {
            PlayerState state = connection.currentPlayer();
            if (state != null && state.account().userId() == userId) {
                return true;
            }
        }
        return false;
    }

    int connectionCount() {
        return connections.size();
    }
}

package server.websocket;

import websocket.WebSocketJson;
import websocket.messages.ServerMessage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active WebSocket sessions per game and delivers ordered messages safely.
 */
public class ConnectionManager {
    private final Object registryLock = new Object();
    private final Map<Integer, Map<String, TrackedConnection>> gameConnections = new HashMap<>();
    private final Map<String, Integer> sessionGames = new HashMap<>();
    private final Map<Integer, Object> gameBroadcastLocks = new ConcurrentHashMap<>();

    /**
     * Registers or updates a session's subscription to the specified game.
     *
     * @return {@code true} if this session was not already subscribed to {@code gameID} as {@code username}
     */
    public boolean add(int gameID, String username, ClientConnection connection) {
        synchronized (registryLock) {
            Integer existingGame = sessionGames.get(connection.id());
            boolean alreadySameSubscription = existingGame != null && existingGame == gameID
                    && sameUsernameLocked(gameID, connection.id(), username);
            removeLocked(connection.id());
            gameConnections
                    .computeIfAbsent(gameID, ignored -> new LinkedHashMap<>())
                    .put(connection.id(), new TrackedConnection(connection, username));
            sessionGames.put(connection.id(), gameID);
            return !alreadySameSubscription;
        }
    }

    /**
     * Registers a session in a game, sends its initial {@code LOAD_GAME} payload, and notifies other
     * participants when this session newly joins the game.
     */
    public void connectSession(
            int gameID, String username, ClientConnection connection,
            ServerMessage loadMessage, ServerMessage joinNotification) {
        Object lock = gameBroadcastLocks.computeIfAbsent(gameID, ignored -> new Object());
        synchronized (lock) {
            boolean newlyJoined = add(gameID, username, connection);
            sendToConnection(connection, loadMessage);
            if (newlyJoined && joinNotification != null) {
                broadcastSnapshot(gameID, connection.id(), List.of(WebSocketJson.toJson(joinNotification)));
            }
        }
    }

    /**
     * Removes a session from any active game subscription.
     */
    public void remove(String sessionId) {
        if (sessionId == null) {
            return;
        }
        synchronized (registryLock) {
            removeLocked(sessionId);
        }
    }

    /**
     * Removes a departing session from {@code gameID} and broadcasts its departure notification
     * to the remaining participants under that game's broadcast lock.
     */
    public void leaveSession(int gameID, String sessionId, ServerMessage leaveNotification) {
        String payload = leaveNotification == null ? null : WebSocketJson.toJson(leaveNotification);
        Object lock = gameBroadcastLocks.computeIfAbsent(gameID, ignored -> new Object());
        synchronized (lock) {
            remove(sessionId);
            if (payload != null) {
                broadcastSnapshot(gameID, sessionId, List.of(payload));
            }
        }
    }

    /**
     * Returns whether the given session is currently subscribed to the specified game.
     */
    public boolean isConnected(int gameID, String sessionId) {
        if (sessionId == null) {
            return false;
        }
        synchronized (registryLock) {
            Integer trackedGame = sessionGames.get(sessionId);
            return trackedGame != null && trackedGame == gameID;
        }
    }

    /**
     * Returns the username associated with a subscribed session in the specified game, or {@code null}.
     */
    public String connectedUsername(int gameID, String sessionId) {
        if (sessionId == null) {
            return null;
        }
        synchronized (registryLock) {
            Map<String, TrackedConnection> connections = gameConnections.get(gameID);
            if (connections == null) {
                return null;
            }
            TrackedConnection tracked = connections.get(sessionId);
            return tracked == null ? null : tracked.username();
        }
    }

    /**
     * Sends a single message directly to one client connection.
     */
    public void sendToConnection(ClientConnection connection, ServerMessage message) {
        if (connection == null || message == null || !connection.isOpen()) {
            return;
        }
        String payload = WebSocketJson.toJson(message);
        try {
            connection.sendText(payload);
        } catch (IOException exception) {
            remove(connection.id());
        }
    }

    /**
     * Sends one or more messages in order to all open connections in a game, optionally excluding one session.
     */
    public void broadcastToGame(int gameID, String excludeSessionId, ServerMessage... messages) {
        if (messages == null || messages.length == 0) {
            return;
        }
        List<String> payloads = serializeAll(messages);
        Object lock = gameBroadcastLocks.computeIfAbsent(gameID, ignored -> new Object());
        synchronized (lock) {
            broadcastSnapshot(gameID, excludeSessionId, payloads);
        }
    }

    private void broadcastSnapshot(int gameID, String excludeSessionId, List<String> payloads) {
        List<TrackedConnection> targets = snapshot(gameID);
        for (TrackedConnection entry : targets) {
            if (entry.connection().id().equals(excludeSessionId)) {
                continue;
            }
            deliverSequence(gameID, entry, payloads);
        }
    }

    /**
     * Sends one or more messages in order to every open connection in a game.
     */
    public void broadcastToAll(int gameID, ServerMessage... messages) {
        broadcastToGame(gameID, null, messages);
    }

    /**
     * Atomically delivers a move's {@code LOAD_GAME} to every participant, the move notification
     * to other participants, and any trailing status notifications to every participant.
     */
    public void broadcastMoveOutcome(
            int gameID,
            String moverSessionId,
            ServerMessage loadGame,
            ServerMessage moveNotification,
            ServerMessage... trailingToAll) {
        String loadPayload = WebSocketJson.toJson(loadGame);
        String movePayload = moveNotification == null ? null : WebSocketJson.toJson(moveNotification);
        List<String> trailingPayloads = trailingToAll == null ? List.of() : serializeAll(trailingToAll);

        Object lock = gameBroadcastLocks.computeIfAbsent(gameID, ignored -> new Object());
        synchronized (lock) {
            List<TrackedConnection> targets = snapshot(gameID);
            for (TrackedConnection entry : targets) {
                List<String> sequence = new ArrayList<>(2 + trailingPayloads.size());
                sequence.add(loadPayload);
                if (movePayload != null && !entry.connection().id().equals(moverSessionId)) {
                    sequence.add(movePayload);
                }
                sequence.addAll(trailingPayloads);
                deliverSequence(gameID, entry, sequence);
            }
        }
    }

    private List<String> serializeAll(ServerMessage[] messages) {
        List<String> payloads = new ArrayList<>(messages.length);
        for (ServerMessage message : messages) {
            payloads.add(WebSocketJson.toJson(message));
        }
        return payloads;
    }

    private void deliverSequence(int gameID, TrackedConnection entry, List<String> payloads) {
        ClientConnection connection = entry.connection();
        if (!connection.isOpen()) {
            removeIfSame(gameID, entry);
            return;
        }
        for (String payload : payloads) {
            try {
                connection.sendText(payload);
            } catch (IOException exception) {
                removeIfSame(gameID, entry);
                return;
            }
        }
    }

    private List<TrackedConnection> snapshot(int gameID) {
        synchronized (registryLock) {
            Map<String, TrackedConnection> connections = gameConnections.get(gameID);
            if (connections == null || connections.isEmpty()) {
                return List.of();
            }
            return List.copyOf(connections.values());
        }
    }

    private void removeIfSame(int gameID, TrackedConnection expected) {
        synchronized (registryLock) {
            Map<String, TrackedConnection> connections = gameConnections.get(gameID);
            if (connections == null) {
                return;
            }
            TrackedConnection current = connections.get(expected.connection().id());
            if (current != null && current.connection() == expected.connection()) {
                removeLocked(expected.connection().id());
            }
        }
    }

    private void removeLocked(String sessionId) {
        Integer previousGame = sessionGames.remove(sessionId);
        if (previousGame == null) {
            return;
        }
        Map<String, TrackedConnection> connections = gameConnections.get(previousGame);
        if (connections != null) {
            connections.remove(sessionId);
            if (connections.isEmpty()) {
                gameConnections.remove(previousGame);
            }
        }
    }

    private boolean sameUsernameLocked(int gameID, String sessionId, String username) {
        Map<String, TrackedConnection> connections = gameConnections.get(gameID);
        if (connections == null) {
            return false;
        }
        TrackedConnection existing = connections.get(sessionId);
        return existing != null && java.util.Objects.equals(existing.username(), username);
    }

    private record TrackedConnection(ClientConnection connection, String username) {
    }
}

package server.websocket;

import org.junit.jupiter.api.Test;
import websocket.WebSocketJson;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import chess.ChessGame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ConnectionManagerTests {
    @Test
    public void broadcastsStayIsolatedByGameAndRespectExcludedSession() {
        ConnectionManager manager = new ConnectionManager();
        FakeConnection white1 = new FakeConnection("s-white-1", true);
        FakeConnection black1 = new FakeConnection("s-black-1", true);
        FakeConnection white2 = new FakeConnection("s-white-2", true);

        manager.add(1, "alice", white1);
        manager.add(1, "bob", black1);
        manager.add(2, "carol", white2);

        manager.broadcastToGame(1, "s-white-1",
                new NotificationMessage("first"), new NotificationMessage("second"));

        assertTrue(white1.received().isEmpty());
        assertEquals(List.of("first", "second"), notifications(black1));
        assertTrue(white2.received().isEmpty());

        manager.broadcastToAll(2, new NotificationMessage("game two"));
        assertEquals(List.of("game two"), notifications(white2));
        assertEquals(2, black1.received().size());
    }

    @Test
    public void reAddingSessionReplacesPreviousSubscriptionWithoutDuplicates() {
        ConnectionManager manager = new ConnectionManager();
        FakeConnection conn = new FakeConnection("session-1", true);

        assertTrue(manager.add(10, "alice", conn));
        assertFalse(manager.add(10, "alice", conn));
        assertTrue(manager.isConnected(10, "session-1"));
        assertEquals("alice", manager.connectedUsername(10, "session-1"));

        manager.broadcastToAll(10, new NotificationMessage("ping"));
        assertEquals(List.of("ping"), notifications(conn));

        assertTrue(manager.add(20, "alice", conn));
        assertFalse(manager.isConnected(10, "session-1"));
        assertTrue(manager.isConnected(20, "session-1"));

        manager.broadcastToAll(10, new NotificationMessage("old game"));
        assertEquals(1, conn.received().size());
    }

    @Test
    public void connectSessionDeliversLoadGameAndNotifiesOthersOnlyOnNewJoin() {
        ConnectionManager manager = new ConnectionManager();
        FakeConnection existing = new FakeConnection("existing", true);
        FakeConnection joining = new FakeConnection("joining", true);

        manager.add(3, "alice", existing);
        manager.connectSession(3, "bob", joining,
                new LoadGameMessage(new ChessGame()), new NotificationMessage("bob joined"));

        assertEquals(1, joining.received().size());
        assertInstanceOf(LoadGameMessage.class, WebSocketJson.fromServerMessageJson(joining.received().getFirst()));
        assertEquals(List.of("bob joined"), notifications(existing));

        manager.connectSession(3, "bob", joining,
                new LoadGameMessage(new ChessGame()), new NotificationMessage("bob joined"));
        assertEquals(2, joining.received().size());
        assertEquals(1, existing.received().size());
    }

    @Test
    public void broadcastMoveOutcomeOrdersLoadGameMoveNotificationAndTrailingStatus() {
        ConnectionManager manager = new ConnectionManager();
        FakeConnection mover = new FakeConnection("mover", true);
        FakeConnection watcher = new FakeConnection("watcher", true);
        manager.add(7, "alice", mover);
        manager.add(7, "bob", watcher);

        manager.broadcastMoveOutcome(
                7,
                "mover",
                new LoadGameMessage(new ChessGame()),
                new NotificationMessage("alice moved"),
                new NotificationMessage("bob in check"));

        assertEquals(2, mover.received().size());
        assertInstanceOf(LoadGameMessage.class, WebSocketJson.fromServerMessageJson(mover.received().get(0)));
        assertEquals("bob in check",
                ((NotificationMessage) WebSocketJson.fromServerMessageJson(mover.received().get(1))).getMessage());

        assertEquals(3, watcher.received().size());
        assertInstanceOf(LoadGameMessage.class, WebSocketJson.fromServerMessageJson(watcher.received().get(0)));
        assertEquals("alice moved",
                ((NotificationMessage) WebSocketJson.fromServerMessageJson(watcher.received().get(1))).getMessage());
        assertEquals("bob in check",
                ((NotificationMessage) WebSocketJson.fromServerMessageJson(watcher.received().get(2))).getMessage());
    }

    @Test
    public void leaveSessionUnsubscribesDepartingClientBeforeBroadcasting() {
        ConnectionManager manager = new ConnectionManager();
        FakeConnection leaving = new FakeConnection("leaving", true);
        FakeConnection staying = new FakeConnection("staying", true);
        manager.add(9, "alice", leaving);
        manager.add(9, "bob", staying);

        manager.leaveSession(9, "leaving", new NotificationMessage("alice left the game."));

        assertFalse(manager.isConnected(9, "leaving"));
        assertTrue(leaving.received().isEmpty());
        assertEquals(List.of("alice left the game."), notifications(staying));

        manager.broadcastToAll(9, new NotificationMessage("later"));
        assertTrue(leaving.received().isEmpty());
        assertEquals(List.of("alice left the game.", "later"), notifications(staying));
    }

    @Test
    public void closedAndFailingConnectionsArePrunedWithoutBreakingOtherRecipients() {
        ConnectionManager manager = new ConnectionManager();
        FakeConnection closed = new FakeConnection("closed", false);
        FakeConnection failing = new FakeConnection("failing", true, true);
        FakeConnection healthy = new FakeConnection("healthy", true);

        manager.add(1, "closed-user", closed);
        manager.add(1, "failing-user", failing);
        manager.add(1, "healthy-user", healthy);

        manager.broadcastToAll(1, new NotificationMessage("hello"));

        assertFalse(manager.isConnected(1, "closed"));
        assertFalse(manager.isConnected(1, "failing"));
        assertTrue(manager.isConnected(1, "healthy"));
        assertEquals(List.of("hello"), notifications(healthy));

        manager.remove("healthy");
        assertFalse(manager.isConnected(1, "healthy"));
        assertNull(manager.connectedUsername(1, "healthy"));
    }

    @Test
    public void directSendSkipsClosedSessionsAndPrunesFailingOnes() {
        ConnectionManager manager = new ConnectionManager();
        FakeConnection closed = new FakeConnection("closed", false);
        FakeConnection failing = new FakeConnection("failing", true, true);

        manager.add(5, "alice", closed);
        manager.add(5, "bob", failing);

        manager.sendToConnection(closed, new NotificationMessage("ignored"));
        assertTrue(manager.isConnected(5, "closed"));

        manager.sendToConnection(failing, new NotificationMessage("boom"));
        assertFalse(manager.isConnected(5, "failing"));
    }

    private List<String> notifications(FakeConnection connection) {
        return connection.received().stream()
                .map(WebSocketJson::fromServerMessageJson)
                .map(msg -> ((NotificationMessage) msg).getMessage())
                .toList();
    }

    private static final class FakeConnection implements ClientConnection {
        private final String id;
        private final boolean open;
        private final boolean failOnSend;
        private final List<String> messages = new ArrayList<>();

        private FakeConnection(String id, boolean open) {
            this(id, open, false);
        }

        private FakeConnection(String id, boolean open, boolean failOnSend) {
            this.id = id;
            this.open = open;
            this.failOnSend = failOnSend;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void sendText(String payload) throws IOException {
            if (failOnSend) {
                throw new IOException("Simulated send failure");
            }
            messages.add(payload);
        }

        List<String> received() {
            return List.copyOf(messages);
        }
    }
}

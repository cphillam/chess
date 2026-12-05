package client.gameplay;

import chess.ChessMove;
import chess.ChessPosition;
import client.ClientException;
import client.RecordingServerObserver;
import client.ServerFacade;
import client.ServerFacadeTestSupport;
import model.AuthData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import websocket.messages.LoadGameMessage;

import java.net.ServerSocket;

import static org.junit.jupiter.api.Assertions.*;

public class ServerFacadeWebSocketTests extends ServerFacadeTestSupport {
    @Test
    public void reconnectingReplacesPreviousWebSocketWithoutUnexpectedDisconnect() throws Exception {
        AuthData alice = facade.register("alice", "secret", "alice@example.com");
        int firstGame = facade.createGame("First", alice.authToken());
        int secondGame = facade.createGame("Second", alice.authToken());
        RecordingServerObserver firstObserver = new RecordingServerObserver();
        RecordingServerObserver secondObserver = new RecordingServerObserver();
        try {
            facade.connectToGame(firstGame, alice.authToken(), firstObserver);
            assertNotNull(firstObserver.awaitMessage(LoadGameMessage.class).getGame());

            facade.connectToGame(secondGame, alice.authToken(), secondObserver);
            assertNotNull(secondObserver.awaitMessage(LoadGameMessage.class).getGame());
            assertNull(firstObserver.pollDisconnect(150));
        } finally {
            facade.disconnectGame();
            facade.disconnectGame();
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    public void webSocketOperationsRejectMissingOrBlankAuthTokens(String token) {
        ChessMove move = new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);
        RecordingServerObserver observer = new RecordingServerObserver();

        assertEquals(ClientException.Kind.UNAUTHORIZED,
                assertThrows(ClientException.class, () -> facade.connectToGame(1, token, observer)).getKind());
        assertEquals(ClientException.Kind.UNAUTHORIZED,
                assertThrows(ClientException.class, () -> facade.makeMove(1, move, token)).getKind());
        assertEquals(ClientException.Kind.UNAUTHORIZED,
                assertThrows(ClientException.class, () -> facade.leaveGame(1, token)).getKind());
        assertEquals(ClientException.Kind.UNAUTHORIZED,
                assertThrows(ClientException.class, () -> facade.resignGame(1, token)).getKind());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, -99})
    public void webSocketOperationsRejectNonPositiveGameIDsAndNullMoves(int invalidID) {
        ChessMove move = new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);
        RecordingServerObserver observer = new RecordingServerObserver();

        assertEquals(ClientException.Kind.BAD_REQUEST,
                assertThrows(ClientException.class, () -> facade.connectToGame(invalidID, "token", observer)).getKind());
        assertEquals(ClientException.Kind.BAD_REQUEST,
                assertThrows(ClientException.class, () -> facade.makeMove(invalidID, move, "token")).getKind());
        assertEquals(ClientException.Kind.BAD_REQUEST,
                assertThrows(ClientException.class, () -> facade.leaveGame(invalidID, "token")).getKind());
        assertEquals(ClientException.Kind.BAD_REQUEST,
                assertThrows(ClientException.class, () -> facade.resignGame(invalidID, "token")).getKind());
        assertEquals(ClientException.Kind.BAD_REQUEST,
                assertThrows(ClientException.class, () -> facade.makeMove(1, null, "token")).getKind());
    }

    @Test
    public void sendingWebSocketCommandsWithoutAnOpenConnectionFailsCleanly() {
        facade.disconnectGame();
        ChessMove move = new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);

        assertEquals(ClientException.Kind.CONNECTION_ERROR,
                assertThrows(ClientException.class, () -> facade.makeMove(1, move, "token")).getKind());
        assertEquals(ClientException.Kind.CONNECTION_ERROR,
                assertThrows(ClientException.class, () -> facade.leaveGame(1, "token")).getKind());
        assertEquals(ClientException.Kind.CONNECTION_ERROR,
                assertThrows(ClientException.class, () -> facade.resignGame(1, "token")).getKind());
    }

    @Test
    public void connectToGameReportsOfflineServerWithConnectionError() throws Exception {
        ServerFacade offline;
        try (ServerSocket listener = new ServerSocket(0)) {
            offline = new ServerFacade(listener.getLocalPort());
        }

        ClientException error = assertThrows(ClientException.class,
                () -> offline.connectToGame(1, "token", new RecordingServerObserver()));

        assertEquals(ClientException.Kind.CONNECTION_ERROR, error.getKind());
        assertEquals("Unable to connect to the live game server. Please try again.", error.getMessage());
    }
}

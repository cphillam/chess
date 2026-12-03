package server.websocket;

import chess.ChessGame;
import dataaccess.AuthDAO;
import dataaccess.DataAccessException;
import dataaccess.GameDAO;
import dataaccess.MemoryAuthDAO;
import dataaccess.MemoryGameDAO;
import dataaccess.MemoryUserDAO;
import model.AuthData;
import model.GameData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import server.Server;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketEndpointTests {
    private AuthDAO authDAO;
    private GameDAO gameDAO;
    private Server server;
    private URI wsUri;
    private int gameID;
    private final List<TestWsClient> openClients = new ArrayList<>();

    @BeforeEach
    public void startServer() throws Exception {
        authDAO = new MemoryAuthDAO();
        gameDAO = new MemoryGameDAO();
        authDAO.createAuth(new AuthData("valid-token", "alice"));
        gameID = gameDAO.createGame(new GameData(0, "alice", null, "Test Game", new ChessGame()));
        server = new Server(new MemoryUserDAO(), authDAO, gameDAO);
        int port = server.run(0);
        wsUri = URI.create("ws://localhost:" + port + "/ws");
    }

    @AfterEach
    public void stopServer() throws Exception {
        TestWsClient.closeAll(openClients);
        if (server != null) {
            server.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not json",
            "[]",
            "{}",
            "{\"commandType\":\"UNKNOWN\",\"authToken\":\"valid-token\",\"gameID\":1}",
            "{\"commandType\":\"CONNECT\",\"authToken\":\"valid-token\",\"gameID\":\"bad\"}"
    })
    public void malformedCommandsReturnErrorOnlyToRequestingClient(String payload) throws Exception {
        TestWsClient sender = TestWsClient.connect(wsUri, openClients);
        TestWsClient bystander = TestWsClient.connect(wsUri, openClients);

        sender.sendRaw(payload);

        ErrorMessage error = assertInstanceOf(ErrorMessage.class, sender.awaitAnyMessage());
        assertTrue(error.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));
        assertNull(bystander.pollUnexpected());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "invalid-token"})
    public void unauthorizedCommandsReturnErrorOnlyToSender(String token) throws Exception {
        TestWsClient sender = TestWsClient.connect(wsUri, openClients);
        TestWsClient bystander = TestWsClient.connect(wsUri, openClients);

        sender.sendCommand(new UserGameCommand(UserGameCommand.CommandType.CONNECT, token, gameID));

        ErrorMessage error = assertInstanceOf(ErrorMessage.class, sender.awaitAnyMessage());
        assertTrue(error.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));
        assertNull(bystander.pollUnexpected());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 99999})
    public void nonexistentGamesReturnErrorOnlyToSender(int missingGameID) throws Exception {
        TestWsClient sender = TestWsClient.connect(wsUri, openClients);
        TestWsClient bystander = TestWsClient.connect(wsUri, openClients);

        sender.sendCommand(new UserGameCommand(UserGameCommand.CommandType.CONNECT, "valid-token", missingGameID));

        ErrorMessage error = assertInstanceOf(ErrorMessage.class, sender.awaitAnyMessage());
        assertTrue(error.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));
        assertNull(bystander.pollUnexpected());
    }

    @Test
    public void storageErrorsReturnSafeErrorWithoutLeakingInternals() throws Exception {
        Server failingServer = new Server(new MemoryUserDAO(), new FailingAuthDAO(), gameDAO);
        int failingPort = failingServer.run(0);
        try {
            TestWsClient client = TestWsClient.connect(URI.create("ws://localhost:" + failingPort + "/ws"), openClients);
            client.sendCommand(new UserGameCommand(UserGameCommand.CommandType.CONNECT, "valid-token", gameID));

            ErrorMessage error = assertInstanceOf(ErrorMessage.class, client.awaitAnyMessage());
            assertTrue(error.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));
            assertFalse(error.getErrorMessage().contains("secret-sql-detail"));
        } finally {
            failingServer.stop();
        }
    }

    private static final class FailingAuthDAO implements AuthDAO {
        @Override
        public void createAuth(AuthData auth) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthData getAuth(String authToken) throws DataAccessException {
            throw new DataAccessException("secret-sql-detail");
        }

        @Override
        public void deleteAuth(String authToken) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void clear() {
            throw new UnsupportedOperationException();
        }
    }
}

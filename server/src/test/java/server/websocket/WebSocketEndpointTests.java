package server.websocket;

import chess.ChessGame;
import dataaccess.AuthDAO;
import dataaccess.DataAccessException;
import dataaccess.GameDAO;
import dataaccess.MemoryAuthDAO;
import dataaccess.MemoryGameDAO;
import dataaccess.MemoryUserDAO;
import jakarta.websocket.ClientEndpointConfig;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.MessageHandler;
import jakarta.websocket.Session;
import model.AuthData;
import model.GameData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import server.Server;
import websocket.WebSocketJson;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.ServerMessage;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketEndpointTests {
    private AuthDAO authDAO;
    private GameDAO gameDAO;
    private Server server;
    private URI wsUri;
    private int gameID;
    private final List<ProbeClient> openClients = new ArrayList<>();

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
        for (ProbeClient client : openClients) {
            client.close();
        }
        openClients.clear();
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
        ProbeClient sender = connectProbe();
        ProbeClient bystander = connectProbe();

        sender.sendRaw(payload);

        ErrorMessage error = assertInstanceOf(ErrorMessage.class, sender.awaitMessage());
        assertTrue(error.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));
        assertNull(bystander.pollUnexpected());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "invalid-token"})
    public void unauthorizedCommandsReturnErrorOnlyToSender(String token) throws Exception {
        ProbeClient sender = connectProbe();
        ProbeClient bystander = connectProbe();

        sender.sendCommand(new UserGameCommand(UserGameCommand.CommandType.CONNECT, token, gameID));

        ErrorMessage error = assertInstanceOf(ErrorMessage.class, sender.awaitMessage());
        assertTrue(error.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));
        assertNull(bystander.pollUnexpected());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 99999})
    public void nonexistentGamesReturnErrorOnlyToSender(int missingGameID) throws Exception {
        ProbeClient sender = connectProbe();
        ProbeClient bystander = connectProbe();

        sender.sendCommand(new UserGameCommand(UserGameCommand.CommandType.CONNECT, "valid-token", missingGameID));

        ErrorMessage error = assertInstanceOf(ErrorMessage.class, sender.awaitMessage());
        assertTrue(error.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));
        assertNull(bystander.pollUnexpected());
    }

    @Test
    public void storageErrorsReturnSafeErrorWithoutLeakingInternals() throws Exception {
        Server failingServer = new Server(new MemoryUserDAO(), new FailingAuthDAO(), gameDAO);
        int failingPort = failingServer.run(0);
        try {
            ProbeClient client = connectProbe(URI.create("ws://localhost:" + failingPort + "/ws"));
            client.sendCommand(new UserGameCommand(UserGameCommand.CommandType.CONNECT, "valid-token", gameID));

            ErrorMessage error = assertInstanceOf(ErrorMessage.class, client.awaitMessage());
            assertTrue(error.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));
            assertFalse(error.getErrorMessage().contains("secret-sql-detail"));
        } finally {
            failingServer.stop();
        }
    }

    private ProbeClient connectProbe() throws Exception {
        return connectProbe(wsUri);
    }

    private ProbeClient connectProbe(URI uri) throws Exception {
        ProbeClient client = new ProbeClient();
        ContainerProvider.getWebSocketContainer().connectToServer(client, ClientEndpointConfig.Builder.create().build(), uri);
        openClients.add(client);
        return client;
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

    private static final class ProbeClient extends Endpoint {
        private final BlockingQueue<ServerMessage> messages = new LinkedBlockingQueue<>();
        private Session session;

        @Override
        public void onOpen(Session session, EndpointConfig config) {
            this.session = session;
            session.addMessageHandler(String.class, text -> messages.offer(WebSocketJson.fromServerMessageJson(text)));
        }

        void sendCommand(UserGameCommand command) throws Exception {
            sendRaw(WebSocketJson.toJson(command));
        }

        void sendRaw(String raw) throws Exception {
            session.getBasicRemote().sendText(raw);
        }

        ServerMessage awaitMessage() throws InterruptedException {
            ServerMessage message = messages.poll(3, TimeUnit.SECONDS);
            assertNotNull(message, "Expected WebSocket response within timeout");
            return message;
        }

        ServerMessage pollUnexpected() throws InterruptedException {
            return messages.poll(150, TimeUnit.MILLISECONDS);
        }

        void close() throws Exception {
            if (session != null && session.isOpen()) {
                session.close();
            }
        }
    }
}

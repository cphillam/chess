package server.websocket;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPosition;
import dataaccess.AuthDAO;
import dataaccess.GameDAO;
import dataaccess.MemoryAuthDAO;
import dataaccess.MemoryGameDAO;
import dataaccess.MemoryUserDAO;
import model.AuthData;
import model.GameData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.Server;
import service.GameService;
import websocket.commands.UserGameCommand;
import websocket.commands.UserGameCommand.CommandType;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketConnectTests {
    private AuthDAO authDAO;
    private GameDAO gameDAO;
    private GameService gameService;
    private Server server;
    private URI wsUri;
    private final List<TestWsClient> openClients = new ArrayList<>();

    @BeforeEach
    public void startServer() throws Exception {
        authDAO = new MemoryAuthDAO();
        gameDAO = new MemoryGameDAO();
        gameService = new GameService(gameDAO, authDAO);
        authDAO.createAuth(new AuthData("tok-white", "alice"));
        authDAO.createAuth(new AuthData("tok-black", "bob"));
        authDAO.createAuth(new AuthData("tok-observer", "carol"));
        authDAO.createAuth(new AuthData("tok-other", "dave"));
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

    @Test
    public void connectLoadsPersistedGameAndIdentifiesPlayerAndObserverRoles() throws Exception {
        ChessGame midGame = new ChessGame();
        midGame.makeMove(new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null));
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Live Match", midGame));

        TestWsClient white = TestWsClient.connect(wsUri, openClients);
        white.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-white", gameID));
        LoadGameMessage whiteLoad = white.awaitMessage(LoadGameMessage.class);
        assertEquals(midGame, whiteLoad.getGame());

        TestWsClient black = TestWsClient.connect(wsUri, openClients);
        black.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-black", gameID));
        LoadGameMessage blackLoad = black.awaitMessage(LoadGameMessage.class);
        assertEquals(midGame, blackLoad.getGame());
        NotificationMessage whiteSawBlack = white.awaitMessage(NotificationMessage.class);
        assertTrue(whiteSawBlack.getMessage().contains("bob"));
        assertTrue(whiteSawBlack.getMessage().toLowerCase(Locale.ROOT).contains("black"));
        assertNull(black.pollUnexpected());

        TestWsClient observer = TestWsClient.connect(wsUri, openClients);
        observer.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-observer", gameID));
        LoadGameMessage observerLoad = observer.awaitMessage(LoadGameMessage.class);
        assertEquals(midGame, observerLoad.getGame());
        NotificationMessage whiteSawObserver = white.awaitMessage(NotificationMessage.class);
        NotificationMessage blackSawObserver = black.awaitMessage(NotificationMessage.class);
        assertTrue(whiteSawObserver.getMessage().contains("carol"));
        assertTrue(whiteSawObserver.getMessage().toLowerCase(Locale.ROOT).contains("observer"));
        assertTrue(blackSawObserver.getMessage().contains("carol"));
        assertTrue(blackSawObserver.getMessage().toLowerCase(Locale.ROOT).contains("observer"));
        assertNull(observer.pollUnexpected());
    }

    @Test
    public void dualSeatPlayerNotificationIncludesUsernameAndBothColors() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "alice", "Solo", new ChessGame()));
        TestWsClient observer = TestWsClient.connect(wsUri, openClients);
        observer.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-observer", gameID));
        observer.awaitMessage(LoadGameMessage.class);

        TestWsClient solo = TestWsClient.connect(wsUri, openClients);
        solo.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-white", gameID));
        solo.awaitMessage(LoadGameMessage.class);

        NotificationMessage note = observer.awaitMessage(NotificationMessage.class);
        String lower = note.getMessage().toLowerCase(Locale.ROOT);
        assertTrue(note.getMessage().contains("alice"));
        assertTrue(lower.contains("white"));
        assertTrue(lower.contains("black"));
    }

    @Test
    public void repeatedConnectOnSameSessionReloadsWithoutDuplicateNotifications() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Live", new ChessGame()));
        TestWsClient white = TestWsClient.connect(wsUri, openClients);
        TestWsClient black = TestWsClient.connect(wsUri, openClients);

        white.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-white", gameID));
        white.awaitMessage(LoadGameMessage.class);

        black.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-black", gameID));
        black.awaitMessage(LoadGameMessage.class);
        white.awaitMessage(NotificationMessage.class);

        white.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-white", gameID));
        white.awaitMessage(LoadGameMessage.class);
        assertNull(black.pollUnexpected());
    }

    @Test
    public void connectNotificationsAreIsolatedAcrossGamesAndSurviveClosedSessions() throws Exception {
        int game1 = gameDAO.createGame(new GameData(0, "alice", "bob", "Game One", new ChessGame()));
        int game2 = gameDAO.createGame(new GameData(0, "dave", null, "Game Two", new ChessGame()));

        TestWsClient white1 = TestWsClient.connect(wsUri, openClients);
        TestWsClient other2 = TestWsClient.connect(wsUri, openClients);
        white1.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-white", game1));
        white1.awaitMessage(LoadGameMessage.class);
        other2.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-other", game2));
        other2.awaitMessage(LoadGameMessage.class);

        // Close white1 unexpectedly, then connect black1 to game1; observer in game2 stays unaffected.
        white1.close();
        TestWsClient black1 = TestWsClient.connect(wsUri, openClients);
        black1.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-black", game1));
        black1.awaitMessage(LoadGameMessage.class);
        assertNull(other2.pollUnexpected());
    }

    @Test
    public void connectGameReturnsIndependentSnapshotCopy() throws Exception {
        ChessGame stored = new ChessGame();
        int gameID = gameDAO.createGame(new GameData(0, "alice", null, "Snapshot", stored));

        GameService.ConnectedGame connected = gameService.connectGame("tok-white", gameID);
        assertEquals(GameService.PlayerRole.WHITE, connected.role());
        connected.gameSnapshot().makeMove(new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null));

        assertEquals(new ChessGame(), gameDAO.getGame(gameID).game());
    }
}

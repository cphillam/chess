package server.websocket;

import chess.ChessGame;
import chess.ChessGame.TeamColor;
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
import service.JoinGameRequest;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.commands.UserGameCommand.CommandType;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketLeaveTests {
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
        authDAO.createAuth(new AuthData("tok-obs", "carol"));
        authDAO.createAuth(new AuthData("tok-replacement", "dave"));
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
    public void playerAndObserverLeaveFreeOnlyPlayerSeatUnsubscribeAndAllowReplacement() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Live", new ChessGame()));
        TestWsClient white = TestWsClient.joinSession(wsUri, openClients, "tok-white", gameID);
        TestWsClient black = TestWsClient.joinSession(wsUri, openClients, "tok-black", gameID, white);
        TestWsClient observer = TestWsClient.joinSession(wsUri, openClients, "tok-obs", gameID, white, black);

        // Make one move so mid-game state is verified across leave + rejoin
        ChessMove e2e4 = new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);
        white.sendCommand(new MakeMoveCommand("tok-white", gameID, e2e4));
        white.awaitMessage(LoadGameMessage.class);
        black.awaitMessage(LoadGameMessage.class);
        black.awaitMessage(NotificationMessage.class);
        observer.awaitMessage(LoadGameMessage.class);
        observer.awaitMessage(NotificationMessage.class);

        // Observer leaves: neither seat cleared, remaining players notified, observer gets nothing
        observer.sendCommand(new UserGameCommand(CommandType.LEAVE, "tok-obs", gameID));
        NotificationMessage whiteSawObsLeave = white.awaitMessage(NotificationMessage.class);
        NotificationMessage blackSawObsLeave = black.awaitMessage(NotificationMessage.class);
        assertTrue(whiteSawObsLeave.getMessage().contains("carol"));
        assertEquals(whiteSawObsLeave.getMessage(), blackSawObsLeave.getMessage());
        assertNull(observer.pollUnexpected());
        assertEquals("alice", gameDAO.getGame(gameID).whiteUsername());
        assertEquals("bob", gameDAO.getGame(gameID).blackUsername());

        // Black player leaves: black seat freed, board preserved, white notified, observer & black silent
        black.sendCommand(new UserGameCommand(CommandType.LEAVE, "tok-black", gameID));
        NotificationMessage whiteSawBlackLeave = white.awaitMessage(NotificationMessage.class);
        assertTrue(whiteSawBlackLeave.getMessage().contains("bob"));
        assertNull(black.pollUnexpected());
        assertNull(observer.pollUnexpected());
        assertEquals("alice", gameDAO.getGame(gameID).whiteUsername());
        assertNull(gameDAO.getGame(gameID).blackUsername());
        assertEquals(TeamColor.BLACK, gameDAO.getGame(gameID).game().getTeamTurn());

        // Replacement joins BLACK via service/HTTP, connects, and plays Black's turn; departed clients receive nothing
        gameService.joinGame(new JoinGameRequest("BLACK", gameID), "tok-replacement");
        TestWsClient replacement = TestWsClient.joinSession(wsUri, openClients, "tok-replacement", gameID, white);
        assertNull(black.pollUnexpected());
        assertNull(observer.pollUnexpected());

        ChessMove e7e5 = new ChessMove(new ChessPosition(7, 5), new ChessPosition(5, 5), null);
        replacement.sendCommand(new MakeMoveCommand("tok-replacement", gameID, e7e5));
        replacement.awaitMessage(LoadGameMessage.class);
        white.awaitMessage(LoadGameMessage.class);
        white.awaitMessage(NotificationMessage.class);
        assertNull(black.pollUnexpected());
        assertNull(observer.pollUnexpected());
    }

    @Test
    public void dualSeatPlayerLeaveClearsBothSeats() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "alice", "Solo", new ChessGame()));
        TestWsClient solo = TestWsClient.joinSession(wsUri, openClients, "tok-white", gameID);
        TestWsClient observer = TestWsClient.joinSession(wsUri, openClients, "tok-obs", gameID, solo);

        solo.sendCommand(new UserGameCommand(CommandType.LEAVE, "tok-white", gameID));
        NotificationMessage note = observer.awaitMessage(NotificationMessage.class);
        assertTrue(note.getMessage().contains("alice"));
        assertNull(gameDAO.getGame(gameID).whiteUsername());
        assertNull(gameDAO.getGame(gameID).blackUsername());
    }

    @Test
    public void repeatedOrUnconnectedLeaveReturnsErrorWithoutAffectingSeats() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Guarded", new ChessGame()));
        TestWsClient white = TestWsClient.joinSession(wsUri, openClients, "tok-white", gameID);
        TestWsClient black = TestWsClient.joinSession(wsUri, openClients, "tok-black", gameID, white);

        // Unconnected session trying to leave as alice must not clear alice's seat
        TestWsClient unconnected = TestWsClient.connect(wsUri, openClients);
        unconnected.sendCommand(new UserGameCommand(CommandType.LEAVE, "tok-white", gameID));
        unconnected.awaitMessage(ErrorMessage.class);
        assertEquals("alice", gameDAO.getGame(gameID).whiteUsername());
        assertNull(black.pollUnexpected());

        // Legitimate leave followed by second leave on the same now-unsubscribed socket
        white.sendCommand(new UserGameCommand(CommandType.LEAVE, "tok-white", gameID));
        black.awaitMessage(NotificationMessage.class);
        white.sendCommand(new UserGameCommand(CommandType.LEAVE, "tok-white", gameID));
        white.awaitMessage(ErrorMessage.class);
        assertNull(black.pollUnexpected());
    }
}

package server.websocket;

import chess.ChessBoard;
import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPiece.PieceType;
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

public class WebSocketResignTests {
    private AuthDAO authDAO;
    private GameDAO gameDAO;
    private Server server;
    private URI wsUri;
    private final List<TestWsClient> openClients = new ArrayList<>();

    @BeforeEach
    public void startServer() throws Exception {
        authDAO = new MemoryAuthDAO();
        gameDAO = new MemoryGameDAO();
        authDAO.createAuth(new AuthData("tok-white", "alice"));
        authDAO.createAuth(new AuthData("tok-black", "bob"));
        authDAO.createAuth(new AuthData("tok-obs", "carol"));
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
    public void nonTurnPlayerCanResignKeepsSubscriptionAndBlocksMovesAndDoubleResign() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Resign Match", new ChessGame()));
        TestWsClient white = TestWsClient.joinSession(wsUri, openClients, "tok-white", gameID);
        TestWsClient black = TestWsClient.joinSession(wsUri, openClients, "tok-black", gameID, white);
        TestWsClient observer = TestWsClient.joinSession(wsUri, openClients, "tok-obs", gameID, white, black);

        // Black resigns on White's turn; everyone (including Black) gets NOTIFICATION only
        black.sendCommand(new UserGameCommand(CommandType.RESIGN, "tok-black", gameID));
        NotificationMessage blackSelf = black.awaitMessage(NotificationMessage.class);
        NotificationMessage whiteNote = white.awaitMessage(NotificationMessage.class);
        NotificationMessage obsNote = observer.awaitMessage(NotificationMessage.class);
        assertTrue(blackSelf.getMessage().contains("bob"));
        assertEquals(blackSelf.getMessage(), whiteNote.getMessage());
        assertEquals(blackSelf.getMessage(), obsNote.getMessage());
        assertNull(black.pollUnexpected());

        // Seats stay occupied and gameOver is persisted
        GameData stored = gameDAO.getGame(gameID);
        assertTrue(stored.game().isGameOver());
        assertEquals("alice", stored.whiteUsername());
        assertEquals("bob", stored.blackUsername());

        // Subsequent move and second resign both return ERROR only to sender
        white.sendCommand(new MakeMoveCommand("tok-white", gameID,
                new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null)));
        white.awaitMessage(ErrorMessage.class);
        assertNull(black.pollUnexpected());
        assertNull(observer.pollUnexpected());

        white.sendCommand(new UserGameCommand(CommandType.RESIGN, "tok-white", gameID));
        white.awaitMessage(ErrorMessage.class);
        assertNull(black.pollUnexpected());
        assertNull(observer.pollUnexpected());

        // Resigned player is still subscribed and receives observer's LEAVE notification
        observer.sendCommand(new UserGameCommand(CommandType.LEAVE, "tok-obs", gameID));
        assertTrue(black.awaitMessage(NotificationMessage.class).getMessage().contains("carol"));
        assertTrue(white.awaitMessage(NotificationMessage.class).getMessage().contains("carol"));
    }

    @Test
    public void observerUnconnectedAndCheckmatedGamesRejectResignation() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Guarded", new ChessGame()));
        TestWsClient white = TestWsClient.joinSession(wsUri, openClients, "tok-white", gameID);
        TestWsClient observer = TestWsClient.joinSession(wsUri, openClients, "tok-obs", gameID, white);

        // Observer cannot resign
        observer.sendCommand(new UserGameCommand(CommandType.RESIGN, "tok-obs", gameID));
        observer.awaitMessage(ErrorMessage.class);
        assertNull(white.pollUnexpected());
        assertFalse(gameDAO.getGame(gameID).game().isGameOver());

        // Unconnected session cannot resign
        TestWsClient unconnected = TestWsClient.connect(wsUri, openClients);
        unconnected.sendCommand(new UserGameCommand(CommandType.RESIGN, "tok-white", gameID));
        unconnected.awaitMessage(ErrorMessage.class);
        assertFalse(gameDAO.getGame(gameID).game().isGameOver());

        // Already-stalemated game cannot be resigned
        ChessBoard stalemateBoard = new ChessBoard();
        stalemateBoard.addPiece(new ChessPosition(1, 8), new ChessPiece(TeamColor.WHITE, PieceType.KING));
        stalemateBoard.addPiece(new ChessPosition(2, 6), new ChessPiece(TeamColor.BLACK, PieceType.KING));
        stalemateBoard.addPiece(new ChessPosition(3, 7), new ChessPiece(TeamColor.BLACK, PieceType.QUEEN));
        ChessGame stalemated = new ChessGame();
        stalemated.setBoard(stalemateBoard);
        int drawnID = gameDAO.createGame(new GameData(0, "alice", "bob", "Drawn", stalemated));
        TestWsClient drawnWhite = TestWsClient.joinSession(wsUri, openClients, "tok-white", drawnID);
        drawnWhite.sendCommand(new UserGameCommand(CommandType.RESIGN, "tok-white", drawnID));
        drawnWhite.awaitMessage(ErrorMessage.class);

        // Late observer connecting to a resigned game sees isGameOver() == true in LOAD_GAME
        white.sendCommand(new UserGameCommand(CommandType.RESIGN, "tok-white", gameID));
        white.awaitMessage(NotificationMessage.class);
        observer.awaitMessage(NotificationMessage.class);

        authDAO.createAuth(new AuthData("tok-late", "frank"));
        TestWsClient late = TestWsClient.connect(wsUri, openClients);
        late.sendCommand(new UserGameCommand(CommandType.CONNECT, "tok-late", gameID));
        LoadGameMessage loaded = late.awaitMessage(LoadGameMessage.class);
        assertTrue(loaded.getGame().isGameOver());
    }
}

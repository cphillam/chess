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
import dataaccess.UserDAO;
import model.AuthData;
import model.GameData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.Server;
import service.GameService;
import service.JoinGameRequest;
import service.UserService;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.commands.UserGameCommand.CommandType;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketGameStatusAndPersistenceTests {
    private UserDAO userDAO;
    private AuthDAO authDAO;
    private GameDAO gameDAO;
    private Server server;
    private URI wsUri;
    private final List<TestWsClient> openClients = new ArrayList<>();

    @BeforeEach
    public void startServer() throws Exception {
        userDAO = new MemoryUserDAO();
        authDAO = new MemoryAuthDAO();
        gameDAO = new MemoryGameDAO();
        authDAO.createAuth(new AuthData("tok-white", "alice"));
        authDAO.createAuth(new AuthData("tok-black", "bob"));
        authDAO.createAuth(new AuthData("tok-obs", "carol"));
        server = new Server(userDAO, authDAO, gameDAO);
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
    public void checkMoveSendsSingleCheckNotificationToEveryoneInOrder() throws Exception {
        ChessBoard board = new ChessBoard();
        board.addPiece(new ChessPosition(1, 5), new ChessPiece(TeamColor.WHITE, PieceType.KING));
        board.addPiece(new ChessPosition(8, 5), new ChessPiece(TeamColor.BLACK, PieceType.KING));
        board.addPiece(new ChessPosition(2, 1), new ChessPiece(TeamColor.WHITE, PieceType.ROOK));
        ChessGame setup = new ChessGame();
        setup.setBoard(board);
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Check Test", setup));

        TestWsClient white = TestWsClient.joinSession(wsUri, openClients, "tok-white", gameID);
        TestWsClient black = TestWsClient.joinSession(wsUri, openClients, "tok-black", gameID, white);
        TestWsClient observer = TestWsClient.joinSession(wsUri, openClients, "tok-obs", gameID, white, black);

        white.sendCommand(new MakeMoveCommand("tok-white", gameID,
                new ChessMove(new ChessPosition(2, 1), new ChessPosition(2, 5), null)));

        // Mover receives LOAD_GAME then check NOTIFICATION
        LoadGameMessage whiteLoad = white.awaitMessage(LoadGameMessage.class);
        NotificationMessage whiteCheck = white.awaitMessage(NotificationMessage.class);
        assertFalse(whiteLoad.getGame().isGameOver());
        assertTrue(whiteCheck.getMessage().contains("bob"));
        assertTrue(whiteCheck.getMessage().toLowerCase(Locale.ROOT).contains("check"));
        assertFalse(whiteCheck.getMessage().toLowerCase(Locale.ROOT).contains("checkmate"));
        assertNull(white.pollUnexpected());

        // Opponent & observer receive LOAD_GAME, move NOTIFICATION, then check NOTIFICATION
        black.awaitMessage(LoadGameMessage.class);
        NotificationMessage blackMove = black.awaitMessage(NotificationMessage.class);
        NotificationMessage blackCheck = black.awaitMessage(NotificationMessage.class);
        assertTrue(blackMove.getMessage().contains("alice"));
        assertEquals(whiteCheck.getMessage(), blackCheck.getMessage());
        assertNull(black.pollUnexpected());

        observer.awaitMessage(LoadGameMessage.class);
        observer.awaitMessage(NotificationMessage.class);
        assertEquals(whiteCheck.getMessage(), observer.awaitMessage(NotificationMessage.class).getMessage());
        assertNull(observer.pollUnexpected());
    }

    @Test
    public void promotionCheckmateAndStalemateEmitSingleTerminalNotificationsAndMarkGameOver() throws Exception {
        // Promotion checkmate (back-rank queen promotion with unoccupied Black seat to verify null-safe formatting)
        ChessBoard mateBoard = new ChessBoard();
        mateBoard.addPiece(new ChessPosition(6, 5), new ChessPiece(TeamColor.WHITE, PieceType.KING));
        mateBoard.addPiece(new ChessPosition(8, 5), new ChessPiece(TeamColor.BLACK, PieceType.KING));
        mateBoard.addPiece(new ChessPosition(7, 1), new ChessPiece(TeamColor.WHITE, PieceType.PAWN));
        ChessGame mateSetup = new ChessGame();
        mateSetup.setBoard(mateBoard);
        int mateID = gameDAO.createGame(new GameData(0, "alice", null, "Promo Mate", mateSetup));

        TestWsClient white = TestWsClient.joinSession(wsUri, openClients, "tok-white", mateID);
        TestWsClient observer = TestWsClient.joinSession(wsUri, openClients, "tok-obs", mateID, white);

        white.sendCommand(new MakeMoveCommand("tok-white", mateID,
                new ChessMove(new ChessPosition(7, 1), new ChessPosition(8, 1), PieceType.QUEEN)));

        LoadGameMessage mateLoad = white.awaitMessage(LoadGameMessage.class);
        NotificationMessage mateNote = white.awaitMessage(NotificationMessage.class);
        assertTrue(mateLoad.getGame().isGameOver());
        assertTrue(mateNote.getMessage().toLowerCase(Locale.ROOT).contains("checkmate"));
        assertFalse(mateNote.getMessage().contains("null"));
        assertNull(white.pollUnexpected());

        observer.awaitMessage(LoadGameMessage.class);
        observer.awaitMessage(NotificationMessage.class);
        assertEquals(mateNote.getMessage(), observer.awaitMessage(NotificationMessage.class).getMessage());
        assertNull(observer.pollUnexpected());

        // Stalemate game
        ChessBoard staleBoard = new ChessBoard();
        staleBoard.addPiece(new ChessPosition(1, 8), new ChessPiece(TeamColor.WHITE, PieceType.KING));
        staleBoard.addPiece(new ChessPosition(2, 6), new ChessPiece(TeamColor.BLACK, PieceType.KING));
        staleBoard.addPiece(new ChessPosition(4, 7), new ChessPiece(TeamColor.BLACK, PieceType.QUEEN));
        ChessGame staleSetup = new ChessGame();
        staleSetup.setBoard(staleBoard);
        staleSetup.setTeamTurn(TeamColor.BLACK);
        int staleID = gameDAO.createGame(new GameData(0, "alice", "bob", "Stalemate", staleSetup));

        TestWsClient staleWhite = TestWsClient.joinSession(wsUri, openClients, "tok-white", staleID);
        TestWsClient staleBlack = TestWsClient.joinSession(wsUri, openClients, "tok-black", staleID, staleWhite);

        staleBlack.sendCommand(new MakeMoveCommand("tok-black", staleID,
                new ChessMove(new ChessPosition(4, 7), new ChessPosition(3, 7), null)));
        LoadGameMessage staleLoad = staleBlack.awaitMessage(LoadGameMessage.class);
        NotificationMessage staleNote = staleBlack.awaitMessage(NotificationMessage.class);
        assertTrue(staleLoad.getGame().isGameOver());
        assertTrue(staleNote.getMessage().contains("alice"));
        assertTrue(staleNote.getMessage().toLowerCase(Locale.ROOT).contains("stalemate"));
        assertNull(staleBlack.pollUnexpected());

        staleWhite.awaitMessage(LoadGameMessage.class);
        staleWhite.awaitMessage(NotificationMessage.class);
        assertEquals(staleNote.getMessage(), staleWhite.awaitMessage(NotificationMessage.class).getMessage());
    }

    @Test
    public void disconnectPreservesSeatForReconnectAndRevokedAuthIsRejected() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Reconnect", new ChessGame()));
        TestWsClient whiteFirst = TestWsClient.joinSession(wsUri, openClients, "tok-white", gameID);
        TestWsClient black = TestWsClient.joinSession(wsUri, openClients, "tok-black", gameID, whiteFirst);

        // White disconnects without sending LEAVE; seat stays alice's
        whiteFirst.close();
        assertEquals("alice", gameDAO.getGame(gameID).whiteUsername());

        // White reconnects on a new session and makes a move
        TestWsClient whiteReconnected = TestWsClient.joinSession(wsUri, openClients, "tok-white", gameID, black);
        whiteReconnected.sendCommand(new MakeMoveCommand("tok-white", gameID,
                new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null)));
        whiteReconnected.awaitMessage(LoadGameMessage.class);
        black.awaitMessage(LoadGameMessage.class);
        black.awaitMessage(NotificationMessage.class);

        // Black logs out over UserService; further WebSocket commands with tok-black fail with ERROR
        new UserService(userDAO, authDAO).logout("tok-black");
        black.sendCommand(new MakeMoveCommand("tok-black", gameID,
                new ChessMove(new ChessPosition(7, 5), new ChessPosition(5, 5), null)));
        black.awaitMessage(ErrorMessage.class);
        assertNull(whiteReconnected.pollUnexpected());
    }

    @Test
    public void concurrentLeaveAndJoinPreserveConsistentSeats() throws Exception {
        authDAO.createAuth(new AuthData("tok-dave", "dave"));
        GameService service = new GameService(gameDAO, authDAO);
        int gameID = gameDAO.createGame(new GameData(0, "alice", null, "Race", new ChessGame()));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> leaveWhite = pool.submit(() -> {
                ready.countDown();
                start.await();
                service.leaveGame("tok-white", gameID);
                return null;
            });
            Future<?> joinBlack = pool.submit(() -> {
                ready.countDown();
                start.await();
                service.joinGame(new JoinGameRequest("BLACK", gameID), "tok-dave");
                return null;
            });
            assertTrue(ready.await(3, TimeUnit.SECONDS));
            start.countDown();
            leaveWhite.get(5, TimeUnit.SECONDS);
            joinBlack.get(5, TimeUnit.SECONDS);
        }

        GameData updated = gameDAO.getGame(gameID);
        assertNull(updated.whiteUsername());
        assertEquals("dave", updated.blackUsername());
    }
}

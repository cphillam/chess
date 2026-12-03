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
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketMakeMoveTests {
    private AuthDAO authDAO;
    private GameDAO gameDAO;
    private Server server;
    private URI wsUri;
    private final List<TestWsClient> openClients = new ArrayList<>();

    @BeforeEach
    public void startServer() throws Exception {
        authDAO = new MemoryAuthDAO();
        gameDAO = new MemoryGameDAO();
        authDAO.createAuth(new AuthData("tok-white-1", "alice"));
        authDAO.createAuth(new AuthData("tok-black-1", "bob"));
        authDAO.createAuth(new AuthData("tok-obs-1", "carol"));
        authDAO.createAuth(new AuthData("tok-white-2", "dave"));
        authDAO.createAuth(new AuthData("tok-black-2", "erin"));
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
    public void makeMovePersistsFirstBroadcastsLoadGameToAllAndMoveNotificationToOthers() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Main Match", new ChessGame()));
        TestWsClient white = connectUser("tok-white-1", gameID);
        TestWsClient black = connectUser("tok-black-1", gameID, white);
        TestWsClient observer = connectUser("tok-obs-1", gameID, white, black);

        ChessMove e2e4 = new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);
        white.sendCommand(new MakeMoveCommand("tok-white-1", gameID, e2e4));

        LoadGameMessage whiteBoard = white.awaitMessage(LoadGameMessage.class);
        assertNull(white.pollUnexpected());

        LoadGameMessage blackBoard = black.awaitMessage(LoadGameMessage.class);
        NotificationMessage blackNote = black.awaitMessage(NotificationMessage.class);
        assertNull(black.pollUnexpected());

        LoadGameMessage obsBoard = observer.awaitMessage(LoadGameMessage.class);
        NotificationMessage obsNote = observer.awaitMessage(NotificationMessage.class);
        assertNull(observer.pollUnexpected());

        assertEquals(whiteBoard.getGame(), blackBoard.getGame());
        assertEquals(whiteBoard.getGame(), obsBoard.getGame());
        assertEquals(TeamColor.BLACK, whiteBoard.getGame().getTeamTurn());
        assertTrue(blackNote.getMessage().contains("alice"));
        assertTrue(blackNote.getMessage().contains("e2"));
        assertTrue(blackNote.getMessage().contains("e4"));
        assertEquals(blackNote.getMessage(), obsNote.getMessage());

        // Late-connecting observer receives persisted board
        authDAO.createAuth(new AuthData("tok-late", "frank"));
        TestWsClient lateObserver = connectUser("tok-late", gameID, white, black, observer);
        assertEquals(whiteBoard.getGame(), gameDAO.getGame(gameID).game());
        assertNotNull(lateObserver);
    }

    @Test
    public void promotionMoveBroadcastsUpdatedPieceAndPromotionDescription() throws Exception {
        ChessBoard board = new ChessBoard();
        board.addPiece(new ChessPosition(1, 5), new ChessPiece(TeamColor.WHITE, PieceType.KING));
        board.addPiece(new ChessPosition(8, 5), new ChessPiece(TeamColor.BLACK, PieceType.KING));
        board.addPiece(new ChessPosition(7, 1), new ChessPiece(TeamColor.WHITE, PieceType.PAWN));
        ChessGame promoSetup = new ChessGame();
        promoSetup.setBoard(board);
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Promotion", promoSetup));

        TestWsClient white = connectUser("tok-white-1", gameID);
        TestWsClient black = connectUser("tok-black-1", gameID, white);

        ChessMove promote = new ChessMove(new ChessPosition(7, 1), new ChessPosition(8, 1), PieceType.KNIGHT);
        white.sendCommand(new MakeMoveCommand("tok-white-1", gameID, promote));

        LoadGameMessage loaded = white.awaitMessage(LoadGameMessage.class);
        black.awaitMessage(LoadGameMessage.class);
        NotificationMessage note = black.awaitMessage(NotificationMessage.class);

        assertEquals(new ChessPiece(TeamColor.WHITE, PieceType.KNIGHT),
                loaded.getGame().getBoard().getPiece(new ChessPosition(8, 1)));
        assertTrue(note.getMessage().toLowerCase(Locale.ROOT).contains("knight"));
        assertTrue(note.getMessage().contains("a7"));
        assertTrue(note.getMessage().contains("a8"));
    }

    @Test
    public void unconnectedAndSpoofedSessionsCannotMakeMoves() throws Exception {
        int gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Guarded", new ChessGame()));
        TestWsClient black = connectUser("tok-black-1", gameID);

        ChessMove e2e4 = new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);

        // Raw WebSocket connection that never sent CONNECT
        TestWsClient unconnected = TestWsClient.connect(wsUri, openClients);
        unconnected.sendCommand(new MakeMoveCommand("tok-white-1", gameID, e2e4));
        ErrorMessage err1 = unconnected.awaitMessage(ErrorMessage.class);
        assertTrue(err1.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));

        // Connected as bob, attempting to use alice's token on bob's session
        black.sendCommand(new MakeMoveCommand("tok-white-1", gameID, e2e4));
        ErrorMessage err2 = black.awaitMessage(ErrorMessage.class);
        assertTrue(err2.getErrorMessage().toLowerCase(Locale.ROOT).contains("error"));

        assertEquals(new ChessGame(), gameDAO.getGame(gameID).game());
    }

    @Test
    public void simultaneousGamesIsolateMakeMoveBroadcastsAndErrors() throws Exception {
        int game1 = gameDAO.createGame(new GameData(0, "alice", "bob", "Game 1", new ChessGame()));
        int game2 = gameDAO.createGame(new GameData(0, "dave", "erin", "Game 2", new ChessGame()));

        TestWsClient white1 = connectUser("tok-white-1", game1);
        TestWsClient black1 = connectUser("tok-black-1", game1, white1);
        TestWsClient white2 = connectUser("tok-white-2", game2);
        TestWsClient black2 = connectUser("tok-black-2", game2, white2);

        // Move in game 1 does not reach game 2
        white1.sendCommand(new MakeMoveCommand("tok-white-1", game1,
                new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null)));
        white1.awaitMessage(LoadGameMessage.class);
        black1.awaitMessage(LoadGameMessage.class);
        black1.awaitMessage(NotificationMessage.class);
        assertNull(white2.pollUnexpected());
        assertNull(black2.pollUnexpected());

        // Invalid move in game 2 sends ERROR only to white2
        white2.sendCommand(new MakeMoveCommand("tok-white-2", game2,
                new ChessMove(new ChessPosition(1, 1), new ChessPosition(1, 5), null)));
        white2.awaitMessage(ErrorMessage.class);
        assertNull(black2.pollUnexpected());
        assertNull(white1.pollUnexpected());
        assertNull(black1.pollUnexpected());
    }

    private TestWsClient connectUser(String token, int gameID, TestWsClient... alreadyConnected) throws Exception {
        return TestWsClient.joinSession(wsUri, openClients, token, gameID, alreadyConnected);
    }
}

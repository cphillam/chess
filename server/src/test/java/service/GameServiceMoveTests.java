package service;

import chess.ChessBoard;
import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import chess.InvalidMoveException;
import dataaccess.AuthDAO;
import dataaccess.DataAccessException;
import dataaccess.GameDAO;
import dataaccess.MemoryAuthDAO;
import dataaccess.MemoryGameDAO;
import model.AuthData;
import model.GameData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import service.GameService.MoveResult;
import service.GameService.MoveStatus;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class GameServiceMoveTests {
    private GameDAO gameDAO;
    private AuthDAO authDAO;
    private GameService gameService;
    private int gameID;

    @BeforeEach
    public void setup() throws DataAccessException {
        gameDAO = new MemoryGameDAO();
        authDAO = new MemoryAuthDAO();
        authDAO.createAuth(new AuthData("tok-white", "alice"));
        authDAO.createAuth(new AuthData("tok-black", "bob"));
        authDAO.createAuth(new AuthData("tok-observer", "carol"));
        gameService = new GameService(gameDAO, authDAO);
        gameID = gameDAO.createGame(new GameData(0, "alice", "bob", "Championship", new ChessGame()));
    }

    @Test
    public void alternatingValidMovesPersistBoardAndReturnIndependentSnapshot() throws Exception {
        MoveResult first = gameService.makeMove("tok-white", gameID, move(2, 5, 4, 5));
        assertEquals("alice", first.moverUsername());
        assertEquals(TeamColor.WHITE, first.moverColor());
        assertEquals(new ChessPiece(TeamColor.WHITE, PieceType.PAWN), first.movedPiece());
        assertEquals(MoveStatus.NONE, first.status());
        assertEquals(TeamColor.BLACK, first.defendingColor());
        assertEquals("bob", first.defendingUsername());

        // Mutating returned snapshot must not affect stored state
        first.gameSnapshot().setTeamTurn(TeamColor.WHITE);
        assertEquals(TeamColor.BLACK, gameDAO.getGame(gameID).game().getTeamTurn());

        MoveResult second = gameService.makeMove("tok-black", gameID, move(7, 5, 5, 5));
        assertEquals("bob", second.moverUsername());
        assertEquals(TeamColor.BLACK, second.moverColor());
        assertEquals(TeamColor.WHITE, gameDAO.getGame(gameID).game().getTeamTurn());
        assertEquals(new ChessPiece(TeamColor.BLACK, PieceType.PAWN),
                gameDAO.getGame(gameID).game().getBoard().getPiece(pos(5, 5)));
    }

    @ParameterizedTest
    @EnumSource(value = PieceType.class, names = {"QUEEN", "ROOK", "BISHOP", "KNIGHT"})
    public void pawnPromotionPersistsChosenPieceAndEvaluatesCheck(PieceType promotion) throws Exception {
        ChessBoard board = new ChessBoard();
        place(board, TeamColor.WHITE, PieceType.KING, 1, 5);
        place(board, TeamColor.BLACK, PieceType.KING, 8, 5);
        place(board, TeamColor.WHITE, PieceType.PAWN, 7, 1);
        int promoGameID = saveCustomGame(board, TeamColor.WHITE);

        MoveResult result = gameService.makeMove("tok-white", promoGameID,
                new ChessMove(pos(7, 1), pos(8, 1), promotion));

        assertEquals(new ChessPiece(TeamColor.WHITE, promotion),
                gameDAO.getGame(promoGameID).game().getBoard().getPiece(pos(8, 1)));
        boolean deliversCheck = promotion == PieceType.QUEEN || promotion == PieceType.ROOK;
        assertEquals(deliversCheck ? MoveStatus.CHECK : MoveStatus.NONE, result.status());
    }

    @Test
    public void castlingAndEnPassantPersistThroughMakeMove() throws Exception {
        ChessBoard castleBoard = new ChessBoard();
        place(castleBoard, TeamColor.WHITE, PieceType.KING, 1, 5);
        place(castleBoard, TeamColor.WHITE, PieceType.ROOK, 1, 8);
        place(castleBoard, TeamColor.BLACK, PieceType.KING, 8, 5);
        int castleGameID = saveCustomGame(castleBoard, TeamColor.WHITE);

        gameService.makeMove("tok-white", castleGameID, move(1, 5, 1, 7));
        ChessBoard afterCastle = gameDAO.getGame(castleGameID).game().getBoard();
        assertEquals(new ChessPiece(TeamColor.WHITE, PieceType.KING), afterCastle.getPiece(pos(1, 7)));
        assertEquals(new ChessPiece(TeamColor.WHITE, PieceType.ROOK), afterCastle.getPiece(pos(1, 6)));

        // En passant sequence on standard game
        gameService.makeMove("tok-white", gameID, move(2, 5, 4, 5));
        gameService.makeMove("tok-black", gameID, move(7, 1, 6, 1));
        gameService.makeMove("tok-white", gameID, move(4, 5, 5, 5));
        gameService.makeMove("tok-black", gameID, move(7, 4, 5, 4));
        gameService.makeMove("tok-white", gameID, move(5, 5, 6, 4));

        ChessBoard afterEnPassant = gameDAO.getGame(gameID).game().getBoard();
        assertEquals(new ChessPiece(TeamColor.WHITE, PieceType.PAWN), afterEnPassant.getPiece(pos(6, 4)));
        assertNull(afterEnPassant.getPiece(pos(5, 4)));
    }

    @Test
    public void checkmateIsReportedAndSubsequentMovesAreRejected() throws Exception {
        gameService.makeMove("tok-white", gameID, move(2, 6, 3, 6));
        gameService.makeMove("tok-black", gameID, move(7, 5, 5, 5));
        gameService.makeMove("tok-white", gameID, move(2, 7, 4, 7));
        MoveResult mate = gameService.makeMove("tok-black", gameID, move(8, 4, 4, 8));

        assertEquals(MoveStatus.CHECKMATE, mate.status());
        assertEquals(TeamColor.WHITE, mate.defendingColor());
        assertEquals("alice", mate.defendingUsername());

        GameData matedState = gameDAO.getGame(gameID);
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", gameID, move(2, 5, 4, 5)));
        assertEquals(matedState, gameDAO.getGame(gameID));
    }

    @Test
    public void stalemateIsReportedAndSubsequentMovesAreRejected() throws Exception {
        ChessBoard board = new ChessBoard();
        place(board, TeamColor.WHITE, PieceType.KING, 1, 8);
        place(board, TeamColor.BLACK, PieceType.KING, 2, 6);
        place(board, TeamColor.BLACK, PieceType.QUEEN, 4, 7);
        int stalemateGameID = saveCustomGame(board, TeamColor.BLACK);

        MoveResult stalemate = gameService.makeMove("tok-black", stalemateGameID, move(4, 7, 3, 7));
        assertEquals(MoveStatus.STALEMATE, stalemate.status());
        assertEquals(TeamColor.WHITE, stalemate.defendingColor());
        assertEquals("alice", stalemate.defendingUsername());

        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", stalemateGameID, move(1, 8, 1, 7)));
    }

    @Test
    public void observerTurnAndOwnershipViolationsAreRejectedWithoutChangingBoard() throws DataAccessException {
        GameData initial = gameDAO.getGame(gameID);

        // Observer cannot move
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-observer", gameID, move(2, 5, 4, 5)));
        // Black cannot move Black's piece on White's turn
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-black", gameID, move(7, 5, 5, 5)));
        // Black cannot move White's piece on White's turn
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-black", gameID, move(2, 5, 4, 5)));
        // White cannot move Black's piece on White's turn
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", gameID, move(7, 5, 5, 5)));
        // Empty square and blocked rook move
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", gameID, move(4, 4, 5, 4)));
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", gameID, move(1, 1, 1, 5)));

        assertEquals(initial, gameDAO.getGame(gameID));
    }

    @Test
    public void dualSeatPlayerCanMoveActiveSideOnly() throws Exception {
        int soloID = gameDAO.createGame(new GameData(0, "alice", "alice", "Solo", new ChessGame()));

        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", soloID, move(7, 5, 5, 5)));
        gameService.makeMove("tok-white", soloID, move(2, 5, 4, 5));
        gameService.makeMove("tok-white", soloID, move(7, 5, 5, 5));
        assertEquals(TeamColor.WHITE, gameDAO.getGame(soloID).game().getTeamTurn());
    }

    @Test
    public void malformedMovesAndOutOfBoundsCoordinatesThrowInvalidMoveException() {
        assertThrows(InvalidMoveException.class, () -> gameService.makeMove("tok-white", gameID, null));
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", gameID, new ChessMove(null, pos(4, 5), null)));
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", gameID, new ChessMove(pos(2, 5), null, null)));
        assertThrows(InvalidMoveException.class, () -> gameService.makeMove("tok-white", gameID, move(0, 5, 4, 5)));
        assertThrows(InvalidMoveException.class, () -> gameService.makeMove("tok-white", gameID, move(2, 5, 9, 5)));
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", gameID, new ChessMove(pos(2, 5), pos(4, 5), PieceType.KING)));
        assertThrows(InvalidMoveException.class,
                () -> gameService.makeMove("tok-white", gameID, new ChessMove(pos(2, 5), pos(4, 5), PieceType.PAWN)));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "bad-token"})
    public void unauthorizedTokensCannotMakeMoves(String badToken) {
        assertThrows(UnauthorizedException.class,
                () -> gameService.makeMove(badToken, gameID, move(2, 5, 4, 5)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {-1, 0, 9999})
    public void invalidOrMissingGamesThrowBadRequestException(Integer badGameID) {
        assertThrows(BadRequestException.class,
                () -> gameService.makeMove("tok-white", badGameID, move(2, 5, 4, 5)));
    }

    @Test
    public void storageUpdateFailureLeavesOriginalInMemoryBoardUnchanged() throws DataAccessException {
        ChessBoard originalBoard = new ChessBoard(gameDAO.getGame(gameID).game().getBoard());
        DataAccessException failure = new DataAccessException("Write failed");
        GameDAO failingUpdateDAO = new MemoryGameDAO() {
            @Override
            public GameData getGame(int id) {
                try {
                    return gameDAO.getGame(id);
                } catch (DataAccessException ex) {
                    throw new RuntimeException(ex);
                }
            }

            @Override
            public void updateGame(GameData game) throws DataAccessException {
                throw failure;
            }
        };
        GameService failingService = new GameService(failingUpdateDAO, authDAO);

        assertSame(failure, assertThrows(DataAccessException.class,
                () -> failingService.makeMove("tok-white", gameID, move(2, 5, 4, 5))));
        assertEquals(originalBoard, gameDAO.getGame(gameID).game().getBoard());
        assertEquals(TeamColor.WHITE, gameDAO.getGame(gameID).game().getTeamTurn());
    }

    @Test
    public void concurrentWhiteMovesAllowExactlyOneTurnAdvance() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> moveA = pool.submit(() -> attemptConcurrentMove(move(2, 5, 4, 5), ready, go));
            Future<Boolean> moveB = pool.submit(() -> attemptConcurrentMove(move(2, 4, 4, 4), ready, go));
            assertTrue(ready.await(3, TimeUnit.SECONDS));
            go.countDown();

            int succeeded = (moveA.get(5, TimeUnit.SECONDS) ? 1 : 0) + (moveB.get(5, TimeUnit.SECONDS) ? 1 : 0);
            assertEquals(1, succeeded);
            assertEquals(TeamColor.BLACK, gameDAO.getGame(gameID).game().getTeamTurn());
        }
    }

    private boolean attemptConcurrentMove(ChessMove candidate, CountDownLatch ready, CountDownLatch go) throws Exception {
        ready.countDown();
        go.await();
        try {
            gameService.makeMove("tok-white", gameID, candidate);
            return true;
        } catch (InvalidMoveException rejected) {
            return false;
        }
    }

    private int saveCustomGame(ChessBoard board, TeamColor turn) throws DataAccessException {
        ChessGame custom = new ChessGame();
        custom.setBoard(board);
        custom.setTeamTurn(turn);
        return gameDAO.createGame(new GameData(0, "alice", "bob", "Custom", custom));
    }

    private void place(ChessBoard board, TeamColor color, PieceType type, int row, int col) {
        board.addPiece(pos(row, col), new ChessPiece(color, type));
    }

    private ChessPosition pos(int row, int col) {
        return new ChessPosition(row, col);
    }

    private ChessMove move(int startRow, int startCol, int endRow, int endCol) {
        return new ChessMove(pos(startRow, startCol), pos(endRow, endCol), null);
    }
}

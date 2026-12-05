package client;

import chess.ChessBoard;
import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ui.BoardRenderer;
import ui.Repl;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class ClientGameplayTests {
    private final ClientFacadeStub facade = new ClientFacadeStub();
    private final ChessClient client = new ChessClient(facade);

    @BeforeEach
    public void prepareSignedInLobby() throws ClientException {
        facade.games = List.of(new GameSummary(501, null, null, "Championship"));
        client.execute(new Command(Command.Type.LOGIN, List.of("Alice", "secret")));
        client.execute(new Command(Command.Type.LIST, List.of()));
    }

    @ParameterizedTest
    @CsvSource({"white, WHITE", "black, BLACK"})
    public void redrawRendersCurrentBoardFromActivePlayerPerspective(String color, TeamColor expectedPerspective)
            throws Exception {
        ChessGame midGame = new ChessGame();
        midGame.makeMove(new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null));
        facade.gameToLoad = midGame;
        client.execute(new Command(Command.Type.PLAY, List.of("1", color)));

        String rendered = client.execute(new Command(Command.Type.REDRAW, List.of()));

        assertEquals(BoardRenderer.render(midGame.getBoard(), expectedPerspective), rendered);
    }

    @Test
    public void highlightShowsLegalMovesForEitherTeamRegardlessOfTurnAndForObservers() throws Exception {
        client.execute(new Command(Command.Type.OBSERVE, List.of("1")));

        String whitePawn = client.execute(new Command(Command.Type.HIGHLIGHT, List.of("e2")));
        String blackKnight = client.execute(new Command(Command.Type.HIGHLIGHT, List.of("g8")));
        String trappedRook = client.execute(new Command(Command.Type.HIGHLIGHT, List.of("a1")));

        ChessBoard initial = new ChessGame().getBoard();
        assertEquals(BoardRenderer.render(
                initial,
                TeamColor.WHITE,
                new ChessPosition(2, 5),
                Set.of(new ChessPosition(3, 5), new ChessPosition(4, 5))), whitePawn);
        assertEquals(BoardRenderer.render(
                initial,
                TeamColor.WHITE,
                new ChessPosition(8, 7),
                Set.of(new ChessPosition(6, 6), new ChessPosition(6, 8))), blackKnight);
        assertEquals(BoardRenderer.render(
                initial,
                TeamColor.WHITE,
                new ChessPosition(1, 1),
                Set.of()), trappedRook);
        assertTrue(facade.sentMoves.isEmpty());
    }

    @Test
    public void highlightRespectsPinsCastlingAndEnPassant() throws Exception {
        // Set up en passant + White kingside castling + pinned d2 pawn
        ChessGame tactical = new ChessGame();
        ChessBoard board = new ChessBoard();
        board.addPiece(new ChessPosition(1, 5), new ChessPiece(TeamColor.WHITE, PieceType.KING));
        board.addPiece(new ChessPosition(1, 8), new ChessPiece(TeamColor.WHITE, PieceType.ROOK));
        board.addPiece(new ChessPosition(2, 5), new ChessPiece(TeamColor.WHITE, PieceType.ROOK));
        board.addPiece(new ChessPosition(8, 5), new ChessPiece(TeamColor.BLACK, PieceType.ROOK));
        board.addPiece(new ChessPosition(8, 1), new ChessPiece(TeamColor.BLACK, PieceType.KING));
        tactical.setBoard(board);
        facade.gameToLoad = tactical;

        client.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        // e2 rook is pinned along the e-file by Black's e8 rook, so it can only move along column 5
        String pinnedRook = client.execute(new Command(Command.Type.HIGHLIGHT, List.of("e2")));
        Set<ChessPosition> eFileMoves = Set.of(
                new ChessPosition(3, 5), new ChessPosition(4, 5), new ChessPosition(5, 5),
                new ChessPosition(6, 5), new ChessPosition(7, 5), new ChessPosition(8, 5));
        assertEquals(BoardRenderer.render(board, TeamColor.WHITE, new ChessPosition(2, 5), eFileMoves), pinnedRook);

        // White king on e1 can castle kingside to g1
        String castlingKing = client.execute(new Command(Command.Type.HIGHLIGHT, List.of("e1")));
        assertEquals(BoardRenderer.render(
                board,
                TeamColor.WHITE,
                new ChessPosition(1, 5),
                Set.of(
                        new ChessPosition(1, 4), new ChessPosition(1, 6), new ChessPosition(1, 7),
                        new ChessPosition(2, 4), new ChessPosition(2, 6))), castlingKing);

        // En passant: after White e2-e4, Black a7-a6, White e4-e5, Black d7-d5, highlighting e5 includes d6
        ChessGame enPassantGame = new ChessGame();
        enPassantGame.makeMove(new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null));
        enPassantGame.makeMove(new ChessMove(new ChessPosition(7, 1), new ChessPosition(6, 1), null));
        enPassantGame.makeMove(new ChessMove(new ChessPosition(4, 5), new ChessPosition(5, 5), null));
        enPassantGame.makeMove(new ChessMove(new ChessPosition(7, 4), new ChessPosition(5, 4), null));
        facade.gameToLoad = enPassantGame;
        ChessClient epClient = new ChessClient(facade);
        epClient.execute(new Command(Command.Type.LOGIN, List.of("Alice", "secret")));
        epClient.execute(new Command(Command.Type.LIST, List.of()));
        epClient.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        String epHighlighted = epClient.execute(new Command(Command.Type.HIGHLIGHT, List.of("e5")));
        assertEquals(BoardRenderer.render(
                enPassantGame.getBoard(),
                TeamColor.WHITE,
                new ChessPosition(5, 5),
                Set.of(new ChessPosition(6, 4), new ChessPosition(6, 5))), epHighlighted);
    }

    @Test
    public void highlightRejectsEmptyAndOutOfBoundsSquaresGracefully() throws ClientException {
        client.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        ClientException empty = assertThrows(ClientException.class,
                () -> client.execute(new Command(Command.Type.HIGHLIGHT, List.of("e4"))));
        assertEquals("There is no piece on e4.", empty.getMessage());

        for (String invalid : List.of("z9", "a0", "h9", "e2e4", "12")) {
            ClientException badSquare = assertThrows(ClientException.class,
                    () -> client.execute(new Command(Command.Type.HIGHLIGHT, List.of(invalid))));
            assertEquals("Enter a board square from a1 to h8 (for example, e2).", badSquare.getMessage());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "queen, QUEEN",
            "q, QUEEN",
            "rook, ROOK",
            "r, ROOK",
            "bishop, BISHOP",
            "b, BISHOP",
            "knight, KNIGHT",
            "n, KNIGHT"
    })
    public void pawnPromotionSupportsBothInlineAndPromptedChoices(String inputChoice, PieceType expectedPiece)
            throws Exception {
        facade.gameToLoad = whitePromotionReadyGame();

        String inlineOutput = run("play 1 white\nmove a7 a8 " + inputChoice + "\nleave\nquit\n");
        assertEquals(new ChessMove(new ChessPosition(7, 1), new ChessPosition(8, 1), expectedPiece),
                facade.sentMoves.getLast().move());
        assertFalse(inlineOutput.contains("Promotion piece"));

        facade.gameToLoad = whitePromotionReadyGame();
        ChessClient promptedClient = new ChessClient(facade);
        promptedClient.execute(new Command(Command.Type.LOGIN, List.of("Alice", "secret")));
        promptedClient.execute(new Command(Command.Type.LIST, List.of()));
        StringWriter transcript = new StringWriter();
        new Repl(
                new StringReader("play 1 white\nmove a7 a8\n" + inputChoice + "\nleave\nquit\n"),
                new PrintWriter(transcript),
                promptedClient).run();

        assertTrue(transcript.toString().contains("Promotion piece (queen/rook/bishop/knight): "));
        assertEquals(new ChessMove(new ChessPosition(7, 1), new ChessPosition(8, 1), expectedPiece),
                facade.sentMoves.getLast().move());
    }

    @Test
    public void invalidPromotionInputsAreRejectedWithoutSendingMoves() throws ClientException {
        facade.gameToLoad = whitePromotionReadyGame();
        client.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        ClientException badPiece = assertThrows(ClientException.class,
                () -> client.execute(new Command(Command.Type.MOVE, List.of("a7", "a8", "king"))));
        assertEquals("Choose queen, rook, bishop, or knight for promotion.", badPiece.getMessage());

        facade.gameToLoad = new ChessGame();
        ChessClient normalClient = new ChessClient(facade);
        normalClient.execute(new Command(Command.Type.LOGIN, List.of("Alice", "secret")));
        normalClient.execute(new Command(Command.Type.LIST, List.of()));
        normalClient.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        ClientException nonPawnPromo = assertThrows(ClientException.class,
                () -> normalClient.execute(new Command(Command.Type.MOVE, List.of("e2", "e4", "queen"))));
        assertEquals("Only pawns reaching the back rank can promote.", nonPawnPromo.getMessage());
        assertTrue(facade.sentMoves.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"no", "n", "cancel"})
    public void decliningResignationCancelsWithoutForfeitingOrLeavingGame(String answer) {
        String output = run("play 1 white\nresign\n" + answer + "\nleave\nquit\n");

        assertTrue(output.contains("Are you sure you want to resign? (yes/no): "));
        assertTrue(output.contains("Resignation cancelled."));
        assertTrue(facade.resignedGames.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "YES", "y"})
    public void confirmingResignationSendsResignAndKeepsClientInGame(String answer) {
        String output = run("play 1 white\nresign\n" + answer + "\nredraw\nleave\nquit\n");

        assertTrue(output.contains("Are you sure you want to resign? (yes/no): "));
        assertTrue(output.contains("Player resigned the game."));
        assertEquals(List.of(new ClientFacadeStub.GameResign(501, "private-LOGIN-token")), facade.resignedGames);
        assertEquals(List.of(new ClientFacadeStub.GameLeave(501, "private-LOGIN-token")), facade.leftGames);
    }

    @Test
    public void observersCannotMoveOrResignAndAreNotPrompted() {
        String output = run("observe 1\nhelp\nmove e2 e4\nmove\nresign\nleave\nquit\n");

        assertTrue(output.contains("Observers cannot make moves."));
        assertTrue(output.contains("Observers cannot resign."));
        assertFalse(output.contains("From square: "));
        assertFalse(output.contains("Are you sure you want to resign?"));
        assertTrue(facade.sentMoves.isEmpty());
        assertTrue(facade.resignedGames.isEmpty());
    }

    private ChessGame whitePromotionReadyGame() {
        ChessGame game = new ChessGame();
        ChessBoard board = new ChessBoard();
        board.addPiece(new ChessPosition(7, 1), new ChessPiece(TeamColor.WHITE, PieceType.PAWN));
        board.addPiece(new ChessPosition(1, 5), new ChessPiece(TeamColor.WHITE, PieceType.KING));
        board.addPiece(new ChessPosition(8, 5), new ChessPiece(TeamColor.BLACK, PieceType.KING));
        game.setBoard(board);
        game.setTeamTurn(TeamColor.WHITE);
        return game;
    }

    private String run(String input) {
        StringWriter transcript = new StringWriter();
        new Repl(new StringReader(input), new PrintWriter(transcript), client).run();
        return transcript.toString();
    }
}

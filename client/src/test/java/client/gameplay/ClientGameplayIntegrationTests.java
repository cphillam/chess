package client.gameplay;

import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import client.Command;
import client.ServerFacadeTestSupport;
import org.junit.jupiter.api.Test;
import ui.Repl;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ClientGameplayIntegrationTests extends ServerFacadeTestSupport {
    @Test
    public void livePlayersAndObserverExchangeMovesRedrawHighlightAndResignCleanly() throws Exception {
        try (LiveGameplayTable table = LiveGameplayTable.open(serverURL.toString(), "Live Table")) {
            String highlighted = table.white.execute(new Command(Command.Type.HIGHLIGHT, List.of("e2")));
            assertTrue(highlighted.contains("\u001b[48;5;12m"));
            assertTrue(highlighted.contains("\u001b[48;5;46m"));

            table.playWhite("e2", "e4");
            assertTrue(String.join("\n", table.observerAsync).contains("e4"));

            table.whiteAsync.clear();
            table.white.execute(new Command(Command.Type.MOVE, List.of("d2", "d4")));
            assertTrue(table.whiteAsync.contains("It is not your turn."));

            table.playBlack("e7", "e5");
            String blackRedraw = table.black.execute(new Command(Command.Type.REDRAW, List.of()));
            assertTrue(LiveGameplayTable.stripAnsi(blackRedraw).contains("h  g  f  e  d  c  b  a"));

            StringWriter blackTranscript = new StringWriter();
            new Repl(
                    new StringReader("resign\nno\nresign\nyes\nmove d7 d5\nleave\nquit\n"),
                    new PrintWriter(blackTranscript),
                    table.black).run();
            String blackOut = blackTranscript.toString();
            assertTrue(blackOut.contains("Resignation cancelled."));
            assertTrue(blackOut.contains("bob resigned the game."));
            assertTrue(blackOut.contains("The game is already over."));
        }
    }

    @Test
    public void livePawnPromotionPromptsAndPromotesPieceOnServer() throws Exception {
        try (LiveGameplayTable table = LiveGameplayTable.open(serverURL.toString(), "Promo Game")) {
            table.playWhite("a2", "a4");
            table.playBlack("b7", "b5");
            table.playWhite("a4", "b5");
            table.playBlack("a7", "a6");
            table.playWhite("b5", "a6");
            table.playBlack("b8", "c6");
            table.playWhite("a6", "a7");
            table.playBlack("a8", "b8");

            StringWriter transcript = new StringWriter();
            new Repl(
                    new StringReader("move a7 a8\nknight\nleave\nquit\n"),
                    new PrintWriter(transcript),
                    table.white).run();
            assertTrue(transcript.toString().contains("Promotion piece (queen/rook/bishop/knight): "));

            awaitCondition(() -> table.black.getCurrentGame().getBoard().getPiece(new ChessPosition(8, 1)) != null);
            assertEquals(PieceType.KNIGHT,
                    table.black.getCurrentGame().getBoard().getPiece(new ChessPosition(8, 1)).getPieceType());
        }
    }
}

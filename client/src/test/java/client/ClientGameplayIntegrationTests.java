package client;

import chess.ChessGame.TeamColor;
import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import org.junit.jupiter.api.Test;
import ui.Repl;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

public class ClientGameplayIntegrationTests extends ServerFacadeTestSupport {
    @Test
    public void livePlayersAndObserverExchangeMovesRedrawHighlightAndResignCleanly() throws Exception {
        ServerFacade whiteFacade = new ServerFacade(serverURL.toString());
        ServerFacade blackFacade = new ServerFacade(serverURL.toString());
        ServerFacade observerFacade = new ServerFacade(serverURL.toString());

        ChessClient whiteClient = new ChessClient(whiteFacade);
        ChessClient blackClient = new ChessClient(blackFacade);
        ChessClient observerClient = new ChessClient(observerFacade);

        List<String> blackAsync = new CopyOnWriteArrayList<>();
        List<String> observerAsync = new CopyOnWriteArrayList<>();
        blackClient.setAsyncOutput(blackAsync::add);
        observerClient.setAsyncOutput(observerAsync::add);

        try {
            whiteClient.execute(new Command(Command.Type.REGISTER, List.of("alice", "secret", "alice@example.com")));
            whiteClient.execute(new Command(Command.Type.CREATE, List.of("Live Table")));
            whiteClient.execute(new Command(Command.Type.LIST, List.of()));
            whiteClient.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

            blackClient.execute(new Command(Command.Type.REGISTER, List.of("bob", "secret", "bob@example.com")));
            blackClient.execute(new Command(Command.Type.LIST, List.of()));
            blackClient.execute(new Command(Command.Type.PLAY, List.of("1", "black")));

            observerClient.execute(new Command(Command.Type.REGISTER, List.of("cara", "secret", "cara@example.com")));
            observerClient.execute(new Command(Command.Type.LIST, List.of()));
            observerClient.execute(new Command(Command.Type.OBSERVE, List.of("1")));

            // White highlights e2, then plays e2->e4
            String highlighted = whiteClient.execute(new Command(Command.Type.HIGHLIGHT, List.of("e2")));
            assertTrue(highlighted.contains("\u001b[48;5;12m"));
            assertTrue(highlighted.contains("\u001b[48;5;46m"));

            whiteClient.execute(new Command(Command.Type.MOVE, List.of("e2", "e4")));
            assertEquals(TeamColor.BLACK, whiteClient.getCurrentGame().getTeamTurn());

            // Wait briefly for async broadcast to Black and Observer
            awaitCondition(() -> blackClient.getCurrentGame().getTeamTurn() == TeamColor.BLACK
                    && observerClient.getCurrentGame().getTeamTurn() == TeamColor.BLACK);
            assertTrue(String.join("\n", observerAsync).contains("e4"));

            // Out-of-turn move by White is rejected safely by the server
            List<String> whiteAsync = new CopyOnWriteArrayList<>();
            whiteClient.setAsyncOutput(whiteAsync::add);
            whiteClient.execute(new Command(Command.Type.MOVE, List.of("d2", "d4")));
            assertTrue(whiteAsync.contains("It is not your turn."));

            // Black plays e7->e5 and redraws from Black's perspective
            blackClient.execute(new Command(Command.Type.MOVE, List.of("e7", "e5")));
            String blackRedraw = blackClient.execute(new Command(Command.Type.REDRAW, List.of()));
            assertTrue(blackRedraw.replaceAll("\u001b\\[[0-9;]*m", "").contains("h  g  f  e  d  c  b  a"));

            // Black cancels resignation first, then confirms resignation
            StringWriter blackTranscript = new StringWriter();
            new Repl(
                    new StringReader("resign\nno\nresign\nyes\nmove d7 d5\nleave\nquit\n"),
                    new PrintWriter(blackTranscript),
                    blackClient).run();
            String blackOut = blackTranscript.toString();
            assertTrue(blackOut.contains("Resignation cancelled."));
            assertTrue(blackOut.contains("bob resigned the game."));
            assertTrue(blackOut.contains("The game is already over."));
        } finally {
            whiteClient.exit();
            blackClient.exit();
            observerClient.exit();
        }
    }

    @Test
    public void livePawnPromotionPromptsAndPromotesPieceOnServer() throws Exception {
        // Legal path for White pawn promotion on a8: a2-a4, b7-b5, a4xb5, a7-a6, b5xa6, b8-c6, a6-a7, a8-b8, a7-a8=N
        ServerFacade whiteFacade = new ServerFacade(serverURL.toString());
        ServerFacade blackFacade = new ServerFacade(serverURL.toString());
        ChessClient white = new ChessClient(whiteFacade);
        ChessClient black = new ChessClient(blackFacade);
        try {
            white.execute(new Command(Command.Type.REGISTER, List.of("alice", "secret", "alice@example.com")));
            white.execute(new Command(Command.Type.CREATE, List.of("Promo Game")));
            white.execute(new Command(Command.Type.LIST, List.of()));
            white.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

            black.execute(new Command(Command.Type.REGISTER, List.of("bob", "secret", "bob@example.com")));
            black.execute(new Command(Command.Type.LIST, List.of()));
            black.execute(new Command(Command.Type.PLAY, List.of("1", "black")));

            white.execute(new Command(Command.Type.MOVE, List.of("a2", "a4")));
            awaitCondition(() -> black.getCurrentGame().getTeamTurn() == TeamColor.BLACK);
            black.execute(new Command(Command.Type.MOVE, List.of("b7", "b5")));
            awaitCondition(() -> white.getCurrentGame().getTeamTurn() == TeamColor.WHITE);
            white.execute(new Command(Command.Type.MOVE, List.of("a4", "b5")));
            awaitCondition(() -> black.getCurrentGame().getTeamTurn() == TeamColor.BLACK);
            black.execute(new Command(Command.Type.MOVE, List.of("a7", "a6")));
            awaitCondition(() -> white.getCurrentGame().getTeamTurn() == TeamColor.WHITE);
            white.execute(new Command(Command.Type.MOVE, List.of("b5", "a6")));
            awaitCondition(() -> black.getCurrentGame().getTeamTurn() == TeamColor.BLACK);
            black.execute(new Command(Command.Type.MOVE, List.of("b8", "c6")));
            awaitCondition(() -> white.getCurrentGame().getTeamTurn() == TeamColor.WHITE);
            white.execute(new Command(Command.Type.MOVE, List.of("a6", "a7")));
            awaitCondition(() -> black.getCurrentGame().getTeamTurn() == TeamColor.BLACK);
            black.execute(new Command(Command.Type.MOVE, List.of("a8", "b8")));
            awaitCondition(() -> white.getCurrentGame().getTeamTurn() == TeamColor.WHITE);

            StringWriter transcript = new StringWriter();
            new Repl(
                    new StringReader("move a7 a8\nknight\nleave\nquit\n"),
                    new PrintWriter(transcript),
                    white).run();
            assertTrue(transcript.toString().contains("Promotion piece (queen/rook/bishop/knight): "));

            awaitCondition(() -> black.getCurrentGame().getBoard().getPiece(new ChessPosition(8, 1)) != null);
            assertEquals(PieceType.KNIGHT,
                    black.getCurrentGame().getBoard().getPiece(new ChessPosition(8, 1)).getPieceType());
        } finally {
            white.exit();
            black.exit();
        }
    }

    private void awaitCondition(Check condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.ok()) {
                return;
            }
            Thread.sleep(20L);
        }
        assertTrue(condition.ok(), "Timed out waiting for live WebSocket update");
    }

    @FunctionalInterface
    private interface Check {
        boolean ok();
    }
}

package client.gameplay;

import chess.ChessGame.TeamColor;
import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import client.ChessClient;
import client.ClientException;
import client.Command;
import client.ServerFacade;
import client.ServerFacadeTestSupport;
import org.junit.jupiter.api.Test;
import server.Server;
import ui.Repl;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ClientEndToEndGameplayTests extends ServerFacadeTestSupport {
    @Test
    public void fullGameThroughEnPassantAndCheckmatePersistsAcrossMySqlServerRestart() throws Exception {
        Server firstServer = new Server();
        int firstPort = firstServer.run(0);
        try (LiveGameplayTable table = LiveGameplayTable.open("http://localhost:" + firstPort, "Title Match")) {
            assertTrue(LiveGameplayTable.stripAnsi(table.whiteJoinOutput).contains("a  b  c  d  e  f  g  h"));
            assertTrue(LiveGameplayTable.stripAnsi(table.blackJoinOutput).contains("h  g  f  e  d  c  b  a"));
            assertTrue(LiveGameplayTable.stripAnsi(table.observerJoinOutput).contains("a  b  c  d  e  f  g  h"));

            playEnPassantCheckmateSequence(table);
            assertPostGameCommandsRejected(table);
        } finally {
            firstServer.stop();
        }

        assertCompletedGamePersistsAfterServerRestart();
    }

    @Test
    public void checkNotificationLeaveReplacementJoinAndKingsideCastlingWorkAcrossLiveClients() throws Exception {
        ChessClient replacement = new ChessClient(new ServerFacade(serverURL.toString()));
        try (LiveGameplayTable table = LiveGameplayTable.open(serverURL.toString(), "Relay Match")) {
            table.playWhite("e2", "e4");
            table.playBlack("d7", "d5");
            table.playWhite("f1", "b5");
            awaitCondition(() -> String.join("\n", table.observerAsync).contains("bob (Black) is in check."));

            table.blackAsync.clear();
            table.black.execute(new Command(Command.Type.MOVE, List.of("a7", "a6")));
            assertTrue(table.blackAsync.contains("That move is not legal."));

            table.playBlack("c7", "c6");
            table.playWhite("g1", "f3");
            table.playBlack("g8", "f6");

            table.white.execute(new Command(Command.Type.LEAVE, List.of()));
            awaitCondition(() -> String.join("\n", table.observerAsync).contains("alice left the game."));

            replacement.execute(new Command(Command.Type.REGISTER, List.of("dave", "secret", "dave@example.com")));
            String lobby = replacement.execute(new Command(Command.Type.LIST, List.of()));
            assertTrue(lobby.contains("White: (open)") && lobby.contains("Black: bob"));

            replacement.execute(new Command(Command.Type.PLAY, List.of("1", "white")));
            replacement.execute(new Command(Command.Type.MOVE, List.of("e1", "g1")));
            awaitCondition(() -> table.observer.getCurrentGame().getTeamTurn() == TeamColor.BLACK);

            assertEquals(PieceType.KING,
                    table.observer.getCurrentGame().getBoard().getPiece(new ChessPosition(1, 7)).getPieceType());
            assertEquals(PieceType.ROOK,
                    table.observer.getCurrentGame().getBoard().getPiece(new ChessPosition(1, 6)).getPieceType());
        } finally {
            replacement.exit();
        }
    }

    private void playEnPassantCheckmateSequence(LiveGameplayTable table) throws Exception {
        table.playWhite("e2", "e4");
        table.playBlack("a7", "a6");
        table.playWhite("e4", "e5");
        table.playBlack("f7", "f5");

        table.playWhite("e5", "f6");
        assertNull(table.observer.getCurrentGame().getBoard().getPiece(new ChessPosition(5, 6)));
        assertEquals(PieceType.PAWN,
                table.observer.getCurrentGame().getBoard().getPiece(new ChessPosition(6, 6)).getPieceType());

        table.playBlack("g7", "g5");
        table.white.execute(new Command(Command.Type.MOVE, List.of("d1", "h5")));
        awaitCondition(() -> String.join("\n", table.observerAsync).contains("is in checkmate. alice wins!")
                && String.join("\n", table.blackAsync).contains("is in checkmate. alice wins!")
                && String.join("\n", table.whiteAsync).contains("is in checkmate. alice wins!"));
        assertTrue(table.observer.getCurrentGame().isGameOver());
    }

    private void assertPostGameCommandsRejected(LiveGameplayTable table) throws ClientException {
        table.blackAsync.clear();
        table.black.execute(new Command(Command.Type.MOVE, List.of("h7", "h6")));
        assertTrue(table.blackAsync.contains("The game is already over."));
        table.black.setPrompter(ignored -> "yes");
        table.black.execute(new Command(Command.Type.RESIGN, List.of()));
        assertEquals(2, table.blackAsync.stream().filter("The game is already over."::equals).count());
    }

    private void assertCompletedGamePersistsAfterServerRestart() {
        Server restartedServer = new Server();
        int restartedPort = restartedServer.run(0);
        ChessClient returningBlack = new ChessClient(new ServerFacade("http://localhost:" + restartedPort));
        try {
            StringWriter transcript = new StringWriter();
            new Repl(
                    new StringReader("login bob secret\nlist\nplay 1 black\nmove h7 h6\nresign\nyes\nleave\nquit\n"),
                    new PrintWriter(transcript),
                    returningBlack).run();
            String output = transcript.toString();
            assertTrue(output.contains("Title Match"));
            assertTrue(output.contains("Playing game 1 as Black."));
            assertEquals(2, output.lines().filter(line -> line.endsWith("The game is already over.")).count());
        } finally {
            returningBlack.exit();
            restartedServer.stop();
        }
    }
}

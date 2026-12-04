package client;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPosition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import ui.Repl;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ClientPlayTests {
    private final ClientFacadeStub facade = new ClientFacadeStub();
    private final ChessClient client = new ChessClient(facade);

    @BeforeEach
    public void signInAndListGames() throws ClientException {
        facade.games = List.of(new GameSummary(4021, null, null, "Friday Chess"), new GameSummary(88, null, null, "Saturday Chess"));
        client.execute(new Command(Command.Type.LOGIN, List.of("Alice", "private-password")));
        client.execute(new Command(Command.Type.LIST, List.of()));
    }

    @ParameterizedTest
    @CsvSource({"white, WHITE, White, abcdefgh", "bLaCk, BLACK, Black, hgfedcba",
            "' white ', WHITE, White, abcdefgh", "' BLACK ', BLACK, Black, hgfedcba"})
    public void playJoinsOpensWebSocketAndRendersActualLoadedGame(String color, String canonical, String label, String files)
            throws Exception {
        ChessGame midGame = new ChessGame();
        midGame.makeMove(new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null));
        facade.gameToLoad = midGame;

        String output = client.execute(new Command(Command.Type.PLAY, List.of("2", color)));

        assertEquals(List.of(new ClientFacadeStub.GameJoin(88, canonical, "private-LOGIN-token")), facade.joinedGames);
        assertEquals(List.of(new ClientFacadeStub.GameConnect(88, "private-LOGIN-token")), facade.connectedGames);
        assertEquals(1, facade.listTokens.size());
        assertEquals(ChessClient.State.IN_GAME, client.getState());
        assertEquals(midGame, client.getCurrentGame());
        assertTrue(client.availableCommands().containsAll(List.of(Command.Type.HELP, Command.Type.LEAVE, Command.Type.QUIT)));
        assertEquals("in game> ", client.prompt());
        assertTrue(output.contains("Playing game 2 as " + label + "."));
        assertEquals(2, plain(output).lines().filter(line -> files.equals(line.replace(" ", ""))).count());
        assertFalse(output.contains("private"));
        assertFalse(output.contains("4021"));
        assertFalse(output.contains("88"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hello", "1.5", "2147483648", "-1", "0", "3"})
    public void invalidGameNumbersCannotSendJoinRequests(String number) {
        ClientException error = assertThrows(ClientException.class,
                () -> client.execute(new Command(Command.Type.PLAY, List.of(number, "white"))));

        assertEquals(ClientException.Kind.BAD_REQUEST, error.getKind());
        assertTrue(facade.joinedGames.isEmpty());
        assertTrue(facade.connectedGames.isEmpty());
        assertEquals(1, facade.listTokens.size());
        assertEquals(ChessClient.State.SIGNED_IN, client.getState());
    }

    @ParameterizedTest
    @ValueSource(strings = {"red", "observe", "whte", "WHITE BLACK"})
    public void invalidColorsCannotSendJoinRequests(String color) {
        ClientException error = assertThrows(ClientException.class,
                () -> client.execute(new Command(Command.Type.PLAY, List.of("1", color))));

        assertEquals("Choose white or black.", error.getMessage());
        assertTrue(facade.joinedGames.isEmpty());
        assertEquals(ChessClient.State.SIGNED_IN, client.getState());
    }

    @Test
    public void aNewSessionRequiresListingBeforePlay() throws ClientException {
        client.execute(new Command(Command.Type.LOGOUT, List.of()));
        client.execute(new Command(Command.Type.LOGIN, List.of("Bob", "private-password")));

        ClientException error = assertThrows(ClientException.class,
                () -> client.execute(new Command(Command.Type.PLAY, List.of("1", "white"))));

        assertEquals("Run list before choosing a game.", error.getMessage());
        assertTrue(facade.joinedGames.isEmpty());
    }

    @Test
    public void anEmptyListingCannotBePlayed() throws ClientException {
        facade.games = List.of();
        client.execute(new Command(Command.Type.LIST, List.of()));

        assertThrows(ClientException.class, () -> client.execute(new Command(Command.Type.PLAY, List.of("1", "white"))));

        assertTrue(facade.joinedGames.isEmpty());
        assertEquals(ChessClient.State.SIGNED_IN, client.getState());
    }

    @ParameterizedTest
    @EnumSource(value = ClientException.Kind.class, names = {"ALREADY_TAKEN", "BAD_REQUEST", "CONNECTION_ERROR", "SERVER_ERROR"})
    public void failedJoinsLeaveTheLobbyAndSelectionAvailableForRetrying(ClientException.Kind kind) throws ClientException {
        ClientException failure = new ClientException(kind, "Unable to join the game. Please try again.");
        facade.nextFailure = failure;

        assertSame(failure, assertThrows(ClientException.class,
                () -> client.execute(new Command(Command.Type.PLAY, List.of("1", "white")))));

        assertEquals(ChessClient.State.SIGNED_IN, client.getState());
        assertEquals(4021, client.gameForNumber(1).gameID());
        assertTrue(client.availableCommands().contains(Command.Type.PLAY));
        client.execute(new Command(Command.Type.PLAY, List.of("1", "black")));
        assertEquals(ChessClient.State.IN_GAME, client.getState());
        assertEquals(List.of(new ClientFacadeStub.GameJoin(4021, "WHITE", "private-LOGIN-token"),
                new ClientFacadeStub.GameJoin(4021, "BLACK", "private-LOGIN-token")), facade.joinedGames);
    }

    @Test
    public void webSocketFailureAfterHttpJoinCleansUpAndRemainsInSignedInLobby() {
        facade.nextWebSocketFailure = new ClientException(
                ClientException.Kind.CONNECTION_ERROR, "WebSocket handshake failed");

        ClientException error = assertThrows(ClientException.class,
                () -> client.execute(new Command(Command.Type.PLAY, List.of("1", "white"))));

        assertEquals(ClientException.Kind.CONNECTION_ERROR, error.getKind());
        assertTrue(error.getMessage().contains("Joined the seat, but could not open the live game connection."));
        assertEquals(ChessClient.State.SIGNED_IN, client.getState());
        assertEquals(1, facade.disconnectCalls);
    }

    @Test
    public void anExpiredJoinSessionClearsAuthenticationAndSelections() {
        facade.nextFailure = new ClientException(ClientException.Kind.UNAUTHORIZED, "Please log in and try again.");

        ClientException error = assertThrows(ClientException.class,
                () -> client.execute(new Command(Command.Type.PLAY, List.of("1", "white"))));

        assertEquals(ClientException.Kind.UNAUTHORIZED, error.getKind());
        assertEquals(ChessClient.State.SIGNED_OUT, client.getState());
        assertTrue(client.availableCommands().contains(Command.Type.LOGIN));
        assertThrows(ClientException.class, () -> client.gameForNumber(1));
    }

    @Test
    public void leaveSendsLeaveCommandDisconnectsAndReturnsToTheLobby() throws ClientException {
        client.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        String response = client.execute(new Command(Command.Type.LEAVE, List.of()));

        assertEquals("Left the game and returned to the lobby.", response);
        assertEquals(ChessClient.State.SIGNED_IN, client.getState());
        assertEquals(List.of(new ClientFacadeStub.GameLeave(4021, "private-LOGIN-token")), facade.leftGames);
        assertTrue(facade.disconnectCalls >= 1);
        assertTrue(client.availableCommands().contains(Command.Type.LIST));
        assertTrue(client.availableCommands().contains(Command.Type.PLAY));
        assertThrows(ClientException.class, () -> client.execute(new Command(Command.Type.LEAVE, List.of())));
    }

    @Test
    public void asyncMessagesUpdateBoardTranslateErrorsSafelyAndHandleDisconnect() throws Exception {
        List<String> asyncTranscript = new ArrayList<>();
        client.setAsyncOutput(asyncTranscript::add);
        client.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        ChessGame moved = new ChessGame();
        moved.makeMove(new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null));
        client.notify(new LoadGameMessage(moved));
        client.notify(new NotificationMessage("Bob joined the game as Black."));
        client.notify(new ErrorMessage("Error: SQLException private-token gameID=4021"));

        assertEquals(moved, client.getCurrentGame());
        assertEquals(3, asyncTranscript.size());
        assertTrue(asyncTranscript.get(0).contains("♔"));
        assertEquals("Bob joined the game as Black.", asyncTranscript.get(1));
        assertEquals("The server rejected that action. Type help to see available commands.", asyncTranscript.get(2));
        assertFalse(String.join("\n", asyncTranscript).contains("private-token"));
        assertFalse(String.join("\n", asyncTranscript).contains("4021"));

        client.onDisconnect("Socket closed");
        assertEquals(ChessClient.State.SIGNED_IN, client.getState());
        assertEquals("Connection to the game was lost. Returned to the lobby.", asyncTranscript.get(3));
    }

    @ParameterizedTest
    @EnumSource(value = Command.Type.class, names = {"REGISTER", "LOGIN", "LOGOUT", "CREATE", "LIST", "PLAY", "OBSERVE"})
    public void inGameModeRejectsLobbyCommandsBeforeTheyCanSendRequests(Command.Type type) throws ClientException {
        client.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        assertThrows(ClientException.class, () -> client.execute(new Command(type, List.of())));

        assertEquals(ChessClient.State.IN_GAME, client.getState());
        assertEquals(1, facade.authRequests.size());
        assertEquals(1, facade.joinedGames.size());
        assertEquals(1, facade.listTokens.size());
        assertTrue(facade.createdGames.isEmpty());
        assertTrue(facade.logoutTokens.isEmpty());
    }

    @Test
    public void promptedAndInlinePlayUseInGameHelpAndLeaveToTheLobby() {
        String output = run("play\n1\nbLaCk\nhelp\ncreate\nleave\nhelp\nplay 2 white\nhelp\nleave\nquit\n");

        assertEquals(List.of(new ClientFacadeStub.GameJoin(4021, "BLACK", "private-LOGIN-token"),
                new ClientFacadeStub.GameJoin(88, "WHITE", "private-LOGIN-token")), facade.joinedGames);
        assertEquals(List.of(new ClientFacadeStub.GameLeave(4021, "private-LOGIN-token"),
                new ClientFacadeStub.GameLeave(88, "private-LOGIN-token")), facade.leftGames);
        assertTrue(output.contains("Game number: "));
        assertTrue(output.contains("Color: "));
        assertTrue(output.contains("Playing game 1 as Black."));
        assertTrue(output.contains("Playing game 2 as White."));
        String inGameHelp = output.substring(output.indexOf("in game> "), output.indexOf("Left the game and returned to the lobby."));
        assertTrue(inGameHelp.contains("leave - Leave the game and return to the lobby."));
        assertTrue(inGameHelp.contains("quit - Exit the client."));
        assertFalse(inGameHelp.contains("create <"));
        assertFalse(inGameHelp.contains("Game name: "));
        assertTrue(output.contains("play <game number> <white|black>"));
        assertFalse(output.contains("private"));
        assertFalse(output.contains("4021"));
        assertFalse(output.contains("88"));
        assertEquals(ChessClient.State.QUIT, client.getState());
    }

    @Test
    public void invalidPlayInputRecoversWithoutSendingPartialRequests() {
        String output = run("play 1\nplay hello white\nplay 1 red\nplay 2 black\nleave\nquit\n");

        assertTrue(output.contains("Usage: play <game number> <white|black>"));
        assertTrue(output.contains("Enter a whole game number from the latest list."));
        assertTrue(output.contains("Choose white or black."));
        assertEquals(List.of(new ClientFacadeStub.GameJoin(88, "BLACK", "private-LOGIN-token")), facade.joinedGames);
    }

    @Test
    public void aRejectedJoinPrintsAFriendlyErrorWithoutShowingABoard() {
        facade.nextFailure = new ClientException(ClientException.Kind.ALREADY_TAKEN, "That seat is already taken.",
                new IOException("private database details"));

        String output = run("play 1 white\nhelp\nquit\n");

        assertTrue(output.contains("That seat is already taken."));
        assertTrue(output.contains("play <game number> <white|black>"));
        assertFalse(output.contains("Playing game"));
        assertFalse(output.contains("in game> "));
        assertFalse(output.contains("♔"));
        assertFalse(output.contains("private"));
        assertFalse(output.contains("Exception"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"quit\n", ""})
    public void quitAndEndOfInputLeaveAndDisconnectFromInGameMode(String ending) throws ClientException {
        client.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        String output = run(ending);

        assertTrue(output.contains("Goodbye!"));
        assertEquals(ChessClient.State.QUIT, client.getState());
        assertTrue(client.availableCommands().isEmpty());
        assertThrows(ClientException.class, () -> client.gameForNumber(1));
        assertTrue(facade.logoutTokens.isEmpty());
        assertEquals(List.of(new ClientFacadeStub.GameLeave(4021, "private-LOGIN-token")), facade.leftGames);
        assertTrue(facade.disconnectCalls >= 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"play\n", "play\n1\n"})
    public void endOfInputWhilePromptingDoesNotJoinAGame(String input) {
        String output = run(input);

        assertTrue(output.contains("Goodbye!"));
        assertTrue(facade.joinedGames.isEmpty());
        assertEquals(ChessClient.State.QUIT, client.getState());
    }

    private String run(String input) {
        StringWriter transcript = new StringWriter();
        new Repl(new StringReader(input), new PrintWriter(transcript), client).run();
        return transcript.toString();
    }

    private String plain(String output) {
        return output.replaceAll("\u001b\\[[0-9;]*m", "");
    }
}

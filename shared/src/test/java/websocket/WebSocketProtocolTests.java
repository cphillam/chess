package websocket;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPosition;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.commands.UserGameCommand.CommandType;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;
import websocket.messages.ServerMessage.ServerMessageType;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketProtocolTests {
    private static final Gson DEFAULT_GSON = new Gson();

    @ParameterizedTest
    @EnumSource(value = CommandType.class, names = {"CONNECT", "LEAVE", "RESIGN"})
    public void basicCommandsRoundTripWithExpectedFields(CommandType type) {
        UserGameCommand command = new UserGameCommand(type, "token-123", 42);

        String json = WebSocketJson.toJson(command);
        JsonObject tree = JsonParser.parseString(json).getAsJsonObject();
        assertEquals(type.name(), tree.get("commandType").getAsString());
        assertEquals("token-123", tree.get("authToken").getAsString());
        assertEquals(42, tree.get("gameID").getAsInt());
        assertFalse(tree.has("move"));

        UserGameCommand parsed = WebSocketJson.fromCommandJson(json);
        assertEquals(command, parsed);
        assertFalse(parsed instanceof MakeMoveCommand);
    }

    @Test
    public void makeMoveCommandRoundTripsWithMoveAndPromotion() {
        ChessMove move = new ChessMove(new ChessPosition(7, 5), new ChessPosition(8, 5), ChessPiece.PieceType.QUEEN);
        MakeMoveCommand command = new MakeMoveCommand("token-abc", 15, move);

        String json = WebSocketJson.toJson(command);
        JsonObject tree = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("MAKE_MOVE", tree.get("commandType").getAsString());
        assertEquals("token-abc", tree.get("authToken").getAsString());
        assertEquals(15, tree.get("gameID").getAsInt());
        assertTrue(tree.has("move"));

        UserGameCommand parsed = WebSocketJson.fromCommandJson(json);
        MakeMoveCommand parsedMove = assertInstanceOf(MakeMoveCommand.class, parsed);
        assertEquals(command, parsedMove);
        assertEquals(move, parsedMove.getMove());
    }

    @Test
    public void makeMoveCommandDeserializesPlainGsonPayload() {
        ChessMove move = new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);
        String json = DEFAULT_GSON.toJson(new MakeMoveCommand("tok", 9, move));

        MakeMoveCommand parsed = assertInstanceOf(MakeMoveCommand.class, WebSocketJson.fromCommandJson(json));
        assertEquals(CommandType.MAKE_MOVE, parsed.getCommandType());
        assertEquals("tok", parsed.getAuthToken());
        assertEquals(9, parsed.getGameID());
        assertEquals(move, parsed.getMove());
    }

    @Test
    public void loadGameMessageSerializesOnlyGameFieldAndRoundTrips() throws Exception {
        ChessGame game = new ChessGame();
        game.makeMove(new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null));
        LoadGameMessage message = new LoadGameMessage(game);

        String json = WebSocketJson.toJson(message);
        JsonObject tree = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("LOAD_GAME", tree.get("serverMessageType").getAsString());
        assertTrue(tree.has("game"));
        assertFalse(tree.has("message"));
        assertFalse(tree.has("errorMessage"));

        ServerMessage parsed = WebSocketJson.fromServerMessageJson(json);
        LoadGameMessage parsedLoad = assertInstanceOf(LoadGameMessage.class, parsed);
        assertEquals(ServerMessageType.LOAD_GAME, parsedLoad.getServerMessageType());
        assertEquals(game, parsedLoad.getGame());
        assertEquals(message, parsedLoad);
    }

    @Test
    public void errorMessageSerializesOnlyErrorMessageFieldAndRoundTrips() {
        ErrorMessage message = new ErrorMessage("Error: Invalid move.");

        String json = WebSocketJson.toJson(message);
        JsonObject tree = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("ERROR", tree.get("serverMessageType").getAsString());
        assertEquals("Error: Invalid move.", tree.get("errorMessage").getAsString());
        assertFalse(tree.has("game"));
        assertFalse(tree.has("message"));

        ServerMessage parsed = WebSocketJson.fromServerMessageJson(json);
        ErrorMessage parsedError = assertInstanceOf(ErrorMessage.class, parsed);
        assertEquals(message, parsedError);
        assertEquals("Error: Invalid move.", parsedError.getErrorMessage());
    }

    @Test
    public void notificationMessageSerializesOnlyMessageFieldAndRoundTrips() {
        NotificationMessage message = new NotificationMessage("Alice joined as White.");

        String json = WebSocketJson.toJson(message);
        JsonObject tree = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("NOTIFICATION", tree.get("serverMessageType").getAsString());
        assertEquals("Alice joined as White.", tree.get("message").getAsString());
        assertFalse(tree.has("game"));
        assertFalse(tree.has("errorMessage"));

        ServerMessage parsed = WebSocketJson.fromServerMessageJson(json);
        NotificationMessage parsedNote = assertInstanceOf(NotificationMessage.class, parsed);
        assertEquals(message, parsedNote);
        assertEquals("Alice joined as White.", parsedNote.getMessage());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ",
            "not json",
            "[]",
            "null",
            "{}",
            "{\"commandType\":null}",
            "{\"commandType\":\"UNKNOWN\",\"authToken\":\"tok\",\"gameID\":1}",
            "{\"commandType\":\"CONNECT\",\"authToken\":123,\"gameID\":1}",
            "{\"commandType\":\"CONNECT\",\"authToken\":\"tok\",\"gameID\":\"1\"}",
            "{\"commandType\":\"CONNECT\",\"authToken\":\"tok\",\"gameID\":1.5}",
            "{\"commandType\":\"CONNECT\",\"authToken\":\"tok\",\"gameID\":4294967297}",
            "{\"commandType\":\"MAKE_MOVE\",\"authToken\":\"tok\",\"gameID\":1,\"move\":"
                    + "{\"startPosition\":{\"row\":7,\"column\":1},"
                    + "\"endPosition\":{\"row\":8,\"column\":1},\"promotionPiece\":\"BOGUS\"}}",
            "{\"commandType\":\"CONNECT\",\"authToken\":\"tok\",\"gameID\":1} {}",
            "{commandType:\"CONNECT\"}"
    })
    public void invalidCommandPayloadsAreRejected(String payload) {
        assertThrows(JsonParseException.class, () -> WebSocketJson.fromCommandJson(payload));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ",
            "not json",
            "[]",
            "null",
            "{}",
            "{\"serverMessageType\":null}",
            "{\"serverMessageType\":\"UNKNOWN\"}",
            "{\"serverMessageType\":\"LOAD_GAME\"}",
            "{\"serverMessageType\":\"LOAD_GAME\",\"game\":null}",
            "{\"serverMessageType\":\"LOAD_GAME\",\"game\":{}}",
            "{\"serverMessageType\":\"LOAD_GAME\",\"game\":{\"board\":null}}",
            "{\"serverMessageType\":\"LOAD_GAME\",\"game\":{\"board\":{\"pieces\":[]}}}",
            "{\"serverMessageType\":\"ERROR\"}",
            "{\"serverMessageType\":\"ERROR\",\"errorMessage\":null}",
            "{\"serverMessageType\":\"ERROR\",\"errorMessage\":42}",
            "{\"serverMessageType\":\"NOTIFICATION\"}",
            "{\"serverMessageType\":\"NOTIFICATION\",\"message\":null}",
            "{\"serverMessageType\":\"NOTIFICATION\",\"message\":true}",
            "{\"serverMessageType\":\"NOTIFICATION\",\"message\":\"ok\"} {}"
    })
    public void invalidServerMessagePayloadsAreRejected(String payload) {
        assertThrows(JsonParseException.class, () -> WebSocketJson.fromServerMessageJson(payload));
    }

    @Test
    public void equalsAndHashCodeDifferentiateSubtypesAndValues() {
        ChessMove e2e4 = new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);
        ChessMove d2d4 = new ChessMove(new ChessPosition(2, 4), new ChessPosition(4, 4), null);

        UserGameCommand base = new UserGameCommand(CommandType.MAKE_MOVE, "tok", 1);
        MakeMoveCommand first = new MakeMoveCommand("tok", 1, e2e4);
        MakeMoveCommand same = new MakeMoveCommand("tok", 1, e2e4);
        MakeMoveCommand different = new MakeMoveCommand("tok", 1, d2d4);

        assertEquals(first, first);
        assertEquals(first, same);
        assertEquals(first.hashCode(), same.hashCode());
        assertNotEquals(first, different);
        assertNotEquals(first, base);

        ErrorMessage err1 = new ErrorMessage("Error: one");
        ErrorMessage err2 = new ErrorMessage("Error: one");
        ErrorMessage err3 = new ErrorMessage("Error: two");
        assertEquals(err1, err2);
        assertEquals(err1.hashCode(), err2.hashCode());
        assertNotEquals(err1, err3);
        assertNotEquals(err1, new NotificationMessage("Error: one"));

        NotificationMessage note1 = new NotificationMessage("hi");
        NotificationMessage note2 = new NotificationMessage("hi");
        NotificationMessage note3 = new NotificationMessage("bye");
        assertEquals(note1, note2);
        assertEquals(note1.hashCode(), note2.hashCode());
        assertNotEquals(note1, note3);

        LoadGameMessage load1 = new LoadGameMessage(new ChessGame());
        LoadGameMessage load2 = new LoadGameMessage(new ChessGame());
        assertEquals(load1, load2);
        assertEquals(load1.hashCode(), load2.hashCode());
        assertNotEquals(load1, err1);
    }
}

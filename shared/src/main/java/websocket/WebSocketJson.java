package websocket;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.io.IOException;
import java.io.StringReader;
import java.util.Objects;

/**
 * Strict JSON serializer and deserializer for WebSocket protocol messages.
 */
public final class WebSocketJson {
    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(String.class, new StrictStringAdapter().nullSafe())
            .registerTypeAdapter(int.class, new StrictIntegerAdapter())
            .registerTypeAdapter(Integer.class, new StrictIntegerAdapter().nullSafe())
            .registerTypeAdapterFactory(new StrictEnumTypeAdapterFactory())
            .create();

    private WebSocketJson() {
    }

    /**
     * Serializes a client command to JSON.
     */
    public static String toJson(UserGameCommand command) {
        Objects.requireNonNull(command, "Command is required.");
        return GSON.toJson(command);
    }

    /**
     * Serializes a server message to JSON.
     */
    public static String toJson(ServerMessage message) {
        Objects.requireNonNull(message, "Server message is required.");
        return GSON.toJson(message);
    }

    /**
     * Deserializes a JSON payload into the appropriate {@link UserGameCommand} subtype.
     */
    public static UserGameCommand fromCommandJson(String json) throws JsonParseException {
        JsonObject object = parseJsonObject(json);
        UserGameCommand.CommandType commandType = requireDiscriminator(
                object, "commandType", UserGameCommand.CommandType.class);
        Class<? extends UserGameCommand> targetClass = commandType == UserGameCommand.CommandType.MAKE_MOVE
                ? MakeMoveCommand.class
                : UserGameCommand.class;
        return GSON.getAdapter(targetClass).fromJsonTree(object);
    }

    /**
     * Deserializes a JSON payload into the appropriate {@link ServerMessage} subtype.
     */
    public static ServerMessage fromServerMessageJson(String json) throws JsonParseException {
        JsonObject object = parseJsonObject(json);
        ServerMessage.ServerMessageType messageType = requireDiscriminator(
                object, "serverMessageType", ServerMessage.ServerMessageType.class);
        return switch (messageType) {
            case LOAD_GAME -> parseLoadGame(object);
            case ERROR -> requireError(GSON.getAdapter(ErrorMessage.class).fromJsonTree(object));
            case NOTIFICATION -> requireNotification(GSON.getAdapter(NotificationMessage.class).fromJsonTree(object));
        };
    }

    private static LoadGameMessage parseLoadGame(JsonObject object) {
        JsonElement rawGame = object.get("game");
        if (rawGame == null || !rawGame.isJsonObject()) {
            throw new JsonParseException("LOAD_GAME message must include a game object.");
        }
        JsonObject gameObj = rawGame.getAsJsonObject();
        JsonElement rawBoard = gameObj.get("board");
        if (rawBoard == null || !rawBoard.isJsonObject() || !hasValidBoardGrid(rawBoard.getAsJsonObject())) {
            throw new JsonParseException("LOAD_GAME game must include an 8x8 board.");
        }
        LoadGameMessage message = GSON.getAdapter(LoadGameMessage.class).fromJsonTree(object);
        if (message == null || message.getGame() == null || message.getGame().getBoard() == null) {
            throw new JsonParseException("LOAD_GAME message must include a game and board.");
        }
        return message;
    }

    private static boolean hasValidBoardGrid(JsonObject boardObj) {
        JsonElement piecesElement = boardObj.get("pieces");
        if (piecesElement == null || !piecesElement.isJsonArray()) {
            return false;
        }
        var rows = piecesElement.getAsJsonArray();
        if (rows.size() != 8) {
            return false;
        }
        for (JsonElement row : rows) {
            if (!row.isJsonArray() || row.getAsJsonArray().size() != 8) {
                return false;
            }
        }
        return true;
    }

    private static ErrorMessage requireError(ErrorMessage message) {
        if (message == null || message.getErrorMessage() == null) {
            throw new JsonParseException("ERROR message must include errorMessage.");
        }
        return message;
    }

    private static NotificationMessage requireNotification(NotificationMessage message) {
        if (message == null || message.getMessage() == null) {
            throw new JsonParseException("NOTIFICATION message must include message.");
        }
        return message;
    }

    private static <E extends Enum<E>> E requireDiscriminator(
            JsonObject object, String fieldName, Class<E> enumType) {
        JsonElement raw = object.get(fieldName);
        if (raw == null || raw.isJsonNull()) {
            throw new JsonParseException("Missing " + fieldName + ".");
        }
        E value = GSON.getAdapter(enumType).fromJsonTree(raw);
        if (value == null) {
            throw new JsonParseException("Missing " + fieldName + ".");
        }
        return value;
    }

    private static JsonObject parseJsonObject(String json) {
        if (json == null || json.isBlank()) {
            throw new JsonParseException("Empty WebSocket JSON payload.");
        }
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setLenient(false);
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw new JsonParseException("Expected a JSON object.");
            }
            JsonElement element = GSON.getAdapter(JsonElement.class).read(reader);
            if (element == null || !element.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) {
                throw new JsonParseException("Expected a single JSON object.");
            }
            return element.getAsJsonObject();
        } catch (IOException | IllegalStateException | NumberFormatException exception) {
            throw new JsonParseException("Malformed WebSocket JSON payload.", exception);
        }
    }

    private static final class StrictStringAdapter extends TypeAdapter<String> {
        @Override
        public String read(JsonReader reader) throws IOException {
            if (reader.peek() != JsonToken.STRING) {
                throw new JsonParseException("Expected a JSON string.");
            }
            return reader.nextString();
        }

        @Override
        public void write(JsonWriter writer, String value) throws IOException {
            writer.value(value);
        }
    }

    private static final class StrictIntegerAdapter extends TypeAdapter<Integer> {
        @Override
        public Integer read(JsonReader reader) throws IOException {
            if (reader.peek() != JsonToken.NUMBER) {
                throw new JsonParseException("Expected a JSON integer.");
            }
            try {
                return Integer.parseInt(reader.nextString());
            } catch (NumberFormatException exception) {
                throw new JsonParseException("Expected a whole integer.", exception);
            }
        }

        @Override
        public void write(JsonWriter writer, Integer value) throws IOException {
            writer.value(value);
        }
    }

    private static final class StrictEnumTypeAdapterFactory implements TypeAdapterFactory {
        @Override
        @SuppressWarnings("unchecked")
        public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
            Class<? super T> rawType = type.getRawType();
            if (!Enum.class.isAssignableFrom(rawType) || rawType == Enum.class) {
                return null;
            }
            if (!rawType.isEnum()) {
                rawType = rawType.getSuperclass();
            }
            return (TypeAdapter<T>) createEnumAdapter((Class<? extends Enum>) rawType);
        }

        @SuppressWarnings("unchecked")
        private static <E extends Enum<E>> TypeAdapter<E> createEnumAdapter(Class<E> enumType) {
            return new StrictEnumAdapter<>(enumType);
        }
    }

    private static final class StrictEnumAdapter<E extends Enum<E>> extends TypeAdapter<E> {
        private final Class<E> enumType;

        private StrictEnumAdapter(Class<E> enumType) {
            this.enumType = enumType;
        }

        @Override
        public void write(JsonWriter writer, E value) throws IOException {
            if (value == null) {
                writer.nullValue();
            } else {
                writer.value(value.name());
            }
        }

        @Override
        public E read(JsonReader reader) throws IOException {
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull();
                return null;
            }
            if (reader.peek() != JsonToken.STRING) {
                throw new JsonParseException("Expected an enum string.");
            }
            String raw = reader.nextString();
            try {
                return Enum.valueOf(enumType, raw);
            } catch (IllegalArgumentException exception) {
                throw new JsonParseException("Unknown enum value: " + raw, exception);
            }
        }
    }
}

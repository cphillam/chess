package client;

import chess.ChessGame;
import chess.ChessGame.TeamColor;
import model.AuthData;
import ui.BoardRenderer;
import ui.LobbyRenderer;
import ui.Repl;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

public class ChessClient implements Repl.CommandHandler, ServerMessageObserver {
    public enum State {
        SIGNED_OUT,
        SIGNED_IN,
        IN_GAME,
        QUIT
    }

    private static final long INITIAL_GAME_TIMEOUT_MS = 3000L;

    private final ServerFacade facade;
    private final Object stateLock = new Object();
    private volatile State state = State.SIGNED_OUT;
    private AuthData session;
    private List<GameSummary> listedGames;
    private int activeGameID;
    private TeamColor perspective = TeamColor.WHITE;
    private boolean observing;
    private ChessGame currentGame;
    private PendingGameConnect pendingConnect;
    private Consumer<String> asyncOutput = ignored -> {
    };

    public ChessClient(ServerFacade facade) {
        this.facade = facade;
    }

    public State getState() {
        return state;
    }

    @Override
    public void setAsyncOutput(Consumer<String> asyncOutput) {
        this.asyncOutput = asyncOutput != null ? asyncOutput : ignored -> {
        };
    }

    @Override
    public List<Command.Type> availableCommands() {
        return switch (state) {
            case SIGNED_OUT -> List.of(Command.Type.HELP, Command.Type.QUIT, Command.Type.REGISTER, Command.Type.LOGIN);
            case SIGNED_IN -> List.of(Command.Type.HELP, Command.Type.QUIT, Command.Type.LOGOUT,
                    Command.Type.CREATE, Command.Type.LIST, Command.Type.PLAY, Command.Type.OBSERVE);
            case IN_GAME -> List.of(Command.Type.HELP, Command.Type.LEAVE, Command.Type.QUIT);
            case QUIT -> List.of();
        };
    }

    @Override
    public String prompt() {
        return switch (state) {
            case SIGNED_OUT -> "signed out> ";
            case SIGNED_IN -> "signed in> ";
            case IN_GAME -> "in game> ";
            case QUIT -> "";
        };
    }

    @Override
    public String execute(Command command) throws ClientException {
        if (!availableCommands().contains(command.type())) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "That command is unavailable here. Type help to see available commands.");
        }
        List<String> arguments = command.arguments();
        if (arguments.size() != command.type().fields().size() || arguments.stream().anyMatch(String::isBlank)) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST, "Usage: " + command.type().usage());
        }
        try {
            return executeCommand(command);
        } catch (ClientException exception) {
            if (exception.getKind() == ClientException.Kind.UNAUTHORIZED) {
                facade.disconnectGame();
                clearSession();
            }
            throw exception;
        }
    }

    @Override
    public void notify(ServerMessage message) {
        if (message == null) {
            return;
        }
        String toPrint = null;
        synchronized (stateLock) {
            if (pendingConnect != null) {
                pendingConnect.accept(message);
                return;
            }
            if (state != State.IN_GAME) {
                return;
            }
            if (message instanceof LoadGameMessage load) {
                currentGame = load.getGame();
                toPrint = BoardRenderer.render(currentGame.getBoard(), perspective);
            } else if (message instanceof NotificationMessage notification) {
                toPrint = sanitizeServerNotification(notification.getMessage());
            } else if (message instanceof ErrorMessage error) {
                toPrint = handleAsyncServerErrorLocked(error.getErrorMessage());
            }
        }
        if (toPrint != null && !toPrint.isBlank()) {
            asyncOutput.accept(toPrint);
        }
    }

    @Override
    public void onDisconnect(String reason) {
        boolean notifyUser = false;
        synchronized (stateLock) {
            if (pendingConnect != null) {
                pendingConnect.disconnect();
                return;
            }
            if (state == State.IN_GAME) {
                clearActiveGameLocked();
                state = State.SIGNED_IN;
                notifyUser = true;
            }
        }
        facade.disconnectGame();
        if (notifyUser) {
            asyncOutput.accept("Connection to the game was lost. Returned to the lobby.");
        }
    }

    @Override
    public void onCallbackError(Throwable error) {
        asyncOutput.accept("Unable to display the latest game update.");
    }

    private String executeCommand(Command command) throws ClientException {
        List<String> arguments = command.arguments();
        return switch (command.type()) {
            case REGISTER -> {
                session = facade.register(arguments.get(0), arguments.get(1), arguments.get(2));
                state = State.SIGNED_IN;
                yield "Registration successful. You are signed in.";
            }
            case LOGIN -> {
                session = facade.login(arguments.get(0), arguments.get(1));
                state = State.SIGNED_IN;
                yield "You are signed in.";
            }
            case LOGOUT -> logout();
            case CREATE -> createGame(arguments.getFirst());
            case LIST -> listGames();
            case PLAY -> play(arguments.get(0), arguments.get(1));
            case OBSERVE -> observe(arguments.getFirst());
            case LEAVE -> leave();
            case QUIT -> {
                exit();
                yield "";
            }
            default -> "";
        };
    }

    private String logout() throws ClientException {
        facade.logout(session.authToken());
        clearSession();
        return "You are signed out.";
    }

    private String createGame(String gameName) throws ClientException {
        facade.createGame(gameName, session.authToken());
        return "Game created. Run list to refresh the game list.";
    }

    private String listGames() throws ClientException {
        List<GameSummary> snapshot = List.copyOf(facade.listGames(session.authToken()));
        String listing = LobbyRenderer.render(snapshot);
        listedGames = snapshot;
        return listing;
    }

    GameSummary gameForNumber(int number) throws ClientException {
        if (listedGames == null) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST, "Run list before choosing a game.");
        }
        if (number < 1 || number > listedGames.size()) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "That game number is not in the latest list. Run list to refresh the game list.");
        }
        return listedGames.get(number - 1);
    }

    private String play(String gameNumber, String color) throws ClientException {
        int number = parseGameNumber(gameNumber);
        TeamColor teamColor;
        try {
            teamColor = TeamColor.valueOf(color.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST, "Choose white or black.");
        }
        GameSummary game = gameForNumber(number);
        facade.joinGame(game.gameID(), teamColor.name(), session.authToken());
        String colorName = teamColor == TeamColor.WHITE ? "White" : "Black";
        return connectAndLoadGame(game.gameID(), teamColor, false,
                "Playing game " + number + " as " + colorName + ".");
    }

    private String observe(String gameNumber) throws ClientException {
        int number = parseGameNumber(gameNumber);
        GameSummary selected = gameForNumber(number);
        boolean available = facade.listGames(session.authToken()).stream()
                .anyMatch(game -> game.gameID() == selected.gameID());
        if (!available) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "That game is no longer available. Run list to refresh the game list.");
        }
        return connectAndLoadGame(selected.gameID(), TeamColor.WHITE, true,
                "Observing game " + number + ". White's perspective.");
    }

    private String connectAndLoadGame(int gameID, TeamColor viewPerspective, boolean asObserver, String heading)
            throws ClientException {
        PendingGameConnect pending = new PendingGameConnect();
        synchronized (stateLock) {
            pendingConnect = pending;
        }
        try {
            facade.connectToGame(gameID, session.authToken(), this);
        } catch (ClientException exception) {
            clearPendingConnect();
            facade.disconnectGame();
            if (!asObserver && exception.getKind() != ClientException.Kind.UNAUTHORIZED) {
                throw new ClientException(ClientException.Kind.CONNECTION_ERROR,
                        "Joined the seat, but could not open the live game connection. Run list and try again.",
                        exception);
            }
            throw exception;
        }

        ServerMessage initial = pending.awaitInitialMessage();
        synchronized (stateLock) {
            pendingConnect = null;
            if (initial instanceof LoadGameMessage load) {
                activeGameID = gameID;
                perspective = viewPerspective;
                observing = asObserver;
                currentGame = load.getGame();
                state = State.IN_GAME;
                String view = heading + System.lineSeparator()
                        + BoardRenderer.render(currentGame.getBoard(), perspective)
                        + System.lineSeparator()
                        + "Type help to see gameplay commands, or leave to return to the lobby.";
                return pending.appendQueuedNotifications(view);
            }
        }
        facade.disconnectGame();
        if (initial instanceof ErrorMessage error) {
            throw translateConnectError(error.getErrorMessage());
        }
        throw new ClientException(ClientException.Kind.CONNECTION_ERROR,
                asObserver
                        ? "Unable to open the live game view. Please try again."
                        : "Joined the seat, but could not load the live game. Run list and try again.");
    }

    private String leave() throws ClientException {
        int gameToLeave;
        String authToken;
        synchronized (stateLock) {
            gameToLeave = activeGameID;
            authToken = session == null ? null : session.authToken();
            clearActiveGameLocked();
            state = State.SIGNED_IN;
        }
        try {
            if (authToken != null && gameToLeave > 0) {
                facade.leaveGame(gameToLeave, authToken);
            }
        } catch (ClientException exception) {
            if (exception.getKind() == ClientException.Kind.UNAUTHORIZED) {
                throw exception;
            }
        } finally {
            facade.disconnectGame();
        }
        return "Left the game and returned to the lobby.";
    }

    private int parseGameNumber(String gameNumber) throws ClientException {
        try {
            return Integer.parseInt(gameNumber.strip());
        } catch (NumberFormatException exception) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST, "Enter a whole game number from the latest list.");
        }
    }

    private void clearPendingConnect() {
        synchronized (stateLock) {
            pendingConnect = null;
        }
    }

    private ClientException translateConnectError(String rawError) {
        String lower = rawError == null ? "" : rawError.toLowerCase(Locale.ROOT);
        if (lower.contains("unauthorized")) {
            return new ClientException(ClientException.Kind.UNAUTHORIZED, "Please log in and try again.");
        }
        if (lower.contains("game not found")) {
            return new ClientException(ClientException.Kind.BAD_REQUEST,
                    "That game is no longer available. Run list to refresh the game list.");
        }
        return new ClientException(ClientException.Kind.SERVER_ERROR,
                "Unable to load that game right now. Please try again.");
    }

    private String handleAsyncServerErrorLocked(String rawError) {
        String lower = rawError == null ? "" : rawError.toLowerCase(Locale.ROOT);
        if (lower.contains("unauthorized")) {
            clearActiveGameLocked();
            session = null;
            listedGames = null;
            state = State.SIGNED_OUT;
            facade.disconnectGame();
            return "Your session expired. Please log in and try again.";
        }
        return translateGameplayError(lower);
    }

    private String translateGameplayError(String lower) {
        if (lower.contains("not your turn")) {
            return "It is not your turn.";
        }
        if (lower.contains("opponent's piece")) {
            return "You can only move your own pieces.";
        }
        if (lower.contains("no piece at start")) {
            return "There is no piece on that starting square.";
        }
        if (lower.contains("already over")) {
            return "The game is already over.";
        }
        if (lower.contains("observers cannot")) {
            return "Observers cannot perform player actions.";
        }
        if (lower.contains("not legal") || lower.contains("invalid move") || lower.contains("promotion")) {
            return "That move is not legal.";
        }
        return "The server rejected that action. Type help to see available commands.";
    }

    private String sanitizeServerNotification(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.strip();
    }

    private void clearActiveGameLocked() {
        activeGameID = 0;
        perspective = TeamColor.WHITE;
        observing = false;
        currentGame = null;
        pendingConnect = null;
    }

    private void clearSession() {
        synchronized (stateLock) {
            clearActiveGameLocked();
            session = null;
            listedGames = null;
            state = State.SIGNED_OUT;
        }
    }

    @Override
    public void exit() {
        int gameToLeave;
        String authToken;
        synchronized (stateLock) {
            gameToLeave = state == State.IN_GAME ? activeGameID : 0;
            authToken = session == null ? null : session.authToken();
        }
        if (gameToLeave > 0 && authToken != null) {
            try {
                facade.leaveGame(gameToLeave, authToken);
            } catch (ClientException ignored) {
            }
        }
        facade.disconnectGame();
        clearSession();
        state = State.QUIT;
    }

    ChessGame getCurrentGame() {
        synchronized (stateLock) {
            return currentGame;
        }
    }

    boolean isObserving() {
        synchronized (stateLock) {
            return observing;
        }
    }

    private static final class PendingGameConnect {
        private final CompletableFuture<ServerMessage> initial = new CompletableFuture<>();
        private final List<String> notifications = new ArrayList<>();

        void accept(ServerMessage message) {
            if (message instanceof LoadGameMessage || message instanceof ErrorMessage) {
                initial.complete(message);
            } else if (message instanceof NotificationMessage note && note.getMessage() != null) {
                String trimmed = note.getMessage().strip();
                if (!trimmed.isEmpty()) {
                    notifications.add(trimmed);
                }
            }
        }

        void disconnect() {
            initial.complete(null);
        }

        ServerMessage awaitInitialMessage() {
            try {
                return initial.get(INITIAL_GAME_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return null;
            } catch (ExecutionException | TimeoutException exception) {
                return null;
            }
        }

        String appendQueuedNotifications(String base) {
            if (notifications.isEmpty()) {
                return base;
            }
            return base + System.lineSeparator() + String.join(System.lineSeparator(), notifications);
        }
    }
}

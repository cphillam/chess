package client;

import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import client.GameplaySupport.PendingGameConnect;
import model.AuthData;
import ui.BoardRenderer;
import ui.LobbyRenderer;
import ui.Repl;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

public class ChessClient implements Repl.CommandHandler, ServerMessageObserver {
    public enum State {
        SIGNED_OUT,
        SIGNED_IN,
        IN_GAME,
        QUIT
    }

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
    private Repl.Prompter prompter = ignored -> null;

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
    public void setPrompter(Repl.Prompter prompter) {
        this.prompter = prompter != null ? prompter : ignored -> null;
    }

    @Override
    public List<Command.Type> availableCommands() {
        synchronized (stateLock) {
            return switch (state) {
                case SIGNED_OUT -> List.of(
                        Command.Type.HELP, Command.Type.QUIT, Command.Type.REGISTER, Command.Type.LOGIN);
                case SIGNED_IN -> List.of(
                        Command.Type.HELP, Command.Type.QUIT, Command.Type.LOGOUT,
                        Command.Type.CREATE, Command.Type.LIST, Command.Type.PLAY, Command.Type.OBSERVE);
                case IN_GAME -> observing
                        ? List.of(
                        Command.Type.HELP, Command.Type.REDRAW, Command.Type.HIGHLIGHT,
                        Command.Type.LEAVE, Command.Type.QUIT)
                        : List.of(
                        Command.Type.HELP, Command.Type.REDRAW, Command.Type.HIGHLIGHT,
                        Command.Type.MOVE, Command.Type.RESIGN, Command.Type.LEAVE, Command.Type.QUIT);
                case QUIT -> List.of();
            };
        }
    }

    @Override
    public String unavailableCommandMessage(Command.Type type) {
        synchronized (stateLock) {
            if (state == State.IN_GAME && observing) {
                if (type == Command.Type.MOVE) {
                    return "Observers cannot make moves.";
                }
                if (type == Command.Type.RESIGN) {
                    return "Observers cannot resign.";
                }
            }
        }
        return "That command is unavailable here. Type help to see available commands.";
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
            throw new ClientException(ClientException.Kind.BAD_REQUEST, unavailableCommandMessage(command.type()));
        }
        List<String> arguments = command.arguments();
        if (arguments.size() < command.type().fields().size()
                || arguments.size() > command.type().maxArguments()
                || arguments.stream().anyMatch(String::isBlank)) {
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
        boolean disconnectAfterError = false;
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
                toPrint = handleNotificationLocked(notification);
            } else if (message instanceof ErrorMessage error) {
                boolean expired = isUnauthorizedError(error.getErrorMessage());
                disconnectAfterError = expired;
                toPrint = handleErrorLocked(error.getErrorMessage(), expired);
            }
        }
        if (disconnectAfterError) {
            facade.disconnectGame();
        }
        if (toPrint != null && !toPrint.isBlank()) {
            asyncOutput.accept(toPrint);
        }
    }

    private String handleNotificationLocked(NotificationMessage notification) {
        String text = GameplaySupport.sanitizeNotification(notification.getMessage());
        if (currentGame != null && text.toLowerCase(Locale.ROOT).endsWith("resigned the game.")) {
            currentGame.setGameOver(true);
        }
        return text;
    }

    private boolean isUnauthorizedError(String raw) {
        return raw != null && raw.toLowerCase(Locale.ROOT).contains("unauthorized");
    }

    private String handleErrorLocked(String raw, boolean expired) {
        if (expired) {
            clearActiveGameLocked();
            session = null;
            listedGames = null;
            state = State.SIGNED_OUT;
            return "Your session expired. Please log in and try again.";
        }
        String lower = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        return GameplaySupport.translateGameplayError(lower);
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
            case REDRAW -> redrawBoard();
            case HIGHLIGHT -> highlightMoves(arguments.getFirst());
            case MOVE -> makeMove(arguments);
            case RESIGN -> resign();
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
            throw GameplaySupport.translateConnectError(error.getErrorMessage());
        }
        throw new ClientException(ClientException.Kind.CONNECTION_ERROR,
                asObserver
                        ? "Unable to open the live game view. Please try again."
                        : "Joined the seat, but could not load the live game. Run list and try again.");
    }

    private String redrawBoard() throws ClientException {
        BoardView current = currentBoardView();
        return BoardRenderer.render(current.game().getBoard(), current.perspective());
    }

    private String highlightMoves(String squareText) throws ClientException {
        BoardView current = currentBoardView();
        return GameplaySupport.renderHighlightedBoard(current.game(), current.perspective(), squareText);
    }

    private BoardView currentBoardView() throws ClientException {
        synchronized (stateLock) {
            if (currentGame == null) {
                throw new ClientException(ClientException.Kind.BAD_REQUEST, "No active game board is loaded.");
            }
            return new BoardView(new ChessGame(currentGame), perspective);
        }
    }

    private String makeMove(List<String> arguments) throws ClientException {
        ChessGame snapshot;
        int gameID;
        String authToken;
        synchronized (stateLock) {
            snapshot = currentGame == null ? null : new ChessGame(currentGame);
            gameID = activeGameID;
            authToken = session == null ? null : session.authToken();
        }
        ChessMove move = GameplaySupport.buildMove(arguments, snapshot, prompter);
        if (move != null) {
            facade.makeMove(gameID, move, authToken);
        }
        return "";
    }

    private String resign() throws ClientException {
        String confirmation = prompter.prompt("Are you sure you want to resign? (yes/no): ");
        if (confirmation == null) {
            return "";
        }
        String normalized = confirmation.strip().toLowerCase(Locale.ROOT);
        if (!"yes".equals(normalized) && !"y".equals(normalized)) {
            return "Resignation cancelled.";
        }
        int gameID;
        String authToken;
        synchronized (stateLock) {
            gameID = activeGameID;
            authToken = session == null ? null : session.authToken();
        }
        facade.resignGame(gameID, authToken);
        return "";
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
            throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "Enter a whole game number from the latest list.");
        }
    }

    private void clearPendingConnect() {
        synchronized (stateLock) {
            pendingConnect = null;
        }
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

    public ChessGame getCurrentGame() {
        synchronized (stateLock) {
            return currentGame;
        }
    }

    public boolean isObserving() {
        synchronized (stateLock) {
            return observing;
        }
    }

    private record BoardView(ChessGame game, TeamColor perspective) {
    }
}

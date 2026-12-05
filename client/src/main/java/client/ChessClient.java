package client;

import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import model.AuthData;
import ui.BoardRenderer;
import ui.LobbyRenderer;
import ui.Repl;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
                toPrint = sanitizeServerNotification(notification.getMessage());
                if (currentGame != null && toPrint.toLowerCase(Locale.ROOT).endsWith("resigned the game.")) {
                    currentGame.setGameOver(true);
                }
            } else if (message instanceof ErrorMessage error) {
                String raw = error.getErrorMessage();
                String lower = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
                if (lower.contains("unauthorized")) {
                    clearActiveGameLocked();
                    session = null;
                    listedGames = null;
                    state = State.SIGNED_OUT;
                    disconnectAfterError = true;
                    toPrint = "Your session expired. Please log in and try again.";
                } else {
                    toPrint = translateGameplayError(lower);
                }
            }
        }
        if (disconnectAfterError) {
            facade.disconnectGame();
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
            throw translateConnectError(error.getErrorMessage());
        }
        throw new ClientException(ClientException.Kind.CONNECTION_ERROR,
                asObserver
                        ? "Unable to open the live game view. Please try again."
                        : "Joined the seat, but could not load the live game. Run list and try again.");
    }

    private String redrawBoard() throws ClientException {
        ChessGame snapshot;
        TeamColor view;
        synchronized (stateLock) {
            if (currentGame == null) {
                throw new ClientException(ClientException.Kind.BAD_REQUEST, "No active game board is loaded.");
            }
            snapshot = new ChessGame(currentGame);
            view = perspective;
        }
        return BoardRenderer.render(snapshot.getBoard(), view);
    }

    private String highlightMoves(String squareText) throws ClientException {
        ChessPosition selected = parseSquare(squareText);
        ChessGame snapshot;
        TeamColor view;
        synchronized (stateLock) {
            if (currentGame == null) {
                throw new ClientException(ClientException.Kind.BAD_REQUEST, "No active game board is loaded.");
            }
            snapshot = new ChessGame(currentGame);
            view = perspective;
        }
        if (snapshot.getBoard().getPiece(selected) == null) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "There is no piece on " + formatSquare(selected) + ".");
        }
        Collection<ChessMove> legalMoves = snapshot.validMoves(selected);
        Set<ChessPosition> destinations = new HashSet<>();
        if (legalMoves != null) {
            for (ChessMove move : legalMoves) {
                destinations.add(move.getEndPosition());
            }
        }
        return BoardRenderer.render(snapshot.getBoard(), view, selected, destinations);
    }

    private String makeMove(List<String> arguments) throws ClientException {
        ChessPosition start = parseSquare(arguments.get(0));
        ChessPosition end = parseSquare(arguments.get(1));
        ChessGame snapshot;
        int gameID;
        String authToken;
        synchronized (stateLock) {
            snapshot = currentGame == null ? null : new ChessGame(currentGame);
            gameID = activeGameID;
            authToken = session == null ? null : session.authToken();
        }
        PieceType promotion = resolvePromotionPiece(arguments, snapshot, start, end);
        if (promotion == null && arguments.size() == 2 && requiresInteractivePromotion(snapshot, start, end)) {
            String choice = prompter.prompt("Promotion piece (queen/rook/bishop/knight): ");
            if (choice == null) {
                return "";
            }
            promotion = parsePromotionPiece(choice);
        }
        facade.makeMove(gameID, new ChessMove(start, end, promotion), authToken);
        return "";
    }

    private PieceType resolvePromotionPiece(
            List<String> arguments, ChessGame snapshot, ChessPosition start, ChessPosition end)
            throws ClientException {
        if (arguments.size() < 3) {
            return null;
        }
        PieceType promotion = parsePromotionPiece(arguments.get(2));
        ChessPiece moving = snapshot == null || snapshot.getBoard() == null
                ? null
                : snapshot.getBoard().getPiece(start);
        if ((end.getRow() != 1 && end.getRow() != 8)
                || (moving != null && moving.getPieceType() != PieceType.PAWN)) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "Only pawns reaching the back rank can promote.");
        }
        return promotion;
    }

    private boolean requiresInteractivePromotion(ChessGame snapshot, ChessPosition start, ChessPosition end) {
        if (snapshot == null || snapshot.isGameOver() || snapshot.getBoard() == null) {
            return false;
        }
        ChessPiece moving = snapshot.getBoard().getPiece(start);
        if (moving == null || moving.getPieceType() != PieceType.PAWN || moving.getTeamColor() != snapshot.getTeamTurn()) {
            return false;
        }
        Collection<ChessMove> legalMoves = snapshot.validMoves(start);
        return legalMoves != null && legalMoves.stream()
                .anyMatch(move -> end.equals(move.getEndPosition()) && move.getPromotionPiece() != null);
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

    private ChessPosition parseSquare(String text) throws ClientException {
        String trimmed = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        if (trimmed.length() == 2) {
            char file = trimmed.charAt(0);
            char rank = trimmed.charAt(1);
            if (file >= 'a' && file <= 'h' && rank >= '1' && rank <= '8') {
                return new ChessPosition(rank - '0', file - 'a' + 1);
            }
        }
        throw new ClientException(ClientException.Kind.BAD_REQUEST,
                "Enter a board square from a1 to h8 (for example, e2).");
    }

    private PieceType parsePromotionPiece(String text) throws ClientException {
        String normalized = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "queen", "q" -> PieceType.QUEEN;
            case "rook", "r" -> PieceType.ROOK;
            case "bishop", "b" -> PieceType.BISHOP;
            case "knight", "n" -> PieceType.KNIGHT;
            default -> throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "Choose queen, rook, bishop, or knight for promotion.");
        };
    }

    private String formatSquare(ChessPosition position) {
        char file = (char) ('a' + position.getColumn() - 1);
        return "" + file + position.getRow();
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

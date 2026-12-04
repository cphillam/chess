package server.websocket;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPosition;
import chess.InvalidMoveException;
import com.google.gson.JsonParseException;
import dataaccess.DataAccessException;
import io.javalin.websocket.WsCloseContext;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsConnectContext;
import io.javalin.websocket.WsContext;
import io.javalin.websocket.WsErrorContext;
import io.javalin.websocket.WsMessageContext;
import service.BadRequestException;
import service.GameService;
import service.UnauthorizedException;
import websocket.WebSocketJson;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;

import java.util.Locale;

/**
 * Handles WebSocket lifecycle events and incoming gameplay commands on {@code /ws}.
 */
public class WebSocketHandler {
    private final GameService gameService;
    private final ConnectionManager connections;

    public WebSocketHandler(GameService gameService, ConnectionManager connections) {
        this.gameService = gameService;
        this.connections = connections;
    }

    /**
     * Registers WebSocket lifecycle callbacks on the Javalin endpoint configuration.
     */
    public void configure(WsConfig config) {
        config.onConnect(this::onConnect);
        config.onMessage(this::onMessage);
        config.onClose(this::onClose);
        config.onError(this::onError);
    }

    private void onConnect(WsConnectContext context) {
        context.enableAutomaticPings();
    }

    private void onMessage(WsMessageContext context) {
        UserGameCommand command;
        try {
            command = WebSocketJson.fromCommandJson(context.message());
        } catch (JsonParseException exception) {
            sendError(context, "Error: Invalid command format.");
            return;
        }

        try {
            if (command.getCommandType() == UserGameCommand.CommandType.CONNECT) {
                handleConnect(context, command);
                return;
            }
            GameService.AuthorizedGame authorized = gameService.authorizeGame(
                    command.getAuthToken(), command.getGameID());
            handleCommand(context, command, authorized);
        } catch (UnauthorizedException exception) {
            sendError(context, "Error: Unauthorized.");
        } catch (BadRequestException exception) {
            sendError(context, "Error: Game not found.");
        } catch (DataAccessException exception) {
            sendError(context, "Error: Unable to process request right now.");
        }
    }

    private void onClose(WsCloseContext context) {
        connections.remove(context.sessionId());
    }

    private void onError(WsErrorContext context) {
        if (context.session == null || !context.session.isOpen()) {
            connections.remove(context.sessionId());
        }
    }

    private void handleConnect(WsMessageContext context, UserGameCommand command)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        GameService.ConnectedGame connected = gameService.connectGame(
                command.getAuthToken(), command.getGameID());
        String username = connected.auth().username();
        String notification = switch (connected.role()) {
            case WHITE -> username + " joined the game as White.";
            case BLACK -> username + " joined the game as Black.";
            case BOTH -> username + " joined the game as White and Black.";
            case OBSERVER -> username + " joined the game as an observer.";
        };
        connections.connectSession(
                connected.game().gameID(),
                username,
                new JavalinClientConnection(context),
                new LoadGameMessage(connected.gameSnapshot()),
                new NotificationMessage(notification));
    }

    private void handleCommand(
            WsMessageContext context, UserGameCommand command, GameService.AuthorizedGame authorized)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        if (!verifyConnectedParticipant(context, authorized)) {
            return;
        }
        switch (command.getCommandType()) {
            case CONNECT -> handleConnect(context, command);
            case MAKE_MOVE -> handleMakeMove(context, (MakeMoveCommand) command);
            case LEAVE -> handleLeave(context, command);
            case RESIGN -> handleResign(context, command);
        }
    }

    private void handleLeave(WsMessageContext context, UserGameCommand command)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        GameService.LeaveResult result = gameService.leaveGame(command.getAuthToken(), command.getGameID());
        connections.leaveSession(
                result.gameID(),
                context.sessionId(),
                new NotificationMessage(result.username() + " left the game."));
    }

    private void handleResign(WsMessageContext context, UserGameCommand command)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        GameService.ResignResult result;
        try {
            result = gameService.resignGame(command.getAuthToken(), command.getGameID());
        } catch (InvalidMoveException exception) {
            sendError(context, "Error: " + exception.getMessage());
            return;
        }
        connections.broadcastToAll(
                result.gameID(),
                new NotificationMessage(result.username() + " resigned the game."));
    }

    private void handleMakeMove(WsMessageContext context, MakeMoveCommand command)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        GameService.MoveResult moveResult;
        try {
            moveResult = gameService.makeMove(
                    command.getAuthToken(), command.getGameID(), command.getMove());
        } catch (InvalidMoveException exception) {
            sendError(context, "Error: " + exception.getMessage());
            return;
        }

        LoadGameMessage loadGame = new LoadGameMessage(moveResult.gameSnapshot());
        NotificationMessage moveNote = new NotificationMessage(formatMoveNotification(moveResult));
        NotificationMessage statusNote = formatStatusNotification(moveResult);
        if (statusNote != null) {
            connections.broadcastMoveOutcome(
                    moveResult.game().gameID(), context.sessionId(), loadGame, moveNote, statusNote);
        } else {
            connections.broadcastMoveOutcome(
                    moveResult.game().gameID(), context.sessionId(), loadGame, moveNote);
        }
    }

    private NotificationMessage formatStatusNotification(GameService.MoveResult result) {
        String colorLabel = result.defendingColor() == ChessGame.TeamColor.WHITE ? "White" : "Black";
        String target = result.defendingUsername() != null
                ? result.defendingUsername() + " (" + colorLabel + ")"
                : colorLabel;
        return switch (result.status()) {
            case CHECK -> new NotificationMessage(target + " is in check.");
            case CHECKMATE -> new NotificationMessage(
                    target + " is in checkmate. " + result.moverUsername() + " wins!");
            case STALEMATE -> new NotificationMessage(
                    target + " is in stalemate. The game is a draw.");
            case NONE -> null;
        };
    }

    private boolean verifyConnectedParticipant(WsContext context, GameService.AuthorizedGame authorized) {
        int gameID = authorized.game().gameID();
        String username = authorized.auth().username();
        if (!connections.isConnected(gameID, context.sessionId())
                || !username.equals(connections.connectedUsername(gameID, context.sessionId()))) {
            sendError(context, "Error: Connect to the game before sending gameplay commands.");
            return false;
        }
        return true;
    }

    private String formatMoveNotification(GameService.MoveResult result) {
        ChessMove move = result.move();
        String pieceName = result.movedPiece().getPieceType().name().toLowerCase(Locale.ROOT);
        String base = "%s moved %s from %s to %s".formatted(
                result.moverUsername(),
                pieceName,
                formatSquare(move.getStartPosition()),
                formatSquare(move.getEndPosition()));
        if (move.getPromotionPiece() != null) {
            String promoted = move.getPromotionPiece().name().toLowerCase(Locale.ROOT);
            return base + " (promoted to " + promoted + ").";
        }
        return base + ".";
    }

    private String formatSquare(ChessPosition position) {
        char file = (char) ('a' + position.getColumn() - 1);
        return "" + file + position.getRow();
    }

    private void sendError(WsContext context, String errorMessage) {
        connections.sendToConnection(new JavalinClientConnection(context), new ErrorMessage(errorMessage));
    }
}

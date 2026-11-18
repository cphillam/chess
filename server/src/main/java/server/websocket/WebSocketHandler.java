package server.websocket;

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
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;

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

    private void handleCommand(
            WsMessageContext context, UserGameCommand command, GameService.AuthorizedGame authorized) {
        // Milestones 4, 6, 7, and 8 implement CONNECT, MAKE_MOVE, LEAVE, and RESIGN handlers.
        sendError(context, "Error: " + command.getCommandType() + " is not implemented yet.");
    }

    private void sendError(WsContext context, String errorMessage) {
        connections.sendToConnection(new JavalinClientConnection(context), new ErrorMessage(errorMessage));
    }
}

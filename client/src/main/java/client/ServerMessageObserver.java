package client;

import websocket.messages.ServerMessage;

/**
 * Observer notified asynchronously when WebSocket events arrive from the server.
 */
@FunctionalInterface
public interface ServerMessageObserver {
    void notify(ServerMessage message);

    default void onDisconnect(String reason) {
    }

    default void onCallbackError(Throwable error) {
    }
}

package server.websocket;

import io.javalin.websocket.WsContext;

import java.io.IOException;

final class JavalinClientConnection implements ClientConnection {
    private final WsContext context;

    JavalinClientConnection(WsContext context) {
        this.context = context;
    }

    @Override
    public String id() {
        return context.sessionId();
    }

    @Override
    public boolean isOpen() {
        return context.session != null && context.session.isOpen();
    }

    @Override
    public void sendText(String payload) throws IOException {
        if (!isOpen()) {
            throw new IOException("WebSocket session is closed.");
        }
        try {
            context.send(payload);
        } catch (RuntimeException exception) {
            throw new IOException("Failed to deliver WebSocket payload.", exception);
        }
    }
}

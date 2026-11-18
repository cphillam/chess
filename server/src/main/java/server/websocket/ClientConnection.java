package server.websocket;

import java.io.IOException;

/**
 * Abstraction for an outbound client WebSocket connection.
 */
public interface ClientConnection {
    String id();

    boolean isOpen();

    void sendText(String payload) throws IOException;
}

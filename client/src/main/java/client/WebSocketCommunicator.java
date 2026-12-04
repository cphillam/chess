package client;

import jakarta.websocket.ClientEndpointConfig;
import jakarta.websocket.CloseReason;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.MessageHandler;
import jakarta.websocket.PongMessage;
import jakarta.websocket.Session;
import websocket.WebSocketJson;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.ServerMessage;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Client-side Jakarta WebSocket transport handling connection lifecycle and message dispatch.
 */
public class WebSocketCommunicator extends Endpoint implements AutoCloseable {
    private static final long ROUND_TRIP_TIMEOUT_MS = 1000L;

    private final ServerMessageObserver observer;
    private final Object sendLock = new Object();
    private final AtomicBoolean closedByClient = new AtomicBoolean(false);
    private final AtomicBoolean disconnectNotified = new AtomicBoolean(false);
    private final AtomicReference<CompletableFuture<Void>> pendingPong = new AtomicReference<>();
    private volatile Session session;

    public WebSocketCommunicator(URI serverURI, ServerMessageObserver observer) throws ClientException {
        Objects.requireNonNull(serverURI, "Server URI is required.");
        this.observer = Objects.requireNonNull(observer, "Message observer is required.");
        URI wsURI = toWebSocketURI(serverURI);
        try {
            ContainerProvider.getWebSocketContainer().connectToServer(
                    this, ClientEndpointConfig.Builder.create().build(), wsURI);
        } catch (DeploymentException | IOException | RuntimeException exception) {
            throw new ClientException(ClientException.Kind.CONNECTION_ERROR,
                    "Unable to connect to the live game server. Please try again.", exception);
        }
    }

    static URI toWebSocketURI(URI httpURI) {
        String wsScheme = "https".equalsIgnoreCase(httpURI.getScheme()) ? "wss" : "ws";
        try {
            return new URI(wsScheme, null, httpURI.getHost(), httpURI.getPort(), "/ws", null, null);
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("Invalid server URI for WebSocket connection.", exception);
        }
    }

    @Override
    public void onOpen(Session openedSession, EndpointConfig config) {
        this.session = openedSession;
        openedSession.addMessageHandler(new MessageHandler.Whole<String>() {
            @Override
            public void onMessage(String payload) {
                handleIncomingPayload(payload);
            }
        });
        openedSession.addMessageHandler(new MessageHandler.Whole<PongMessage>() {
            @Override
            public void onMessage(PongMessage pongMessage) {
                completePendingPong();
            }
        });
    }

    @Override
    public void onClose(Session closedSession, CloseReason closeReason) {
        completePendingPong();
        notifyUnexpectedDisconnect();
    }

    @Override
    public void onError(Session erroredSession, Throwable throwable) {
        if (erroredSession == null || !erroredSession.isOpen()) {
            completePendingPong();
            notifyUnexpectedDisconnect();
        }
    }

    public boolean isOpen() {
        Session current = session;
        return current != null && current.isOpen();
    }

    public void sendCommand(UserGameCommand command) throws ClientException {
        Objects.requireNonNull(command, "Command is required.");
        String json = WebSocketJson.toJson(command);
        synchronized (sendLock) {
            Session current = session;
            if (current == null || !current.isOpen()) {
                throw new ClientException(ClientException.Kind.CONNECTION_ERROR,
                        "The game connection is closed. Return to the lobby and rejoin.");
            }
            try {
                current.getBasicRemote().sendText(json);
            } catch (IOException | RuntimeException exception) {
                throw new ClientException(ClientException.Kind.CONNECTION_ERROR,
                        "Unable to send game action to the server. Please try again.", exception);
            }
        }
    }

    void awaitServerRoundTrip() {
        CompletableFuture<Void> pong = new CompletableFuture<>();
        synchronized (sendLock) {
            Session current = session;
            if (current == null || !current.isOpen()) {
                return;
            }
            pendingPong.set(pong);
            try {
                current.getBasicRemote().sendPing(ByteBuffer.wrap(new byte[]{1}));
            } catch (IOException | RuntimeException exception) {
                pendingPong.compareAndSet(pong, null);
                return;
            }
        }
        try {
            pong.get(ROUND_TRIP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException ignored) {
        }
    }

    private void completePendingPong() {
        CompletableFuture<Void> waiter = pendingPong.getAndSet(null);
        if (waiter != null) {
            waiter.complete(null);
        }
    }

    @Override
    public void close() {
        closedByClient.set(true);
        Session current = session;
        if (current != null && current.isOpen()) {
            try {
                current.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void handleIncomingPayload(String payload) {
        ServerMessage parsed;
        try {
            parsed = WebSocketJson.fromServerMessageJson(payload);
        } catch (Throwable parseFailure) {
            deliverSafely(new ErrorMessage("Error: Invalid server update."));
            return;
        }
        deliverSafely(parsed);
    }

    private void deliverSafely(ServerMessage message) {
        try {
            observer.notify(message);
        } catch (Throwable callbackFailure) {
            try {
                observer.onCallbackError(callbackFailure);
            } catch (Throwable ignored) {
            }
        }
    }

    private void notifyUnexpectedDisconnect() {
        if (!closedByClient.get() && disconnectNotified.compareAndSet(false, true)) {
            try {
                observer.onDisconnect("Connection to the game was lost. Returned to the lobby.");
            } catch (Throwable callbackFailure) {
                try {
                    observer.onCallbackError(callbackFailure);
                } catch (Throwable ignored) {
                }
            }
        }
    }
}

package client;

import jakarta.websocket.CloseReason;
import jakarta.websocket.MessageHandler;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import server.Server;
import websocket.commands.UserGameCommand;
import websocket.commands.UserGameCommand.CommandType;
import websocket.messages.ErrorMessage;
import websocket.messages.NotificationMessage;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

public class WebSocketCommunicatorTests extends ServerFacadeTestSupport {
    @ParameterizedTest
    @CsvSource({
            "http://localhost:8080, ws://localhost:8080/ws",
            "https://chess.example.com:8443/, wss://chess.example.com:8443/ws",
            "HTTP://localhost/, ws://localhost/ws",
            "HTTPS://chess.example.com, wss://chess.example.com/ws"
    })
    public void toWebSocketURIConvertsHttpSchemesAndPreservesHostAndPort(String input, String expected) {
        assertEquals(URI.create(expected), WebSocketCommunicator.toWebSocketURI(URI.create(input)));
    }

    @Test
    public void constructorValidatesRequiredArgumentsAndReportsOfflineServer() throws Exception {
        RecordingServerObserver observer = new RecordingServerObserver();
        assertThrows(NullPointerException.class, () -> new WebSocketCommunicator(null, observer));
        assertThrows(NullPointerException.class, () -> new WebSocketCommunicator(serverURL, null));

        URI offlineURI;
        try (ServerSocket socket = new ServerSocket(0)) {
            offlineURI = URI.create("http://localhost:" + socket.getLocalPort());
        }
        ClientException error = assertThrows(ClientException.class,
                () -> new WebSocketCommunicator(offlineURI, observer));
        assertEquals(ClientException.Kind.CONNECTION_ERROR, error.getKind());
    }

    @Test
    public void malformedServerMessagesDeliverSafeErrorAndObserverExceptionsAreIsolated() throws Exception {
        RecordingServerObserver observer = new RecordingServerObserver(message -> {
            if (message instanceof NotificationMessage) {
                throw new IllegalStateException("observer failure");
            }
        });
        try (WebSocketCommunicator communicator = new WebSocketCommunicator(serverURL, observer)) {
            assertTrue(communicator.isOpen());
            communicator.close();
            assertFalse(communicator.isOpen());

            StubSession stub = new StubSession(true, false);
            communicator.onOpen(stub.proxy(), null);

            stub.deliverText("not-valid-json");
            ErrorMessage malformed = observer.awaitMessage(ErrorMessage.class);
            assertEquals("Error: Invalid server update.", malformed.getErrorMessage());

            stub.deliverText("{\"serverMessageType\":\"NOTIFICATION\",\"message\":\"hello\"}");
            Throwable callbackFailure = observer.awaitCallbackError();
            assertEquals("observer failure", callbackFailure.getMessage());
        }
    }

    @Test
    public void sendCommandHandlesClosedSessionsAndTransportFailuresCleanly() throws Exception {
        RecordingServerObserver observer = new RecordingServerObserver();
        WebSocketCommunicator communicator = new WebSocketCommunicator(serverURL, observer);
        communicator.close();

        UserGameCommand command = new UserGameCommand(CommandType.LEAVE, "token", 1);
        assertThrows(NullPointerException.class, () -> communicator.sendCommand(null));
        assertEquals(ClientException.Kind.CONNECTION_ERROR,
                assertThrows(ClientException.class, () -> communicator.sendCommand(command)).getKind());

        StubSession failingRemote = new StubSession(true, true);
        communicator.onOpen(failingRemote.proxy(), null);
        ClientException ioFailure = assertThrows(ClientException.class, () -> communicator.sendCommand(command));
        assertEquals(ClientException.Kind.CONNECTION_ERROR, ioFailure.getKind());
        assertInstanceOf(IOException.class, ioFailure.getCause());
    }

    @Test
    public void serverInitiatedCloseNotifiesDisconnectOnceWhileOpenErrorDoesNot() throws Exception {
        Server tempServer = new Server();
        int port = tempServer.run(0);
        RecordingServerObserver observer = new RecordingServerObserver();
        WebSocketCommunicator communicator = new WebSocketCommunicator(URI.create("http://localhost:" + port), observer);
        try {
            StubSession openSession = new StubSession(true, false);
            communicator.onError(openSession.proxy(), new RuntimeException("transient"));
            assertNull(observer.pollDisconnect(100));

            tempServer.stop();
            String reason = observer.awaitDisconnect();
            assertTrue(reason.contains("Connection to the game was lost"));

            communicator.onClose(null, new CloseReason(CloseReason.CloseCodes.GOING_AWAY, "duplicate"));
            communicator.onError(null, new RuntimeException("after close"));
            assertNull(observer.pollDisconnect(100));
        } finally {
            communicator.close();
            tempServer.stop();
        }
    }

    private static final class StubSession {
        private final AtomicBoolean open;
        private final boolean failSend;
        private final List<MessageHandler> handlers = new ArrayList<>();

        StubSession(boolean initiallyOpen, boolean failSend) {
            this.open = new AtomicBoolean(initiallyOpen);
            this.failSend = failSend;
        }

        Session proxy() {
            RemoteEndpoint.Basic remote = (RemoteEndpoint.Basic) Proxy.newProxyInstance(
                    RemoteEndpoint.Basic.class.getClassLoader(),
                    new Class<?>[]{RemoteEndpoint.Basic.class},
                    (obj, method, args) -> {
                        if ("sendText".equals(method.getName()) && failSend) {
                            throw new IOException("simulated broken pipe");
                        }
                        return null;
                    });
            return (Session) Proxy.newProxyInstance(
                    Session.class.getClassLoader(),
                    new Class<?>[]{Session.class},
                    (obj, method, args) -> switch (method.getName()) {
                        case "isOpen" -> open.get();
                        case "close" -> {
                            open.set(false);
                            yield null;
                        }
                        case "addMessageHandler" -> {
                            handlers.add((MessageHandler) args[0]);
                            yield null;
                        }
                        case "getBasicRemote" -> remote;
                        default -> null;
                    });
        }

        @SuppressWarnings("unchecked")
        void deliverText(String text) {
            ((MessageHandler.Whole<String>) handlers.getFirst()).onMessage(text);
        }
    }
}

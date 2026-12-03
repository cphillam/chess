package server.websocket;

import jakarta.websocket.ClientEndpointConfig;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import websocket.WebSocketJson;
import websocket.commands.UserGameCommand;
import websocket.commands.UserGameCommand.CommandType;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.net.URI;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotNull;

final class TestWsClient extends Endpoint {
    private final BlockingQueue<ServerMessage> messages = new LinkedBlockingQueue<>();
    private Session session;

    static TestWsClient connect(URI uri, List<TestWsClient> registry) throws Exception {
        TestWsClient client = new TestWsClient();
        ContainerProvider.getWebSocketContainer().connectToServer(client, ClientEndpointConfig.Builder.create().build(), uri);
        registry.add(client);
        return client;
    }

    static TestWsClient joinSession(
            URI uri, List<TestWsClient> registry, String token, int gameID, TestWsClient... alreadyConnected)
            throws Exception {
        TestWsClient client = connect(uri, registry);
        client.sendCommand(new UserGameCommand(CommandType.CONNECT, token, gameID));
        client.awaitMessage(LoadGameMessage.class);
        for (TestWsClient other : alreadyConnected) {
            other.awaitMessage(NotificationMessage.class);
        }
        return client;
    }

    static void closeAll(List<TestWsClient> registry) throws Exception {
        for (TestWsClient client : registry) {
            client.close();
        }
        registry.clear();
    }

    @Override
    public void onOpen(Session session, EndpointConfig config) {
        this.session = session;
        session.addMessageHandler(String.class, text -> messages.offer(WebSocketJson.fromServerMessageJson(text)));
    }

    void sendCommand(UserGameCommand command) throws Exception {
        sendRaw(WebSocketJson.toJson(command));
    }

    void sendRaw(String raw) throws Exception {
        session.getBasicRemote().sendText(raw);
    }

    <T extends ServerMessage> T awaitMessage(Class<T> type) throws InterruptedException {
        ServerMessage message = messages.poll(3, TimeUnit.SECONDS);
        assertNotNull(message, "Expected " + type.getSimpleName() + " within timeout");
        return type.cast(message);
    }

    ServerMessage awaitAnyMessage() throws InterruptedException {
        ServerMessage message = messages.poll(3, TimeUnit.SECONDS);
        assertNotNull(message, "Expected WebSocket response within timeout");
        return message;
    }

    ServerMessage pollUnexpected() throws InterruptedException {
        return messages.poll(150, TimeUnit.MILLISECONDS);
    }

    void close() throws Exception {
        if (session != null && session.isOpen()) {
            session.close();
        }
    }
}

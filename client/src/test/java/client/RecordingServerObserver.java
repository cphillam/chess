package client;

import websocket.messages.ServerMessage;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class RecordingServerObserver implements ServerMessageObserver {
    private static final long DEFAULT_TIMEOUT_MS = 3000L;

    private final BlockingQueue<ServerMessage> messages = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> disconnects = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> callbackErrors = new LinkedBlockingQueue<>();
    private final Consumer<ServerMessage> beforeRecord;

    RecordingServerObserver() {
        this(ignored -> {
        });
    }

    RecordingServerObserver(Consumer<ServerMessage> beforeRecord) {
        this.beforeRecord = beforeRecord;
    }

    @Override
    public void notify(ServerMessage message) {
        beforeRecord.accept(message);
        messages.add(message);
    }

    @Override
    public void onDisconnect(String reason) {
        disconnects.add(reason == null ? "" : reason);
    }

    @Override
    public void onCallbackError(Throwable error) {
        callbackErrors.add(error);
    }

    <T extends ServerMessage> T awaitMessage(Class<T> expectedType) throws InterruptedException {
        ServerMessage next = messages.poll(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        assertNotNull(next, "Timed out waiting for " + expectedType.getSimpleName());
        return assertInstanceOf(expectedType, next);
    }

    String awaitDisconnect() throws InterruptedException {
        String reason = disconnects.poll(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        assertNotNull(reason, "Timed out waiting for disconnect notification");
        return reason;
    }

    Throwable awaitCallbackError() throws InterruptedException {
        Throwable error = callbackErrors.poll(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        assertNotNull(error, "Timed out waiting for callback error");
        return error;
    }

    String pollDisconnect(long timeoutMillis) throws InterruptedException {
        return disconnects.poll(timeoutMillis, TimeUnit.MILLISECONDS);
    }
}

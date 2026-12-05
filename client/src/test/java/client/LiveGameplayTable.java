package client;

import chess.ChessGame.TeamColor;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class LiveGameplayTable implements AutoCloseable {
    final String baseURL;
    final ChessClient white;
    final ChessClient black;
    final ChessClient observer;
    final List<String> whiteAsync;
    final List<String> blackAsync;
    final List<String> observerAsync;
    final String whiteJoinOutput;
    final String blackJoinOutput;
    final String observerJoinOutput;

    private LiveGameplayTable(
            String baseURL,
            ChessClient white,
            ChessClient black,
            ChessClient observer,
            List<String> whiteAsync,
            List<String> blackAsync,
            List<String> observerAsync,
            String whiteJoinOutput,
            String blackJoinOutput,
            String observerJoinOutput) {
        this.baseURL = baseURL;
        this.white = white;
        this.black = black;
        this.observer = observer;
        this.whiteAsync = whiteAsync;
        this.blackAsync = blackAsync;
        this.observerAsync = observerAsync;
        this.whiteJoinOutput = whiteJoinOutput;
        this.blackJoinOutput = blackJoinOutput;
        this.observerJoinOutput = observerJoinOutput;
    }

    static LiveGameplayTable open(String baseURL, String gameName) throws Exception {
        ChessClient white = new ChessClient(new ServerFacade(baseURL));
        ChessClient black = new ChessClient(new ServerFacade(baseURL));
        ChessClient observer = new ChessClient(new ServerFacade(baseURL));
        List<String> whiteAsync = new CopyOnWriteArrayList<>();
        List<String> blackAsync = new CopyOnWriteArrayList<>();
        List<String> observerAsync = new CopyOnWriteArrayList<>();
        white.setAsyncOutput(whiteAsync::add);
        black.setAsyncOutput(blackAsync::add);
        observer.setAsyncOutput(observerAsync::add);

        white.execute(new Command(Command.Type.REGISTER, List.of("alice", "secret", "alice@example.com")));
        white.execute(new Command(Command.Type.CREATE, List.of(gameName)));
        white.execute(new Command(Command.Type.LIST, List.of()));
        String whiteJoined = white.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        black.execute(new Command(Command.Type.REGISTER, List.of("bob", "secret", "bob@example.com")));
        black.execute(new Command(Command.Type.LIST, List.of()));
        String blackJoined = black.execute(new Command(Command.Type.PLAY, List.of("1", "black")));

        observer.execute(new Command(Command.Type.REGISTER, List.of("cara", "secret", "cara@example.com")));
        observer.execute(new Command(Command.Type.LIST, List.of()));
        String obsJoined = observer.execute(new Command(Command.Type.OBSERVE, List.of("1")));
        awaitUntil(() -> String.join("\n", whiteAsync).contains("cara joined the game as an observer."));

        return new LiveGameplayTable(
                baseURL, white, black, observer,
                whiteAsync, blackAsync, observerAsync,
                whiteJoined, blackJoined, obsJoined);
    }

    void playWhite(String from, String to) throws Exception {
        int notesBefore = observerAsync.size();
        white.execute(new Command(Command.Type.MOVE, List.of(from, to)));
        awaitUntil(() -> black.getCurrentGame().getTeamTurn() == TeamColor.BLACK
                && observer.getCurrentGame().getTeamTurn() == TeamColor.BLACK
                && observerAsync.size() >= notesBefore + 2);
    }

    void playBlack(String from, String to) throws Exception {
        int notesBefore = observerAsync.size();
        black.execute(new Command(Command.Type.MOVE, List.of(from, to)));
        awaitUntil(() -> white.getCurrentGame().getTeamTurn() == TeamColor.WHITE
                && observer.getCurrentGame().getTeamTurn() == TeamColor.WHITE
                && observerAsync.size() >= notesBefore + 2);
    }

    static void awaitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20L);
        }
        assertTrue(condition.getAsBoolean(), "Timed out waiting for live WebSocket update");
    }

    static String stripAnsi(String text) {
        return text.replaceAll("\u001b\\[[0-9;]*m", "");
    }

    @Override
    public void close() {
        white.exit();
        black.exit();
        observer.exit();
    }
}

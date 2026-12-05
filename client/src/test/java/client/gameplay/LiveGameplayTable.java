package client.gameplay;

import chess.ChessGame.TeamColor;
import client.ChessClient;
import client.Command;
import client.ServerFacade;
import client.ServerFacadeTestSupport;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

final class LiveGameplayTable implements AutoCloseable {
    final ChessClient white;
    final ChessClient black;
    final ChessClient observer;
    final List<String> whiteAsync = new CopyOnWriteArrayList<>();
    final List<String> blackAsync = new CopyOnWriteArrayList<>();
    final List<String> observerAsync = new CopyOnWriteArrayList<>();
    String whiteJoinOutput;
    String blackJoinOutput;
    String observerJoinOutput;

    private LiveGameplayTable(ChessClient white, ChessClient black, ChessClient observer) {
        this.white = white;
        this.black = black;
        this.observer = observer;
        white.setAsyncOutput(whiteAsync::add);
        black.setAsyncOutput(blackAsync::add);
        observer.setAsyncOutput(observerAsync::add);
    }

    static LiveGameplayTable open(String baseURL, String gameName) throws Exception {
        LiveGameplayTable table = new LiveGameplayTable(
                new ChessClient(new ServerFacade(baseURL)),
                new ChessClient(new ServerFacade(baseURL)),
                new ChessClient(new ServerFacade(baseURL)));

        table.white.execute(new Command(Command.Type.REGISTER, List.of("alice", "secret", "alice@example.com")));
        table.white.execute(new Command(Command.Type.CREATE, List.of(gameName)));
        table.white.execute(new Command(Command.Type.LIST, List.of()));
        table.whiteJoinOutput = table.white.execute(new Command(Command.Type.PLAY, List.of("1", "white")));

        table.black.execute(new Command(Command.Type.REGISTER, List.of("bob", "secret", "bob@example.com")));
        table.black.execute(new Command(Command.Type.LIST, List.of()));
        table.blackJoinOutput = table.black.execute(new Command(Command.Type.PLAY, List.of("1", "black")));

        table.observer.execute(new Command(Command.Type.REGISTER, List.of("cara", "secret", "cara@example.com")));
        table.observer.execute(new Command(Command.Type.LIST, List.of()));
        table.observerJoinOutput = table.observer.execute(new Command(Command.Type.OBSERVE, List.of("1")));
        ServerFacadeTestSupport.awaitCondition(
                () -> String.join("\n", table.whiteAsync).contains("cara joined the game as an observer."));
        return table;
    }

    void playWhite(String from, String to) throws Exception {
        int notesBefore = observerAsync.size();
        white.execute(new Command(Command.Type.MOVE, List.of(from, to)));
        ServerFacadeTestSupport.awaitCondition(() -> black.getCurrentGame().getTeamTurn() == TeamColor.BLACK
                && observer.getCurrentGame().getTeamTurn() == TeamColor.BLACK
                && observerAsync.size() >= notesBefore + 2);
    }

    void playBlack(String from, String to) throws Exception {
        int notesBefore = observerAsync.size();
        black.execute(new Command(Command.Type.MOVE, List.of(from, to)));
        ServerFacadeTestSupport.awaitCondition(() -> white.getCurrentGame().getTeamTurn() == TeamColor.WHITE
                && observer.getCurrentGame().getTeamTurn() == TeamColor.WHITE
                && observerAsync.size() >= notesBefore + 2);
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

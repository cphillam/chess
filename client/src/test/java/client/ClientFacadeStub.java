package client;

import chess.ChessGame;
import chess.ChessMove;
import chess.InvalidMoveException;
import model.AuthData;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.ArrayList;
import java.util.List;

class ClientFacadeStub extends ServerFacade {
    final List<Command> authRequests = new ArrayList<>();
    final List<String> logoutTokens = new ArrayList<>();
    final List<GameCreation> createdGames = new ArrayList<>();
    final List<String> listTokens = new ArrayList<>();
    final List<GameJoin> joinedGames = new ArrayList<>();
    final List<GameConnect> connectedGames = new ArrayList<>();
    final List<GameLeave> leftGames = new ArrayList<>();
    final List<GameMove> sentMoves = new ArrayList<>();
    final List<GameResign> resignedGames = new ArrayList<>();
    int disconnectCalls;
    ClientException nextFailure;
    ClientException nextWebSocketFailure;
    List<GameSummary> games = List.of();
    int createdGameID = 9001;
    ChessGame gameToLoad = new ChessGame();
    ServerMessage initialServerMessage;
    ServerMessageObserver activeObserver;

    ClientFacadeStub() {
        super(8080);
    }

    @Override
    public AuthData register(String username, String password, String email) throws ClientException {
        return authenticate(new Command(Command.Type.REGISTER, List.of(username, password, email)));
    }

    @Override
    public AuthData login(String username, String password) throws ClientException {
        return authenticate(new Command(Command.Type.LOGIN, List.of(username, password)));
    }

    private AuthData authenticate(Command command) throws ClientException {
        authRequests.add(command);
        failIfRequested();
        return new AuthData("private-" + command.type() + "-token", command.arguments().getFirst());
    }

    @Override
    public void logout(String authToken) throws ClientException {
        logoutTokens.add(authToken);
        failIfRequested();
    }

    @Override
    public int createGame(String gameName, String authToken) throws ClientException {
        createdGames.add(new GameCreation(gameName, authToken));
        failIfRequested();
        return createdGameID;
    }

    @Override
    public List<GameSummary> listGames(String authToken) throws ClientException {
        listTokens.add(authToken);
        failIfRequested();
        return games;
    }

    @Override
    public void joinGame(int gameID, String teamColor, String authToken) throws ClientException {
        joinedGames.add(new GameJoin(gameID, teamColor, authToken));
        failIfRequested();
    }

    @Override
    public void connectToGame(int gameID, String authToken, ServerMessageObserver observer) throws ClientException {
        connectedGames.add(new GameConnect(gameID, authToken));
        failWebSocketIfRequested();
        activeObserver = observer;
        ServerMessage message = initialServerMessage != null
                ? initialServerMessage
                : new LoadGameMessage(new ChessGame(gameToLoad));
        observer.notify(message);
    }

    @Override
    public void makeMove(int gameID, ChessMove move, String authToken) throws ClientException {
        sentMoves.add(new GameMove(gameID, move, authToken));
        failWebSocketIfRequested();
        if (activeObserver != null) {
            if (gameToLoad.isGameOver()) {
                activeObserver.notify(new ErrorMessage("Error: The game is already over"));
                return;
            }
            try {
                ChessGame updated = new ChessGame(gameToLoad);
                updated.makeMove(move);
                gameToLoad = updated;
                activeObserver.notify(new LoadGameMessage(new ChessGame(gameToLoad)));
            } catch (InvalidMoveException exception) {
                activeObserver.notify(new ErrorMessage("Error: Invalid move - " + exception.getMessage()));
            }
        }
    }

    @Override
    public void leaveGame(int gameID, String authToken) throws ClientException {
        leftGames.add(new GameLeave(gameID, authToken));
        failWebSocketIfRequested();
    }

    @Override
    public void resignGame(int gameID, String authToken) throws ClientException {
        resignedGames.add(new GameResign(gameID, authToken));
        failWebSocketIfRequested();
        if (activeObserver != null) {
            if (gameToLoad.isGameOver()) {
                activeObserver.notify(new ErrorMessage("Error: Cannot resign because the game is already over"));
            } else {
                gameToLoad.setGameOver(true);
                activeObserver.notify(new NotificationMessage("Player resigned the game."));
            }
        }
    }

    @Override
    public void disconnectGame() {
        disconnectCalls++;
    }

    private void failIfRequested() throws ClientException {
        if (nextFailure != null) {
            ClientException failure = nextFailure;
            nextFailure = null;
            throw failure;
        }
    }

    private void failWebSocketIfRequested() throws ClientException {
        if (nextWebSocketFailure != null) {
            ClientException failure = nextWebSocketFailure;
            nextWebSocketFailure = null;
            throw failure;
        }
    }

    record GameCreation(String gameName, String authToken) {
    }

    record GameJoin(int gameID, String teamColor, String authToken) {
    }

    record GameConnect(int gameID, String authToken) {
    }

    record GameLeave(int gameID, String authToken) {
    }

    record GameMove(int gameID, ChessMove move, String authToken) {
    }

    record GameResign(int gameID, String authToken) {
    }
}

package service;

import chess.ChessGame;
import dataaccess.AuthDAO;
import dataaccess.DataAccessException;
import dataaccess.GameDAO;
import model.AuthData;
import model.GameData;

public class GameService {
    private final GameDAO gameDAO;
    private final AuthDAO authDAO;

    public GameService(GameDAO gameDAO, AuthDAO authDAO) {
        this.gameDAO = gameDAO;
        this.authDAO = authDAO;
    }

    public CreateGameResult createGame(CreateGameRequest request, String authToken)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        validateAuth(authToken);
        if (request == null || request.gameName() == null || request.gameName().isBlank()) {
            throw new BadRequestException();
        }

        int gameID = gameDAO.createGame(new GameData(0, null, null, request.gameName(), new ChessGame()));
        return new CreateGameResult(gameID);
    }

    public ListGamesResult listGames(String authToken) throws UnauthorizedException, DataAccessException {
        validateAuth(authToken);
        var games = gameDAO.listGames().stream()
                .map(game -> new ListGamesResult.GameSummary(
                        game.gameID(), game.whiteUsername(), game.blackUsername(), game.gameName()))
                .toList();
        return new ListGamesResult(games);
    }

    public void joinGame(JoinGameRequest request, String authToken)
            throws UnauthorizedException, BadRequestException, AlreadyTakenException, DataAccessException {
        AuthData auth = validateAuth(authToken);
        if (request == null || request.gameID() == null || request.gameID() <= 0
                || (!"WHITE".equals(request.playerColor()) && !"BLACK".equals(request.playerColor()))) {
            throw new BadRequestException();
        }

        synchronized (gameDAO) {
            GameData game = gameDAO.getGame(request.gameID());
            if (game == null) {
                throw new BadRequestException();
            }
            boolean joiningWhite = "WHITE".equals(request.playerColor());
            String occupant = joiningWhite ? game.whiteUsername() : game.blackUsername();
            if (occupant != null) {
                throw new AlreadyTakenException();
            }

            gameDAO.updateGame(new GameData(
                    game.gameID(),
                    joiningWhite ? auth.username() : game.whiteUsername(),
                    joiningWhite ? game.blackUsername() : auth.username(),
                    game.gameName(),
                    game.game()));
        }
    }

    public AuthorizedGame authorizeGame(String authToken, Integer gameID)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        AuthData auth = validateAuth(authToken);
        GameData game = requireGame(gameID);
        return new AuthorizedGame(auth, game);
    }

    public ConnectedGame connectGame(String authToken, Integer gameID)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        AuthData auth = validateAuth(authToken);
        if (gameID == null || gameID <= 0) {
            throw new BadRequestException();
        }
        synchronized (gameDAO) {
            GameData game = gameDAO.getGame(gameID);
            if (game == null) {
                throw new BadRequestException();
            }
            PlayerRole role = roleForUser(game, auth.username());
            return new ConnectedGame(auth, game, role, new ChessGame(game.game()));
        }
    }

    public PlayerRole roleForUser(GameData game, String username) {
        boolean isWhite = username.equals(game.whiteUsername());
        boolean isBlack = username.equals(game.blackUsername());
        if (isWhite && isBlack) {
            return PlayerRole.BOTH;
        }
        if (isWhite) {
            return PlayerRole.WHITE;
        }
        if (isBlack) {
            return PlayerRole.BLACK;
        }
        return PlayerRole.OBSERVER;
    }

    private GameData requireGame(Integer gameID) throws BadRequestException, DataAccessException {
        if (gameID == null || gameID <= 0) {
            throw new BadRequestException();
        }
        GameData game = gameDAO.getGame(gameID);
        if (game == null) {
            throw new BadRequestException();
        }
        return game;
    }

    private AuthData validateAuth(String authToken) throws UnauthorizedException, DataAccessException {
        if (authToken == null || authToken.isBlank()) {
            throw new UnauthorizedException();
        }
        AuthData auth = authDAO.getAuth(authToken);
        if (auth == null) {
            throw new UnauthorizedException();
        }
        return auth;
    }

    public enum PlayerRole {
        WHITE,
        BLACK,
        BOTH,
        OBSERVER
    }

    public record AuthorizedGame(AuthData auth, GameData game) {
    }

    public record ConnectedGame(AuthData auth, GameData game, PlayerRole role, ChessGame gameSnapshot) {
    }
}

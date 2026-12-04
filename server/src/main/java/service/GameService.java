package service;

import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import chess.InvalidMoveException;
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

    public MoveResult makeMove(String authToken, Integer gameID, ChessMove move)
            throws UnauthorizedException, BadRequestException, InvalidMoveException, DataAccessException {
        AuthData auth = validateAuth(authToken);
        if (gameID == null || gameID <= 0) {
            throw new BadRequestException();
        }
        validateMoveSyntax(move);

        synchronized (gameDAO) {
            GameData stored = requireGame(gameID);
            ChessPiece movingPiece = validateMoveAuthority(stored, auth.username(), move);

            TeamColor moverColor = stored.game().getTeamTurn();
            ChessGame updatedChessGame = new ChessGame(stored.game());
            updatedChessGame.makeMove(move);

            TeamColor defendingColor = updatedChessGame.getTeamTurn();
            MoveStatus status = evaluateMoveStatus(updatedChessGame, defendingColor);
            if (status == MoveStatus.CHECKMATE || status == MoveStatus.STALEMATE) {
                updatedChessGame.setGameOver(true);
            }

            GameData updatedData = new GameData(
                    stored.gameID(), stored.whiteUsername(), stored.blackUsername(), stored.gameName(), updatedChessGame);
            gameDAO.updateGame(updatedData);

            String defendingUser = defendingColor == TeamColor.WHITE
                    ? updatedData.whiteUsername()
                    : updatedData.blackUsername();
            return new MoveResult(
                    auth.username(), moverColor, movingPiece, move, updatedData,
                    new ChessGame(updatedChessGame), status, defendingColor, defendingUser);
        }
    }

    public LeaveResult leaveGame(String authToken, Integer gameID)
            throws UnauthorizedException, BadRequestException, DataAccessException {
        AuthData auth = validateAuth(authToken);
        if (gameID == null || gameID <= 0) {
            throw new BadRequestException();
        }
        synchronized (gameDAO) {
            GameData stored = requireGame(gameID);
            String username = auth.username();
            PlayerRole role = roleForUser(stored, username);
            if (role != PlayerRole.OBSERVER) {
                String updatedWhite = username.equals(stored.whiteUsername()) ? null : stored.whiteUsername();
                String updatedBlack = username.equals(stored.blackUsername()) ? null : stored.blackUsername();
                gameDAO.updateGame(new GameData(
                        stored.gameID(), updatedWhite, updatedBlack, stored.gameName(), stored.game()));
            }
            return new LeaveResult(username, role, stored.gameID());
        }
    }

    public ResignResult resignGame(String authToken, Integer gameID)
            throws UnauthorizedException, BadRequestException, InvalidMoveException, DataAccessException {
        AuthData auth = validateAuth(authToken);
        if (gameID == null || gameID <= 0) {
            throw new BadRequestException();
        }
        synchronized (gameDAO) {
            GameData stored = requireGame(gameID);
            String username = auth.username();
            PlayerRole role = roleForUser(stored, username);
            if (role == PlayerRole.OBSERVER) {
                throw new InvalidMoveException("Observers cannot resign.");
            }
            if (isGameCompleted(stored.game())) {
                throw new InvalidMoveException("The game is already over.");
            }
            ChessGame resignedGame = new ChessGame(stored.game());
            resignedGame.setGameOver(true);
            gameDAO.updateGame(new GameData(
                    stored.gameID(), stored.whiteUsername(), stored.blackUsername(), stored.gameName(), resignedGame));
            return new ResignResult(username, role, stored.gameID());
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

    private void validateMoveSyntax(ChessMove move) throws InvalidMoveException {
        if (move == null || move.getStartPosition() == null || move.getEndPosition() == null) {
            throw new InvalidMoveException("Move start and end positions are required.");
        }
        if (!isSquareOnBoard(move.getStartPosition()) || !isSquareOnBoard(move.getEndPosition())) {
            throw new InvalidMoveException("Move positions must be between 1 and 8.");
        }
        PieceType promotion = move.getPromotionPiece();
        if (promotion == PieceType.KING || promotion == PieceType.PAWN) {
            throw new InvalidMoveException("Invalid promotion piece.");
        }
    }

    private boolean isSquareOnBoard(ChessPosition position) {
        return position.getRow() >= 1 && position.getRow() <= 8
                && position.getColumn() >= 1 && position.getColumn() <= 8;
    }

    private ChessPiece validateMoveAuthority(GameData stored, String username, ChessMove move)
            throws InvalidMoveException {
        if (roleForUser(stored, username) == PlayerRole.OBSERVER) {
            throw new InvalidMoveException("Observers cannot make moves.");
        }
        ChessGame currentGame = stored.game();
        if (isGameCompleted(currentGame)) {
            throw new InvalidMoveException("The game is already over.");
        }
        TeamColor activeTurn = currentGame.getTeamTurn();
        String expectedPlayer = activeTurn == TeamColor.WHITE ? stored.whiteUsername() : stored.blackUsername();
        if (!username.equals(expectedPlayer)) {
            throw new InvalidMoveException("It is not your turn.");
        }
        ChessPiece piece = currentGame.getBoard().getPiece(move.getStartPosition());
        if (piece == null) {
            throw new InvalidMoveException("No piece at start position.");
        }
        if (piece.getTeamColor() != activeTurn) {
            throw new InvalidMoveException("Cannot move opponent's piece.");
        }
        return piece;
    }

    private boolean isGameCompleted(ChessGame game) {
        return game.isGameOver()
                || game.isInCheckmate(TeamColor.WHITE)
                || game.isInCheckmate(TeamColor.BLACK)
                || game.isInStalemate(TeamColor.WHITE)
                || game.isInStalemate(TeamColor.BLACK);
    }

    private MoveStatus evaluateMoveStatus(ChessGame game, TeamColor defendingColor) {
        if (game.isInCheckmate(defendingColor)) {
            return MoveStatus.CHECKMATE;
        }
        if (game.isInStalemate(defendingColor)) {
            return MoveStatus.STALEMATE;
        }
        if (game.isInCheck(defendingColor)) {
            return MoveStatus.CHECK;
        }
        return MoveStatus.NONE;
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

    public enum MoveStatus {
        NONE,
        CHECK,
        CHECKMATE,
        STALEMATE
    }

    public record AuthorizedGame(AuthData auth, GameData game) {
    }

    public record ConnectedGame(AuthData auth, GameData game, PlayerRole role, ChessGame gameSnapshot) {
    }

    public record MoveResult(
            String moverUsername,
            TeamColor moverColor,
            ChessPiece movedPiece,
            ChessMove move,
            GameData game,
            ChessGame gameSnapshot,
            MoveStatus status,
            TeamColor defendingColor,
            String defendingUsername) {
    }

    public record LeaveResult(String username, PlayerRole previousRole, int gameID) {
    }

    public record ResignResult(String username, PlayerRole role, int gameID) {
    }
}

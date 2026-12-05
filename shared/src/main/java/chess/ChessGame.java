package chess;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;

/**
 * A class that can manage a chess game, making moves on a board
 * <p>
 * Note: You can add to this class, but you may not alter
 * signature of the existing methods.
 */
public class ChessGame {

    private TeamColor currentTurn;
    private ChessBoard board;

    private boolean whiteKingMoved;
    private boolean whiteLeftRookMoved;
    private boolean whiteRightRookMoved;
    private boolean blackKingMoved;
    private boolean blackLeftRookMoved;
    private boolean blackRightRookMoved;

    private ChessMove lastMove;
    private ChessPiece lastMovedPiece;
    private boolean gameOver;

    public ChessGame() {
        this.currentTurn = TeamColor.WHITE;
        this.board = new ChessBoard();
        this.board.resetBoard();
        resetSpecialMoveState();
    }

    /**
     * Creates an independent deep copy of another chess game, preserving board, turn, and special-move state.
     *
     * @param other the game state to copy
     */
    public ChessGame(ChessGame other) {
        this.currentTurn = other.currentTurn;
        this.board = other.board == null ? null : new ChessBoard(other.board);
        this.whiteKingMoved = other.whiteKingMoved;
        this.whiteLeftRookMoved = other.whiteLeftRookMoved;
        this.whiteRightRookMoved = other.whiteRightRookMoved;
        this.blackKingMoved = other.blackKingMoved;
        this.blackLeftRookMoved = other.blackLeftRookMoved;
        this.blackRightRookMoved = other.blackRightRookMoved;
        this.lastMove = other.lastMove;
        this.lastMovedPiece = other.lastMovedPiece;
        this.gameOver = other.gameOver;
    }

    private void resetSpecialMoveState() {
        this.whiteKingMoved = false;
        this.whiteLeftRookMoved = false;
        this.whiteRightRookMoved = false;
        this.blackKingMoved = false;
        this.blackLeftRookMoved = false;
        this.blackRightRookMoved = false;
        this.lastMove = null;
        this.lastMovedPiece = null;
    }

    /**
     * @return Which team's turn it is
     */
    public TeamColor getTeamTurn() {
        return currentTurn;
    }

    /**
     * Sets which teams turn it is
     *
     * @param team the team whose turn it is
     */
    public void setTeamTurn(TeamColor team) {
        this.currentTurn = team;
    }

    /**
     * Enum identifying the 2 possible teams in a chess game
     */
    public enum TeamColor {
        WHITE,
        BLACK
    }

    /**
     * Gets all valid moves for a piece at the given location
     *
     * @param startPosition the piece to get valid moves for
     * @return Set of valid moves for requested piece, or null if no piece at startPosition
     */
    public Collection<ChessMove> validMoves(ChessPosition startPosition) {
        if (board == null) {
            return null;
        }
        ChessPiece piece = board.getPiece(startPosition);
        if (piece == null) {
            return null;
        }

        Collection<ChessMove> baseMoves = piece.pieceMoves(board, startPosition);
        Collection<ChessMove> potentialMoves = (baseMoves != null)
                ? new ArrayList<>(baseMoves)
                : new ArrayList<>();

        if (piece.getPieceType() == ChessPiece.PieceType.KING) {
            boolean kingMoved = piece.getTeamColor() == TeamColor.WHITE ? whiteKingMoved : blackKingMoved;
            boolean leftMoved = piece.getTeamColor() == TeamColor.WHITE ? whiteLeftRookMoved : blackLeftRookMoved;
            boolean rightMoved = piece.getTeamColor() == TeamColor.WHITE ? whiteRightRookMoved : blackRightRookMoved;
            potentialMoves.addAll(BoardMoveRules.castlingMoves(
                    board, startPosition, piece, kingMoved, leftMoved, rightMoved));
        } else if (piece.getPieceType() == ChessPiece.PieceType.PAWN) {
            BoardMoveRules.addEnPassantMoves(startPosition, piece, lastMove, lastMovedPiece, potentialMoves);
        }

        if (potentialMoves.isEmpty()) {
            return Collections.emptyList();
        }

        Collection<ChessMove> legalMoves = new ArrayList<>();
        for (ChessMove move : potentialMoves) {
            ChessBoard simulated = BoardMoveRules.simulateMove(board, move);
            if (!BoardMoveRules.isBoardInCheck(simulated, piece.getTeamColor())) {
                legalMoves.add(move);
            }
        }
        return legalMoves;
    }

    /**
     * Makes a move in the chess game
     *
     * @param move chess move to perform
     * @throws InvalidMoveException if move is invalid
     */
    public void makeMove(ChessMove move) throws InvalidMoveException {
        if (gameOver) {
            throw new InvalidMoveException("Game is already over");
        }
        if (move == null || move.getStartPosition() == null || move.getEndPosition() == null) {
            throw new InvalidMoveException("Invalid move parameters");
        }
        if (board == null) {
            throw new InvalidMoveException("No active board");
        }

        ChessPiece piece = board.getPiece(move.getStartPosition());
        if (piece == null) {
            throw new InvalidMoveException("No piece at start position: " + move.getStartPosition());
        }
        if (piece.getTeamColor() != currentTurn) {
            throw new InvalidMoveException("Piece color does not match current turn");
        }

        Collection<ChessMove> legalMoves = validMoves(move.getStartPosition());
        if (legalMoves == null || !legalMoves.contains(move)) {
            throw new InvalidMoveException("Move is not legal: " + move);
        }

        BoardMoveRules.applyMoveInPlace(board, move);
        updateMovedFlags(piece, move);
        this.lastMove = move;
        this.lastMovedPiece = piece;
        this.currentTurn = (currentTurn == TeamColor.WHITE) ? TeamColor.BLACK : TeamColor.WHITE;
    }

    private void updateMovedFlags(ChessPiece piece, ChessMove move) {
        if (piece.getPieceType() == ChessPiece.PieceType.KING) {
            if (piece.getTeamColor() == TeamColor.WHITE) {
                whiteKingMoved = true;
            } else {
                blackKingMoved = true;
            }
        }
        if (touchesCorner(move, 1, 1)) {
            whiteLeftRookMoved = true;
        }
        if (touchesCorner(move, 1, 8)) {
            whiteRightRookMoved = true;
        }
        if (touchesCorner(move, 8, 1)) {
            blackLeftRookMoved = true;
        }
        if (touchesCorner(move, 8, 8)) {
            blackRightRookMoved = true;
        }
    }

    private boolean touchesCorner(ChessMove move, int row, int col) {
        ChessPosition corner = new ChessPosition(row, col);
        return corner.equals(move.getStartPosition()) || corner.equals(move.getEndPosition());
    }

    /**
     * Determines if the given team is in check
     *
     * @param teamColor which team to check for check
     * @return True if the specified team is in check
     */
    public boolean isInCheck(TeamColor teamColor) {
        return BoardMoveRules.isBoardInCheck(this.board, teamColor);
    }

    /**
     * Determines if the given team is in checkmate
     *
     * @param teamColor which team to check for checkmate
     * @return True if the specified team is in checkmate
     */
    public boolean isInCheckmate(TeamColor teamColor) {
        return isInCheck(teamColor) && !hasAnyValidMoves(teamColor);
    }

    /**
     * Determines if the given team is in stalemate, which here is defined as having
     * no valid moves while not in check.
     *
     * @param teamColor which team to check for stalemate
     * @return True if the specified team is in stalemate, otherwise false
     */
    public boolean isInStalemate(TeamColor teamColor) {
        return !isInCheck(teamColor) && !hasAnyValidMoves(teamColor);
    }

    private boolean hasAnyValidMoves(TeamColor teamColor) {
        if (board == null) {
            return false;
        }
        for (int row = 1; row <= 8; row++) {
            for (int col = 1; col <= 8; col++) {
                if (pieceHasValidMove(new ChessPosition(row, col), teamColor)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean pieceHasValidMove(ChessPosition pos, TeamColor teamColor) {
        ChessPiece piece = board.getPiece(pos);
        if (piece == null || piece.getTeamColor() != teamColor) {
            return false;
        }
        Collection<ChessMove> moves = validMoves(pos);
        return moves != null && !moves.isEmpty();
    }

    /**
     * Sets this game's chessboard to a given board
     *
     * @param board the new board to use
     */
    public void setBoard(ChessBoard board) {
        this.board = board;
        resetSpecialMoveState();
    }

    /**
     * Gets the current chessboard
     *
     * @return the chessboard
     */
    public ChessBoard getBoard() {
        return board;
    }

    /**
     * @return {@code true} if the game has been explicitly ended (e.g., by resignation)
     */
    public boolean isGameOver() {
        return gameOver;
    }

    /**
     * Marks whether the game has explicitly ended.
     */
    public void setGameOver(boolean gameOver) {
        this.gameOver = gameOver;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        ChessGame chessGame = (ChessGame) o;
        return gameOver == chessGame.gameOver
                && currentTurn == chessGame.currentTurn
                && Objects.equals(board, chessGame.board);
    }

    @Override
    public int hashCode() {
        return Objects.hash(currentTurn, board, gameOver);
    }
}

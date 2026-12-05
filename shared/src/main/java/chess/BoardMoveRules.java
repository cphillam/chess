package chess;

import chess.ChessGame.TeamColor;
import chess.ChessPiece.PieceType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

final class BoardMoveRules {
    private BoardMoveRules() {
    }

    static List<ChessMove> castlingMoves(
            ChessBoard board,
            ChessPosition startPosition,
            ChessPiece king,
            boolean kingMoved,
            boolean leftRookMoved,
            boolean rightRookMoved) {
        List<ChessMove> result = new ArrayList<>();
        TeamColor color = king.getTeamColor();
        int row = (color == TeamColor.WHITE) ? 1 : 8;
        if (kingMoved || startPosition.getRow() != row || startPosition.getColumn() != 5) {
            return result;
        }
        if (isBoardInCheck(board, color)) {
            return result;
        }
        if (!leftRookMoved) {
            tryAddCastleSide(board, startPosition, color, false, result);
        }
        if (!rightRookMoved) {
            tryAddCastleSide(board, startPosition, color, true, result);
        }
        return result;
    }

    private static void tryAddCastleSide(
            ChessBoard board,
            ChessPosition kingStart,
            TeamColor color,
            boolean kingside,
            Collection<ChessMove> potentialMoves) {
        int row = kingStart.getRow();
        int rookCol = kingside ? 8 : 1;
        int[] emptyCols = kingside ? new int[]{6, 7} : new int[]{2, 3, 4};
        int transitCol = kingside ? 6 : 4;
        int destCol = kingside ? 7 : 3;

        ChessPiece rook = board.getPiece(new ChessPosition(row, rookCol));
        if (rook == null || rook.getPieceType() != PieceType.ROOK || rook.getTeamColor() != color) {
            return;
        }
        for (int col : emptyCols) {
            if (board.getPiece(new ChessPosition(row, col)) != null) {
                return;
            }
        }
        ChessMove transitMove = new ChessMove(kingStart, new ChessPosition(row, transitCol), null);
        if (!isBoardInCheck(simulateMove(board, transitMove), color)) {
            potentialMoves.add(new ChessMove(kingStart, new ChessPosition(row, destCol), null));
        }
    }

    static void addEnPassantMoves(
            ChessPosition startPosition,
            ChessPiece pawn,
            ChessMove lastMove,
            ChessPiece lastMovedPiece,
            Collection<ChessMove> potentialMoves) {
        if (lastMove == null || lastMovedPiece == null) {
            return;
        }
        if (lastMovedPiece.getPieceType() != PieceType.PAWN
                || lastMovedPiece.getTeamColor() == pawn.getTeamColor()) {
            return;
        }
        int startRow = lastMove.getStartPosition().getRow();
        int endRow = lastMove.getEndPosition().getRow();
        int endCol = lastMove.getEndPosition().getColumn();
        if (Math.abs(endRow - startRow) != 2
                || startPosition.getRow() != endRow
                || Math.abs(startPosition.getColumn() - endCol) != 1) {
            return;
        }
        int captureRow = (pawn.getTeamColor() == TeamColor.WHITE) ? endRow + 1 : endRow - 1;
        potentialMoves.add(new ChessMove(startPosition, new ChessPosition(captureRow, endCol), null));
    }

    static ChessBoard simulateMove(ChessBoard currentBoard, ChessMove move) {
        ChessBoard copy = new ChessBoard(currentBoard);
        applyMoveInPlace(copy, move);
        return copy;
    }

    static void applyMoveInPlace(ChessBoard targetBoard, ChessMove move) {
        ChessPiece movingPiece = targetBoard.getPiece(move.getStartPosition());
        boolean enPassant = isEnPassantMove(targetBoard, movingPiece, move);
        ChessPiece placedPiece = (move.getPromotionPiece() != null)
                ? new ChessPiece(movingPiece.getTeamColor(), move.getPromotionPiece())
                : movingPiece;

        targetBoard.addPiece(move.getEndPosition(), placedPiece);
        targetBoard.addPiece(move.getStartPosition(), null);

        if (isCastleMove(movingPiece, move)) {
            relocateCastleRook(targetBoard, move);
        }
        if (enPassant) {
            ChessPosition capturedPawn = new ChessPosition(
                    move.getStartPosition().getRow(), move.getEndPosition().getColumn());
            targetBoard.addPiece(capturedPawn, null);
        }
    }

    private static boolean isCastleMove(ChessPiece piece, ChessMove move) {
        return piece != null
                && piece.getPieceType() == PieceType.KING
                && Math.abs(move.getStartPosition().getColumn() - move.getEndPosition().getColumn()) == 2;
    }

    private static boolean isEnPassantMove(ChessBoard board, ChessPiece piece, ChessMove move) {
        return piece != null
                && piece.getPieceType() == PieceType.PAWN
                && move.getStartPosition().getColumn() != move.getEndPosition().getColumn()
                && board.getPiece(move.getEndPosition()) == null;
    }

    private static void relocateCastleRook(ChessBoard board, ChessMove kingMove) {
        int row = kingMove.getStartPosition().getRow();
        if (kingMove.getEndPosition().getColumn() == 3) {
            ChessPiece rook = board.getPiece(new ChessPosition(row, 1));
            board.addPiece(new ChessPosition(row, 4), rook);
            board.addPiece(new ChessPosition(row, 1), null);
        } else if (kingMove.getEndPosition().getColumn() == 7) {
            ChessPiece rook = board.getPiece(new ChessPosition(row, 8));
            board.addPiece(new ChessPosition(row, 6), rook);
            board.addPiece(new ChessPosition(row, 8), null);
        }
    }

    static boolean isBoardInCheck(ChessBoard evalBoard, TeamColor teamColor) {
        ChessPosition kingPosition = findKing(evalBoard, teamColor);
        if (kingPosition == null) {
            return false;
        }
        TeamColor opponentColor = (teamColor == TeamColor.WHITE) ? TeamColor.BLACK : TeamColor.WHITE;
        for (int row = 1; row <= 8; row++) {
            for (int col = 1; col <= 8; col++) {
                if (squareAttacksKing(evalBoard, new ChessPosition(row, col), opponentColor, kingPosition)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean squareAttacksKing(
            ChessBoard evalBoard, ChessPosition from, TeamColor attackerColor, ChessPosition kingPosition) {
        ChessPiece piece = evalBoard.getPiece(from);
        if (piece == null || piece.getTeamColor() != attackerColor) {
            return false;
        }
        Collection<ChessMove> moves = piece.pieceMoves(evalBoard, from);
        if (moves == null) {
            return false;
        }
        for (ChessMove move : moves) {
            if (move.getEndPosition().equals(kingPosition)) {
                return true;
            }
        }
        return false;
    }

    private static ChessPosition findKing(ChessBoard evalBoard, TeamColor teamColor) {
        for (int row = 1; row <= 8; row++) {
            for (int col = 1; col <= 8; col++) {
                ChessPosition pos = new ChessPosition(row, col);
                ChessPiece piece = evalBoard.getPiece(pos);
                if (piece != null && piece.getTeamColor() == teamColor && piece.getPieceType() == PieceType.KING) {
                    return pos;
                }
            }
        }
        return null;
    }
}

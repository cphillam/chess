package ui;

import chess.ChessBoard;
import chess.ChessGame.TeamColor;
import chess.ChessPiece;
import chess.ChessPosition;

import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;

import static ui.EscapeSequences.*;

public class BoardRenderer {
    private static final int SIZE = 8;
    private static final String BORDER_STYLE = SET_BG_COLOR_BLACK + SET_TEXT_COLOR_WHITE;

    public static String render(ChessBoard board, TeamColor perspective) {
        return render(board, perspective, null, Set.of());
    }

    public static String render(
            ChessBoard board,
            TeamColor perspective,
            ChessPosition selectedSquare,
            Collection<ChessPosition> highlightedSquares) {
        Objects.requireNonNull(board, "A board is required.");
        Objects.requireNonNull(perspective, "A viewing color is required.");
        Set<ChessPosition> targets = highlightedSquares == null ? Set.of() : new HashSet<>(highlightedSquares);
        boolean whiteView = perspective == TeamColor.WHITE;
        String files = fileLabels(whiteView);
        StringJoiner lines = new StringJoiner(System.lineSeparator());
        lines.add(RESET + files);
        for (int index = 0; index < SIZE; index++) {
            int row = whiteView ? SIZE - index : index + 1;
            lines.add(rank(board, row, whiteView, selectedSquare, targets));
        }
        lines.add(files);
        return lines.toString();
    }

    private static String fileLabels(boolean whiteView) {
        StringBuilder labels = new StringBuilder(BORDER_STYLE).append("   ");
        for (int index = 0; index < SIZE; index++) {
            char file = (char) ('a' + column(index, whiteView) - 1);
            labels.append(' ').append(file).append(' ');
        }
        return labels.append("   ").append(RESET).toString();
    }

    private static String rank(
            ChessBoard board,
            int row,
            boolean whiteView,
            ChessPosition selectedSquare,
            Set<ChessPosition> highlightedSquares) {
        StringBuilder line = new StringBuilder(BORDER_STYLE).append(' ').append(row).append(' ');
        for (int index = 0; index < SIZE; index++) {
            int column = column(index, whiteView);
            ChessPosition position = new ChessPosition(row, column);
            line.append(squareBackground(position, selectedSquare, highlightedSquares));
            line.append(piece(board.getPiece(position)));
        }
        return line.append(BORDER_STYLE).append(' ').append(row).append(' ').append(RESET).toString();
    }

    private static String squareBackground(
            ChessPosition position, ChessPosition selectedSquare, Set<ChessPosition> highlightedSquares) {
        boolean lightSquare = (position.getRow() + position.getColumn()) % 2 == 1;
        if (position.equals(selectedSquare)) {
            return SET_BG_COLOR_BLUE;
        }
        if (highlightedSquares.contains(position)) {
            return lightSquare ? SET_BG_COLOR_GREEN : SET_BG_COLOR_DARK_GREEN;
        }
        return lightSquare ? SET_BG_COLOR_LIGHT_GREY : SET_BG_COLOR_DARK_GREY;
    }

    private static int column(int index, boolean whiteView) {
        return whiteView ? index + 1 : SIZE - index;
    }

    private static String piece(ChessPiece piece) {
        if (piece == null) {
            return EMPTY;
        }
        boolean white = piece.getTeamColor() == TeamColor.WHITE;
        String glyph = switch (piece.getPieceType()) {
            case KING -> white ? WHITE_KING : BLACK_KING;
            case QUEEN -> white ? WHITE_QUEEN : BLACK_QUEEN;
            case BISHOP -> white ? WHITE_BISHOP : BLACK_BISHOP;
            case KNIGHT -> white ? WHITE_KNIGHT : BLACK_KNIGHT;
            case ROOK -> white ? WHITE_ROOK : BLACK_ROOK;
            case PAWN -> white ? WHITE_PAWN : BLACK_PAWN;
        };
        return (white ? SET_TEXT_COLOR_WHITE : SET_TEXT_COLOR_YELLOW) + glyph;
    }
}

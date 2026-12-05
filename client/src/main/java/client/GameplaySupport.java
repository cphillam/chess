package client;

import chess.ChessGame;
import chess.ChessGame.TeamColor;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPiece.PieceType;
import chess.ChessPosition;
import ui.BoardRenderer;
import ui.Repl;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class GameplaySupport {
    private static final long INITIAL_GAME_TIMEOUT_MS = 3000L;

    private GameplaySupport() {
    }

    static String renderHighlightedBoard(ChessGame snapshot, TeamColor view, String squareText)
            throws ClientException {
        ChessPosition selected = parseSquare(squareText);
        if (snapshot.getBoard().getPiece(selected) == null) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "There is no piece on " + formatSquare(selected) + ".");
        }
        Collection<ChessMove> legalMoves = snapshot.validMoves(selected);
        Set<ChessPosition> destinations = new HashSet<>();
        if (legalMoves != null) {
            for (ChessMove move : legalMoves) {
                destinations.add(move.getEndPosition());
            }
        }
        return BoardRenderer.render(snapshot.getBoard(), view, selected, destinations);
    }

    static ChessMove buildMove(List<String> arguments, ChessGame snapshot, Repl.Prompter prompter)
            throws ClientException {
        ChessPosition start = parseSquare(arguments.get(0));
        ChessPosition end = parseSquare(arguments.get(1));
        PieceType promotion = resolvePromotionPiece(arguments, snapshot, start, end);
        if (promotion == null && arguments.size() == 2 && requiresInteractivePromotion(snapshot, start, end)) {
            String choice = prompter.prompt("Promotion piece (queen/rook/bishop/knight): ");
            if (choice == null) {
                return null;
            }
            promotion = parsePromotionPiece(choice);
        }
        return new ChessMove(start, end, promotion);
    }

    private static PieceType resolvePromotionPiece(
            List<String> arguments, ChessGame snapshot, ChessPosition start, ChessPosition end)
            throws ClientException {
        if (arguments.size() < 3) {
            return null;
        }
        PieceType promotion = parsePromotionPiece(arguments.get(2));
        ChessPiece moving = snapshot == null || snapshot.getBoard() == null
                ? null
                : snapshot.getBoard().getPiece(start);
        if ((end.getRow() != 1 && end.getRow() != 8)
                || (moving != null && moving.getPieceType() != PieceType.PAWN)) {
            throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "Only pawns reaching the back rank can promote.");
        }
        return promotion;
    }

    private static boolean requiresInteractivePromotion(
            ChessGame snapshot, ChessPosition start, ChessPosition end) {
        if (snapshot == null || snapshot.isGameOver() || snapshot.getBoard() == null) {
            return false;
        }
        ChessPiece moving = snapshot.getBoard().getPiece(start);
        if (moving == null
                || moving.getPieceType() != PieceType.PAWN
                || moving.getTeamColor() != snapshot.getTeamTurn()) {
            return false;
        }
        Collection<ChessMove> legalMoves = snapshot.validMoves(start);
        return legalMoves != null && legalMoves.stream()
                .anyMatch(move -> end.equals(move.getEndPosition()) && move.getPromotionPiece() != null);
    }

    static ChessPosition parseSquare(String text) throws ClientException {
        String trimmed = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        if (trimmed.length() == 2) {
            char file = trimmed.charAt(0);
            char rank = trimmed.charAt(1);
            if (file >= 'a' && file <= 'h' && rank >= '1' && rank <= '8') {
                return new ChessPosition(rank - '0', file - 'a' + 1);
            }
        }
        throw new ClientException(ClientException.Kind.BAD_REQUEST,
                "Enter a board square from a1 to h8 (for example, e2).");
    }

    static PieceType parsePromotionPiece(String text) throws ClientException {
        String normalized = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "queen", "q" -> PieceType.QUEEN;
            case "rook", "r" -> PieceType.ROOK;
            case "bishop", "b" -> PieceType.BISHOP;
            case "knight", "n" -> PieceType.KNIGHT;
            default -> throw new ClientException(ClientException.Kind.BAD_REQUEST,
                    "Choose queen, rook, bishop, or knight for promotion.");
        };
    }

    static String formatSquare(ChessPosition position) {
        char file = (char) ('a' + position.getColumn() - 1);
        return "" + file + position.getRow();
    }

    static ClientException translateConnectError(String rawError) {
        String lower = rawError == null ? "" : rawError.toLowerCase(Locale.ROOT);
        if (lower.contains("unauthorized")) {
            return new ClientException(ClientException.Kind.UNAUTHORIZED, "Please log in and try again.");
        }
        if (lower.contains("game not found")) {
            return new ClientException(ClientException.Kind.BAD_REQUEST,
                    "That game is no longer available. Run list to refresh the game list.");
        }
        return new ClientException(ClientException.Kind.SERVER_ERROR,
                "Unable to load that game right now. Please try again.");
    }

    static String translateGameplayError(String lower) {
        if (lower.contains("not your turn")) {
            return "It is not your turn.";
        }
        if (lower.contains("opponent's piece")) {
            return "You can only move your own pieces.";
        }
        if (lower.contains("no piece at start")) {
            return "There is no piece on that starting square.";
        }
        if (lower.contains("already over")) {
            return "The game is already over.";
        }
        if (lower.contains("observers cannot")) {
            return "Observers cannot perform player actions.";
        }
        if (lower.contains("not legal") || lower.contains("invalid move") || lower.contains("promotion")) {
            return "That move is not legal.";
        }
        return "The server rejected that action. Type help to see available commands.";
    }

    static String sanitizeNotification(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.strip();
    }

    static final class PendingGameConnect {
        private final CompletableFuture<ServerMessage> initial = new CompletableFuture<>();
        private final List<String> notifications = new ArrayList<>();

        void accept(ServerMessage message) {
            if (message instanceof LoadGameMessage || message instanceof ErrorMessage) {
                initial.complete(message);
            } else if (message instanceof NotificationMessage note && note.getMessage() != null) {
                String trimmed = note.getMessage().strip();
                if (!trimmed.isEmpty()) {
                    notifications.add(trimmed);
                }
            }
        }

        void disconnect() {
            initial.complete(null);
        }

        ServerMessage awaitInitialMessage() {
            try {
                return initial.get(INITIAL_GAME_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return null;
            } catch (ExecutionException | TimeoutException exception) {
                return null;
            }
        }

        String appendQueuedNotifications(String base) {
            if (notifications.isEmpty()) {
                return base;
            }
            return base + System.lineSeparator() + String.join(System.lineSeparator(), notifications);
        }
    }
}

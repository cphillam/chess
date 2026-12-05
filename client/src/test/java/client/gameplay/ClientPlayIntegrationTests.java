package client.gameplay;

import client.ChessClient;
import client.ClientException;
import client.ClientMain;
import client.Command;
import client.GameSummary;
import client.ServerFacade;
import client.ServerFacadeTestSupport;
import model.AuthData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ClientPlayIntegrationTests extends ServerFacadeTestSupport {
    @ParameterizedTest
    @CsvSource({"white, White, abcdefgh", "black, Black, hgfedcba"})
    public void theLauncherJoinsLiveGameAndLeaveFreesThePlayerSeat(String color, String label, String files)
            throws ClientException {
        AuthData owner = facade.register("owner", "secret", "owner@example.com");
        int gameID = facade.createGame("Final", owner.authToken());

        String output = run("register player secret player@example.com\nlist\nplay 1 "
                + color + "\nhelp\nleave\nlogout\nquit\n");

        assertTrue(output.contains("Playing game 1 as " + label + "."));
        String plain = output.replaceAll("\u001b\\[[0-9;]*m", "");
        assertEquals(2, plain.lines().filter(line -> files.equals(line.replace(" ", ""))).count());
        assertTrue(output.contains("in game> "));
        assertTrue(output.contains("Left the game and returned to the lobby."));
        assertTrue(output.contains("You are signed out."));
        assertFalse(output.contains("gameID"));
        assertFalse(output.contains("authToken"));
        assertEquals(List.of(new GameSummary(gameID, null, null, "Final")), facade.listGames(owner.authToken()));
    }

    @Test
    public void anOccupiedSeatFailureCanBeFollowedByJoiningTheOtherColorAndStayingOccupiedWhileInGame()
            throws Exception {
        AuthData owner = facade.register("owner", "secret", "owner@example.com");
        int gameID = facade.createGame("Final", owner.authToken());
        facade.joinGame(gameID, "WHITE", owner.authToken());

        ServerFacade secondFacade = new ServerFacade(serverURL.toString());
        ChessClient liveClient = new ChessClient(secondFacade);
        try {
            liveClient.execute(new Command(Command.Type.REGISTER, List.of("player", "secret", "player@example.com")));
            liveClient.execute(new Command(Command.Type.LIST, List.of()));
            ClientException occupied = assertThrows(ClientException.class,
                    () -> liveClient.execute(new Command(Command.Type.PLAY, List.of("1", "white"))));
            assertEquals("That seat is already taken.", occupied.getMessage());

            String joined = liveClient.execute(new Command(Command.Type.PLAY, List.of("1", "black")));
            assertTrue(joined.contains("Playing game 1 as Black."));
            assertEquals(List.of(new GameSummary(gameID, "owner", "player", "Final")),
                    facade.listGames(owner.authToken()));

            liveClient.execute(new Command(Command.Type.LEAVE, List.of()));
            assertEquals(List.of(new GameSummary(gameID, "owner", null, "Final")),
                    facade.listGames(owner.authToken()));
        } finally {
            liveClient.exit();
        }
    }

    private String run(String input) {
        StringWriter transcript = new StringWriter();
        ClientMain.run(new String[]{serverURL.toString()}, new StringReader(input), new PrintWriter(transcript));
        return transcript.toString();
    }
}

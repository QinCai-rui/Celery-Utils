package xyz.qincai.celeryutils.modules.tweaks;

import org.junit.jupiter.api.Test;

import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TotemDiscordTest {
    private static final String AVATAR = "https://example.org/player.png";
    private static final String MESSAGE = "test_player fell into the void but [Totem Of Undying] pulled them back";
    private final TotemDiscord.Values values = new TotemDiscord.Values("test_player", "Player", "world_the_end", MESSAGE);

    @Test void fillsDeathEmbedAuthorAndAvatar() {
        assertEquals(MESSAGE, values.expand("%deathmessage%", UnaryOperator.identity(), AVATAR));
        assertEquals(AVATAR, values.expand("%embedavatarurl%", UnaryOperator.identity(), AVATAR));
    }

    @Test void escapesMarkdownOnlyForFieldsThatRequestIt() {
        UnaryOperator<String> escape = text -> text.replace("_", "\\_");
        assertEquals("test\\_player Player world_the_end test_player", values.expand(
                "%username% %displayname% %world% %usernamenoescapes%", escape, AVATAR));
        assertEquals(MESSAGE.replace("_", "\\_") + " / " + MESSAGE,
                values.expand("%deathmessage% / %deathmessagenoescapes%", escape, AVATAR));
    }
}

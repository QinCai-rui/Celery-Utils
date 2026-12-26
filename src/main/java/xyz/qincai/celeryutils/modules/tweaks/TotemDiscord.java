package xyz.qincai.celeryutils.modules.tweaks;

import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.util.DiscordUtil;
import github.scarsz.discordsrv.util.MessageUtil;
import github.scarsz.discordsrv.util.PlaceholderUtil;
import github.scarsz.discordsrv.util.PlayerUtil;
import github.scarsz.discordsrv.util.TimeUtil;
import github.scarsz.discordsrv.util.WebhookUtil;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

/** Use DiscordSRV's death format without firing a player death event for a survivor. */
final class TotemDiscord {
    private TotemDiscord() {}

    static void send(Plugin plugin, Player player, String message) {
        if (!DiscordSRV.isReady || message.isBlank() || PlayerUtil.isVanished(player)) return;
        var values = new Values(player.getName(), MessageUtil.strip(player.getDisplayName()),
                player.getWorld().getName(), message);
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                if (DiscordSRV.isReady) relay(player, values);
            } catch (RuntimeException | LinkageError error) {
                plugin.getLogger().warning("Could not send totem activation through DiscordSRV: " + error);
            }
        });
    }

    private static void relay(Player player, Values values) {
        var srv = DiscordSRV.getPlugin();
        var format = srv.getMessageFromConfiguration("MinecraftPlayerDeathMessage");
        if (format == null) return;
        var channel = srv.getOptionalTextChannel("deaths");
        if (channel == null) return;

        var bot = DiscordUtil.getJda().getSelfUser();
        var botName = srv.getMainGuild() == null ? bot.getName() : srv.getMainGuild().getSelfMember().getEffectiveName();
        String avatar = DiscordSRV.getAvatarUrl(player);
        String timestamp = TimeUtil.timeStamp();
        BiFunction<String, Boolean, String> translate = (text, escape) -> {
            if (text == null) return null;
            String content = values.expand(text, escape ? DiscordUtil::escapeMarkdown : UnaryOperator.identity(), avatar)
                    .replace("%time%", timestamp).replace("%date%", timestamp)
                    .replace("%botavatarurl%", bot.getEffectiveAvatarUrl()).replace("%botname%", botName);
            return PlaceholderUtil.replacePlaceholdersToDiscord(
                    DiscordUtil.translateEmotes(content, channel.getGuild()), player);
        };
        var rendered = DiscordSRV.translateMessage(format, translate);
        if (rendered == null) return;
        if (format.isUseWebhooks()) {
            WebhookUtil.deliverMessage(channel, translate.apply(format.getWebhookName(), false),
                    translate.apply(format.getWebhookAvatarUrl(), false), rendered.getContentRaw(),
                    rendered.getEmbeds().stream().findFirst().orElse(null));
        } else {
            DiscordUtil.queueMessage(channel, rendered, false);
        }
    }

    record Values(String username, String displayName, String world, String message) {
        String expand(String text, UnaryOperator<String> escape, String avatar) {
            return text.replace("%username%", escape.apply(username))
                    .replace("%displayname%", escape.apply(displayName))
                    .replace("%usernamenoescapes%", username).replace("%displaynamenoescapes%", displayName)
                    .replace("%world%", world).replace("%embedavatarurl%", avatar)
                    .replace("%deathmessage%", escape.apply(message))
                    .replace("%deathmessagenoescapes%", message);
        }
    }
}

package xyz.qincai.celeryutils;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

import java.util.Set;
import java.util.UUID;

public final class CeleryPlaceholderExpansion extends PlaceholderExpansion {
    private final Set<UUID> noPushPlayers;
    private final String version;

    public CeleryPlaceholderExpansion(Set<UUID> noPushPlayers, String version) {
        this.noPushPlayers = noPushPlayers;
        this.version = version;
    }

    @Override public @NotNull String getIdentifier() { return "celeryutils"; }
    @Override public @NotNull String getAuthor() { return "QinCai-rui"; }
    @Override public @NotNull String getVersion() { return version; }
    @Override public boolean persist() { return true; }

    @Override public String onRequest(OfflinePlayer player, @NotNull String params) {
        if (!params.equalsIgnoreCase("no_push")) return null;
        return Boolean.toString(player != null && noPushPlayers.contains(player.getUniqueId()));
    }
}

package xyz.qincai.celeryutils.modules.tweaks;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/** The first start takes a final snapshot before anyone joins and saves over old advancements. */
final class PlayerHistory {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    int lastMember;
    final Map<UUID, Profile> players = new LinkedHashMap<>();

    static final class Profile {
        int member, deaths;
        long survivalTicks;
        int playTime;
        String lastName;
        int[] lastDeath;
        final Set<String> discoveries = new TreeSet<>();

        long elapsed(int now) {
            return survivalTicks + Math.max(0L, (long) now - playTime);
        }

        long died(int now) {
            long elapsed = elapsed(now);
            deaths++;
            playTime = now;
            survivalTicks = 0;
            return elapsed;
        }
    }

    Profile join(UUID id, String name, int played, int deaths, int sinceDeath) {
        Profile profile = players.computeIfAbsent(id, ignored -> new Profile());
        if (profile.member == 0) {
            profile.member = ++lastMember;
            profile.deaths = deaths;
            profile.playTime = played;
            profile.survivalTicks = sinceDeath;
        }
        profile.lastName = name;
        return profile;
    }

    static PlayerHistory load(Path file) throws IOException {
        PlayerHistory result = JSON.fromJson(Files.readString(file), PlayerHistory.class);
        if (result == null) throw new IOException("Empty player history: " + file);
        result.validate();
        return result;
    }

    void save(Path file) throws IOException {
        validate();
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, JSON.toJson(this));
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private void validate() throws IOException {
        Set<Integer> members = new HashSet<>();
        for (Profile p : players.values()) {
            if (p.member < 0 || p.member > lastMember || (p.member > 0 && !members.add(p.member))) {
                throw new IOException("Invalid or duplicate member number " + p.member);
            }
        }
    }

    interface Scores {
        Integer get(String name, String key);

        default int value(String name, String key) {
            Integer score = get(name, "refresh_" + key);
            return score == null ? 0 : score;
        }
    }

    static PlayerHistory migrate(Path folder, Scoreboard board, PlayerHistory backup) throws IOException {
        Scores scores = (name, key) -> {
            Objective obj = board.getObjective(key);
            if (obj == null) return null;
            var score = obj.getScore(name);
            return score.isScoreSet() ? score.getScore() : null;
        };
        return migrate(folder, board.getEntries(), scores, backup);
    }

    static PlayerHistory migrate(Path folder, Set<String> entries, Scores scores, PlayerHistory backup) throws IOException {
        PlayerHistory history = new PlayerHistory();
        history.lastMember = scores.value("$allmembers", "members");
        for (String name : entries) {
            if (name.startsWith("$")) continue;
            int number = scores.value(name, "members");
            if (number <= 0) continue;
            int[] parts = new int[4];
            for (int i = 0; i < 4; i++) {
                Integer part = scores.get(name, "refresh_uuid" + (i + 1));
                if (part == null) throw new IOException("Missing UUID for member " + number);
                parts[i] = part;
            }
            UUID id = new UUID(pair(parts[0], parts[1]), pair(parts[2], parts[3]));
            Profile p = new Profile();
            p.member = number;
            p.lastName = name;
            p.deaths = scores.value(name, "player_deaths");
            p.survivalTicks = ((scores.value(name, "player_d_hours") * 60L
                    + scores.value(name, "player_d_minutes")) * 60
                    + scores.value(name, "player_d_seconds")) * 20 + scores.value(name, "player_d_tick");
            if (scores.get(name, "refresh_player_dx") != null) {
                p.lastDeath = new int[]{scores.value(name, "player_dx"), scores.value(name, "player_dy"),
                        scores.value(name, "player_dz")};
            }
            if (history.players.put(id, p) != null) throw new IOException("Duplicate Vanilla Refresh UUID " + id);
            history.lastMember = Math.max(history.lastMember, number);
        }
        // 26.3 stores these under world/players; older Paper versions use world directly.
        Path root = Files.isDirectory(folder.resolve("players")) ? folder.resolve("players") : folder;
        Path advancements = root.resolve("advancements");
        if (Files.isDirectory(advancements)) {
            try (var stream = Files.newDirectoryStream(advancements, "*.json")) {
                for (Path path : stream) {
                    UUID id = UUID.fromString(path.getFileName().toString().replace(".json", ""));
                    Profile profile = history.players.computeIfAbsent(id, ignored -> new Profile());
                    JsonObject data = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
                    for (var entry : data.entrySet()) {
                        String key = entry.getKey();
                        if (!key.startsWith("vanilla_refresh:biome/") && !key.startsWith("vanilla_refresh:location/")) continue;
                        var done = entry.getValue().getAsJsonObject().get("done");
                        if (done != null && done.getAsBoolean()) profile.discoveries.add(key.substring("vanilla_refresh:".length()));
                    }
                }
            }
        }
        for (var entry : history.players.entrySet()) {
            Path path = root.resolve("stats/" + entry.getKey() + ".json");
            if (!Files.exists(path)) continue;
            JsonObject stats = JsonParser.parseString(Files.readString(path)).getAsJsonObject()
                    .getAsJsonObject("stats").getAsJsonObject("minecraft:custom");
            if (stats != null && stats.has("minecraft:play_time")) {
                entry.getValue().playTime = stats.get("minecraft:play_time").getAsInt();
            }
        }
        // A pre-cutover snapshot also protects against a server discarding unknown advancements.
        for (var entry : backup.players.entrySet()) {
            Profile p = history.players.computeIfAbsent(entry.getKey(), ignored -> new Profile());
            if (entry.getValue().member != p.member && entry.getValue().member != 0) {
                throw new IOException("Member mismatch for " + entry.getKey() + "; original snapshot retained");
            }
            p.discoveries.addAll(entry.getValue().discoveries);
        }
        history.validate();
        return history;
    }

    private static long pair(int high, int low) {
        return ((long) high << 32) | Integer.toUnsignedLong(low);
    }
}

package xyz.qincai.celeryutils.modules.tweaks;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionType;
import org.bukkit.util.EulerAngle;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

final class Gameplay implements Listener {
    private final Settings enabled;
    private final Set<ExperienceOrb> orbs = new HashSet<>();
    private final Map<ExperienceOrb, Boolean> orbGravity = new HashMap<>();
    private final Set<Trident> tridents = new HashSet<>();
    private final Map<UUID, Sneaks> sneaks = new HashMap<>();
    private final Map<Block, Integer> discs = new HashMap<>();
    private record Sneaks(int start, int count) {}
    private static final String INVISIBLE = "refresh_entity_is_invisible";
    private static final String STAND = "refresh_entity_stand";
    private static final NamespacedKey USES = new NamespacedKey("celeryutils", "invisibility_uses");
    private static final Particle.DustTransition XP_TRAIL = new Particle.DustTransition(
            Color.fromRGB(248, 255, 0), Color.fromRGB(7, 115, 255), 1);
    Gameplay(Settings enabled) { this.enabled = enabled; }

    void seed(World world) {
        for (Entity entity : world.getEntitiesByClasses(ExperienceOrb.class, Trident.class, Item.class, Marker.class)) {
            track(entity);
            retireMarker(entity);
        }
    }

    @EventHandler
    public void loaded(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) retireMarker(entity);
    }

    // Old chunks can contain permanent death drops and per-crop markers.
    // Only retire tags whose replacements need no stored entity.
    private void retireMarker(Entity entity) {
        if (entity instanceof Item item && item.removeScoreboardTag("refresh_entity_item_deathchecked")) {
            item.setUnlimitedLifetime(false);
            item.setTicksLived(1);
        } else if (entity instanceof Marker marker) {
            Set<String> tags = marker.getScoreboardTags();
            if (tags.contains("refresh_entity_crop") || tags.contains("refresh_entity_jukebox")
                    || tags.contains("refresh_entity_cake")) marker.remove();
        }
    }

    @EventHandler
    public void add(EntityAddToWorldEvent event) { track(event.getEntity()); }

    private void track(Entity entity) {
        if (entity instanceof ExperienceOrb orb && enabled.contains("homing-xp")
                && (enabled.contains("xp.include-death-xp") || orb.getSpawnReason() != ExperienceOrb.SpawnReason.PLAYER_DEATH)
                && !orb.getScoreboardTags().contains("refresh_disabledhoming")) {
            if (orb.getWorld().getEnvironment() == World.Environment.THE_END
                    && orb.getLocation().distanceSquared(new Location(orb.getWorld(), 0, 85, 0))
                    <= Math.pow(enabled.config.getDouble("xp.end-portal-exclusion"), 2)) return;
            orbs.add(orb);
        } else if (entity instanceof Trident trident && enabled.contains("loyalty-return")) {
            tridents.add(trident);
        }
    }

    @EventHandler
    public void remove(EntityRemoveFromWorldEvent event) {
        if (event.getEntity() instanceof ExperienceOrb orb) {
            orbs.remove(orb);
            restoreGravity(orb);
        }
        if (event.getEntity() instanceof Trident trident) tridents.remove(trident);
    }

    void tick() {
        tridents.removeIf(t -> {
            if (!t.isValid() || t.hasDealtDamage() || t.getLoyaltyLevel() == 0) return true;
            if (t.getY() <= t.getWorld().getMinHeight() + enabled.config.getInt("interactions.trident-height-above-minimum")
                    && t.getShooter() instanceof Player) {
                t.setHasDealtDamage(true);
                return true;
            }
            return false;
        });
        if (!orbs.isEmpty()) {
            // Resolve player positions once, even for large XP farms. Never scan the world's entities.
            List<Location> targets = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!p.isDead() && p.getGameMode() != GameMode.SPECTATOR) targets.add(p.getLocation());
            }
            for (ExperienceOrb orb : orbs) {
                if (!orb.isValid() || orb.getTicksLived() < enabled.delay) continue;
                if (!orbGravity.containsKey(orb)) {
                    orbGravity.put(orb, orb.hasGravity());
                    orb.setGravity(false);
                }
                // Native orb attraction can add motion even while gravity is disabled.
                orb.setVelocity(new Vector());
                Location from = orb.getLocation();
                Location closest = null;
                double distance = enabled.rangeSquared;
                for (Location target : targets) {
                    if (target.getWorld() != from.getWorld()) continue;
                    double d = from.distanceSquared(target);
                    if (d <= distance) {
                        distance = d;
                        closest = target;
                    }
                }
                if (closest == null) continue;
                boolean accelerated = orb.getTicksLived() >= enabled.accelerate;
                double speed = accelerated ? enabled.fastSpeed : enabled.speed;
                int steps = accelerated ? 4 : 2;
                // Refresh emitted two trail particles and moved in 0.3-block steps.
                for (int step = 0; step < steps; step++) {
                    if (enabled.particles > 0 && enabled.refreshTrail && step % (steps / 2) == 0)
                        from.getWorld().spawnParticle(Particle.DUST_COLOR_TRANSITION, from, 0, 0, 0, 0, 1, XP_TRAIL, true);
                    Vector direction = closest.toVector().subtract(from.toVector());
                    double remaining = direction.length();
                    if (remaining > 0 && speed > 0) {
                        Location next = from.clone().add(direction.multiply(Math.min(remaining, speed / steps) / remaining));
                        if (!orb.teleport(next)) break;
                        from = next;
                    }
                }
                if (enabled.particles > 0 && !enabled.refreshTrail && orb.getTicksLived() % enabled.particles == 0)
                    from.getWorld().spawnParticle(enabled.trail, from, 1, 0, 0, 0, 0);
            }
        }
        discs.entrySet().removeIf(entry -> {
            if (Bukkit.getCurrentTick() < entry.getValue()) return false;
            Block block = entry.getKey();
            if (!block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)
                    || !(block.getState() instanceof org.bukkit.block.Jukebox box) || !box.isPlaying()) return true;
            double range = Math.clamp(enabled.config.getDouble("interactions.jukebox-range"), 1, 128);
            for (Player p : block.getWorld().getNearbyPlayers(block.getLocation(), range)) p.stopSound(SoundCategory.MUSIC);
            int repeat = enabled.config.getInt("interactions.jukebox-repeat");
            entry.setValue(Bukkit.getCurrentTick() + repeat);
            return repeat <= 0;
        });
    }

    void quit(Player p) { sneaks.remove(p.getUniqueId()); }
    private void restoreGravity(ExperienceOrb orb) {
        Boolean gravity = orbGravity.remove(orb);
        if (gravity != null) orb.setGravity(gravity);
    }

    void close() {
        for (ExperienceOrb orb : List.copyOf(orbGravity.keySet())) restoreGravity(orb);
        orbs.clear(); tridents.clear(); discs.clear(); sneaks.clear();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void harvest(BlockBreakEvent event) {
        if (!enabled.contains("crop-xp") || event.getPlayer().getGameMode() != GameMode.SURVIVAL || !event.isDropItems()) return;
        Block block = event.getBlock();
        boolean grant = switch (block.getType()) {
            case WHEAT, POTATOES, CARROTS, BEETROOTS, COCOA, NETHER_WART ->
                    block.getBlockData() instanceof Ageable crop && crop.getAge() == crop.getMaximumAge();
            case PUMPKIN, MELON -> attached(block);
            default -> false;
        };
        if (grant && ThreadLocalRandom.current().nextDouble() < enabled.config.getDouble(
                "harvest.chances." + block.getType().name().toLowerCase(Locale.ROOT))) {
            event.setExpToDrop(event.getExpToDrop() + Math.clamp(enabled.config.getInt("harvest.amount"), 0, 1000));
        }
    }

    private boolean attached(Block fruit) {
        Material stem = fruit.getType() == Material.MELON ? Material.ATTACHED_MELON_STEM : Material.ATTACHED_PUMPKIN_STEM;
        for (BlockFace face : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
            Block neighbor = fruit.getRelative(face);
            if (neighbor.getType() == stem && neighbor.getBlockData() instanceof Directional direction
                    && direction.getFacing() == face.getOppositeFace()) return true;
        }
        return false;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void heartbeat(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player p) || !enabled.contains("low-health-heartbeat")) return;
        double hp = p.getHealth() - event.getFinalDamage();
        if (hp > 0 && hp <= enabled.config.getDouble("interactions.heartbeat-health") && event.getFinalDamage() > 0)
            enabled.play(p, "heartbeat");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void insert(PlayerInteractEvent event) {
        if (enabled.contains("jukebox-music") && event.getAction() == Action.RIGHT_CLICK_BLOCK
                && event.getClickedBlock() != null && event.getClickedBlock().getType() == Material.JUKEBOX
                && event.getMaterial().name().startsWith("MUSIC_DISC_")) discs.put(event.getClickedBlock(), Bukkit.getCurrentTick() + 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void place(EntityPlaceEvent event) {
        if ((enabled.contains("armor-stands") || enabled.contains("invisible-decorations"))
                && event.getEntity() instanceof ArmorStand stand && event.getPlayer() != null) {
            stand.addScoreboardTag(STAND);
            if (enabled.contains("armor-stands") && enabled.contains("interactions.give-arms")) stand.setArms(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void lever(BlockRedstoneEvent event) {
        if (!enabled.contains("armor-stands") || !enabled.contains("interactions.lever-poses") || event.getBlock().getType() != Material.LEVER
                || event.getNewCurrent() == event.getOldCurrent()) return;
        Location lever = event.getBlock().getLocation().add(.5, .5, .5);
        double range = Math.clamp(enabled.config.getDouble("interactions.lever-range"), 0, 16);
        lever.getWorld().getNearbyEntitiesByType(ArmorStand.class, lever, range).stream()
                .filter(s -> s.getScoreboardTags().contains(STAND) && s.getLocation().distanceSquared(lever) <= range * range)
                .min(Comparator.comparingDouble(s -> s.getLocation().distanceSquared(lever))).ifPresent(this::pose);
    }

    // Head, body, left/right arms, left/right legs in degrees. Preserve the original pose index.
    private static final int[][] POSES = {
            {}, {-15,0,0, 0,0,0, -20,41,0, -90,-5,0},
            {-14,0,0, 0,0,0, 18,0,-20, -103,65,10, 14,0,0, -2,0,0},
            {28,0,0, 0,0,0, -51,50,0, -40,-32,0},
            {14,0,0, 12,0,0, 0,0,0, 37,26,20, -15,0,0, 30,0,0},
            {8,-32,2, 16,-12,0, -83,0,10, -153,58,0, -39,0,0, 32,0,0},
            {-24,0,0, 0,0,0, -111,-20,-97, -85,30,-175},
            {-10,5,0, 0,0,0, -60,80,-145, 0,40,0, -8,0,2, 18,0,0},
            {0,0,0, 0,0,0, 0,-70,-120, 0,90,120, 0,0,-10, 0,0,10},
            {18,24,0, 0,0,0, -111,-85,0, -90,-26,0}, {}
    };

    private void pose(ArmorStand stand) {
        var key = new NamespacedKey("celeryutils", "pose");
        var type = org.bukkit.persistence.PersistentDataType.INTEGER;
        Integer index = stand.getPersistentDataContainer().get(key, type);
        if (index == null) {
            var old = Bukkit.getScoreboardManager().getMainScoreboard().getObjective("refresh_count");
            index = old == null ? 0 : Math.max(0, old.getScore(stand.getUniqueId().toString()).getScore() - 1);
        }
        index = index >= POSES.length - 1 ? 0 : index + 1;
        stand.getPersistentDataContainer().set(key, type, index);
        int[] pose = POSES[index];
        if (enabled.contains("interactions.give-arms")) stand.setArms(index != POSES.length - 1);
        stand.setHeadPose(angle(pose, 0));
        stand.setBodyPose(angle(pose, 3));
        stand.setLeftArmPose(angle(pose, 6));
        stand.setRightArmPose(angle(pose, 9));
        stand.setLeftLegPose(angle(pose, 12));
        stand.setRightLegPose(angle(pose, 15));
    }

    private EulerAngle angle(int[] values, int i) {
        return i >= values.length ? EulerAngle.ZERO : new EulerAngle(Math.toRadians(values[i]),
                Math.toRadians(values[i + 1]), Math.toRadians(values[i + 2]));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void splash(PotionSplashEvent event) {
        if (!enabled.contains("invisible-decorations")) return;
        PotionType type = event.getPotion().getPotionMeta().getBasePotionType();
        boolean hide = type == PotionType.INVISIBILITY || type == PotionType.LONG_INVISIBILITY;
        if (!hide && type != PotionType.WATER) return;
        Location hit = event.getPotion().getLocation();
        double range = Math.clamp(enabled.config.getDouble("interactions.splash-range"), 0, 16);
        boolean changed = false;
        for (Entity e : hit.getWorld().getNearbyEntities(hit, range, range, range)) {
            if (e.getLocation().distanceSquared(hit) > range * range || (!hide && !e.getScoreboardTags().contains(INVISIBLE))) continue;
            if (enabled.contains("interactions.stands") && e instanceof ArmorStand stand && !stand.isMarker()
                    && stand.isVisible() == hide && stand.getScoreboardTags().contains(STAND)) stand.setVisible(!hide);
            else if (enabled.contains("interactions.item-frames") && e instanceof ItemFrame frame
                    && frame.isVisible() == hide && !frame.isFixed()) frame.setVisible(!hide);
            else continue;
            changed = true;
            if (hide) e.addScoreboardTag(INVISIBLE);
            else e.removeScoreboardTag(INVISIBLE);
        }
        if (!changed || !hide) return;
        // A decoration use must not also apply the potion effect to players.
        event.setCancelled(true);
        if (!(event.getPotion().getShooter() instanceof Player p) || p.getGameMode() == GameMode.CREATIVE) return;
        ItemStack potion = event.getPotion().getItem().asOne();
        var meta = potion.getItemMeta();
        int maximum = Math.clamp(enabled.config.getInt("interactions.invisibility-uses"), 1, 100);
        Integer uses = meta.getPersistentDataContainer().get(USES, PersistentDataType.INTEGER);
        if (uses == null && meta.hasLore()) {
            // Vanilla Refresh wrote the remaining charges into the first lore line.
            String line = PlainTextComponentSerializer.plainText().serialize(meta.lore().getFirst());
            if (line.matches("Uses left: [0-9]{1,3}")) uses = Integer.parseInt(line.substring(11));
        }
        int remaining = Math.min(maximum, uses == null ? maximum : uses) - 1;
        if (remaining <= 0) return;
        meta.getPersistentDataContainer().set(USES, PersistentDataType.INTEGER, remaining);
        meta.lore(List.of(enabled.message("potion-uses", "uses", remaining)));
        potion.setItemMeta(meta);
        hit.getWorld().dropItem(hit, potion);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void sneak(PlayerToggleSneakEvent event) {
        if (!enabled.contains("wearable-banners") || !event.isSneaking()) return;
        Player p = event.getPlayer();
        if (p.getGameMode() == GameMode.SPECTATOR || p.getInventory().getHelmet() != null) return;
        ItemStack hand = p.getInventory().getItemInMainHand();
        String name = hand.getType().name();
        if (!(enabled.contains("interactions.allow-banners") && name.endsWith("_BANNER"))
                && !enabled.wearable.contains(hand.getType())) return;
        int tick = Bukkit.getCurrentTick();
        Sneaks old = sneaks.get(p.getUniqueId());
        if (old == null || tick - old.start() > enabled.config.getInt("interactions.sneak-window")) old = new Sneaks(tick, 0);
        if (old.count() + 1 < enabled.config.getInt("interactions.sneak-count")) {
            sneaks.put(p.getUniqueId(), new Sneaks(old.start(), old.count() + 1));
        } else {
            sneaks.remove(p.getUniqueId());
            p.getInventory().setHelmet(hand.asOne());
            hand.subtract();
            enabled.play(p, "equip");
        }
    }
}

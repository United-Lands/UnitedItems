package org.unitedlands.items.customitems.armours;

import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.object.Nation;
import com.palmergames.bukkit.towny.object.Town;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.*;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BannerMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.unitedlands.UnitedLib;
import org.unitedlands.items.UnitedItems;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.bukkit.Bukkit.getPlayer;
import static org.bukkit.Bukkit.getScheduler;

public class NutcrackerArmour extends CustomArmour implements Listener {

    private static final String CONFIG = "items.nutcracker-armour.";
    private static final Particle.DustOptions RING_RED = new Particle.DustOptions(Color.fromRGB(200, 30, 40), 1.6f);
    private static final Particle.DustOptions RING_GOLD = new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.6f);
    private static final EquipmentSlot[] STAND_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
            EquipmentSlot.FEET, EquipmentSlot.HAND, EquipmentSlot.OFF_HAND
    };

    private final Plugin plugin;
    private final NamespacedKey coloursKey;

    private final Map<UUID, Long> lastSneakPress = new HashMap<>();
    private final Map<UUID, Long> crownReadyAt = new HashMap<>();
    private final Map<UUID, Long> coloursReadyAt = new HashMap<>();

    private final Map<UUID, Crown> crowns = new HashMap<>();
    private final Map<UUID, Colours> colours = new HashMap<>();
    private final Map<UUID, UUID> crownedTargets = new HashMap<>();

    private static final class Crown {
        final LivingEntity target;
        final long expiresAt;
        ItemDisplay display;
        BukkitTask task;

        Crown(LivingEntity target, long expiresAt) {
            this.target = target;
            this.expiresAt = expiresAt;
        }
    }

    private static final class Colours {
        final ArmorStand stand;
        final Location centre;
        final long expiresAt;
        ItemDisplay display;
        int hits;
        BukkitTask task;

        Colours(ArmorStand stand, Location centre, long expiresAt) {
            this.stand = stand;
            this.centre = centre;
            this.expiresAt = expiresAt;
        }
    }

    public NutcrackerArmour(Plugin plugin) {
        this.plugin = plugin;
        this.coloursKey = new NamespacedKey(plugin, "nutcracker_colours");
    }

    // +---------------------------------------+
    // |                Trigger                |
    // +---------------------------------------+

    @Override
    public void handleToggleSneak(Player player, PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) return;

        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long previous = lastSneakPress.put(id, now);
        if (previous == null || now - previous > cfgLong("double-tap-window-ms")) return;
        lastSneakPress.remove(id);

        LivingEntity target = findRatKing(player);
        if (target != null) {
            crownRatKing(player, target, now);
        } else {
            raiseColours(player, now);
        }
    }

    // +---------------------------------------+
    // |          Crown the Rat King           |
    // +---------------------------------------+

    private LivingEntity findRatKing(Player captain) {
        Entity looked = captain.getTargetEntity(cfgInt("crown.range"));
        if (!(looked instanceof LivingEntity target) || !target.isValid() || target instanceof ArmorStand) {
            return null;
        }

        if (target instanceof Player player) {
            return isRegiment(captain, player) ? null : target;
        }

        // Hostile mobs only - passive mobs can't be crowned.
        return target instanceof Enemy ? target : null;
    }

    private void crownRatKing(Player captain, LivingEntity target, long now) {
        UUID captainId = captain.getUniqueId();
        if (onCooldown(captain, crownReadyAt, now, "nutcracker-crown-cooldown"))
            return;
        if (crownedTargets.containsKey(target.getUniqueId())) {
            actionBar(captain, "nutcracker-already-crowned", null);
            return;
        }

        endCrown(captainId);

        Crown crown = new Crown(target, now + cfgLong("crown.duration") * 1000L);
        crown.display = spawnCrownDisplay(target);
        crowns.put(captainId, crown);
        crownedTargets.put(target.getUniqueId(), captainId);
        crown.task = getScheduler().runTaskTimer(plugin, () -> tickCrown(captainId, crown), 0L, 4L);

        startCooldown(captain, crownReadyAt, now, cfgLong("crown.cooldown"), captain.getInventory().getHelmet());

        actionBar(captain, "nutcracker-crowned", target.getName());
        if (target instanceof Player crowned) {
            actionBar(crowned, "nutcracker-crowned-target", captain.getName());
        }
        target.getWorld().playSound(target.getLocation(), Sound.ENTITY_SILVERFISH_AMBIENT, 1f, 1.6f);
        target.getWorld().playSound(target.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 1f, 1.2f);
    }

    private void tickCrown(UUID captainId, Crown crown) {
        LivingEntity target = crown.target;
        if (System.currentTimeMillis() >= crown.expiresAt || !target.isValid() || target.isDead()) {
            endCrown(captainId);
            return;
        }

        crown.display.teleport(crownLocation(target));
    }

    private ItemDisplay spawnCrownDisplay(LivingEntity target) {
        ItemStack hat = createItem(plugin.getConfig().getString(CONFIG + "crown.item"));
        return target.getWorld().spawn(crownLocation(target), ItemDisplay.class, d -> {
            d.setItemStack(hat);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.HEAD);
            d.setPersistent(false);
            d.setTeleportDuration(4);
        });
    }

    private Location crownLocation(LivingEntity target) {
        Location location = target.getLocation().add(0, target.getHeight() + cfgDouble("crown.height-offset"), 0);
        location.setPitch(0);
        return location;
    }

    private void endCrown(UUID captainId) {
        Crown crown = crowns.remove(captainId);
        if (crown == null) return;
        crownedTargets.remove(crown.target.getUniqueId());
        if (crown.task != null) crown.task.cancel();
        if (crown.display != null) crown.display.remove();
    }

    // Any death while crowned resets both of the Captain's cooldowns.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRatKingDeath(EntityDeathEvent event) {
        LivingEntity dead = event.getEntity();
        UUID captainId = crownedTargets.get(dead.getUniqueId());
        if (captainId == null) return;
        endCrown(captainId);

        Player captain = getPlayer(captainId);
        if (captain == null) return;

        crownReadyAt.remove(captainId);
        coloursReadyAt.remove(captainId);
        clearItemCooldown(captain, captain.getInventory().getHelmet());
        clearItemCooldown(captain, captain.getInventory().getChestplate());

        Location at = dead.getLocation().add(0, dead.getHeight(), 0);
        at.getWorld().spawnParticle(Particle.DUST, at, 30, 0.4, 0.3, 0.4, 0, RING_GOLD);
        at.getWorld().playSound(at, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1f, 1f);
        actionBar(captain, "nutcracker-rat-king-slain", dead.getName());
    }

    // +---------------------------------------+
    // |         Raise the Toy Colours         |
    // +---------------------------------------+

    private ItemStack createToyColours() {
        ItemStack banner = new ItemStack(Material.RED_BANNER);
        BannerMeta meta = (BannerMeta) banner.getItemMeta();
        meta.addPattern(new Pattern(DyeColor.BLACK, PatternType.STRIPE_BOTTOM));
        meta.addPattern(new Pattern(DyeColor.YELLOW, PatternType.TRIANGLES_TOP));
        meta.addPattern(new Pattern(DyeColor.YELLOW, PatternType.RHOMBUS));
        meta.addPattern(new Pattern(DyeColor.RED, PatternType.CIRCLE));
        meta.addPattern(new Pattern(DyeColor.YELLOW, PatternType.BORDER));
        banner.setItemMeta(meta);
        return banner;
    }

    private void raiseColours(Player captain, long now) {
        UUID captainId = captain.getUniqueId();
        if (onCooldown(captain, coloursReadyAt, now, "nutcracker-colours-cooldown")) return;
        lowerColours(captainId, null);

        Location centre = captain.getLocation().getBlock().getLocation().add(0.5, 0, 0.5);
        centre.setYaw(captain.getLocation().getYaw());

        ArmorStand stand = centre.getWorld().spawn(centre, ArmorStand.class, s -> {
            s.setInvisible(true);
            s.setGravity(false);
            s.setBasePlate(false);
            s.setSilent(true);
            s.setCanPickupItems(false);
            s.setPersistent(false);
            for (EquipmentSlot slot : STAND_SLOTS) {
                s.addEquipmentLock(slot, ArmorStand.LockType.ADDING_OR_CHANGING);
                s.addEquipmentLock(slot, ArmorStand.LockType.REMOVING_OR_CHANGING);
            }
            s.getPersistentDataContainer().set(coloursKey, PersistentDataType.STRING, captainId.toString());
        });

        ItemStack banner = createToyColours();
        ItemDisplay display = centre.getWorld().spawn(centre, ItemDisplay.class, d -> {
            d.setItemStack(banner);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.HEAD);
            d.setPersistent(false);
        });

        Colours raised = new Colours(stand, centre, now + cfgLong("toy-colours.duration") * 1000L);
        raised.display = display;
        colours.put(captainId, raised);
        raised.task = getScheduler().runTaskTimer(plugin, () -> tickColours(captainId, raised), 0L, 5L);

        startCooldown(captain, coloursReadyAt, now, cfgLong("toy-colours.cooldown"), captain.getInventory().getChestplate());

        actionBar(captain, "nutcracker-colours-raised", null);
        centre.getWorld().playSound(centre, Sound.ITEM_ARMOR_EQUIP_LEATHER, 1f, 1f);
        centre.getWorld().playSound(centre, Sound.BLOCK_NOTE_BLOCK_BELL, 1f, 0.8f);
    }

    private void tickColours(UUID captainId, Colours raised) {
        if (System.currentTimeMillis() >= raised.expiresAt) {
            lowerColours(captainId, "nutcracker-colours-expired");
            return;
        }
        if (!raised.stand.isValid()) { // e.g. its chunk unloaded.
            lowerColours(captainId, null);
            return;
        }

        // Mark the edge of the zone in red and gold.
        double radius = cfgDouble("toy-colours.radius");
        int points = (int) Math.ceil(Math.PI * 2 * radius * 2);
        for (int i = 0; i < points; i++) {
            double angle = Math.PI * 2 * i / points;
            Location point = raised.centre.clone().add(Math.cos(angle) * radius, 0.3, Math.sin(angle) * radius);
            // force = true: shown even to players with reduced particle settings, since the zone matters in fights.
            raised.centre.getWorld().spawnParticle(Particle.DUST, point, 1, 0, 0, 0, 0, (i / 2) % 2 == 0 ? RING_RED : RING_GOLD, true);
        }
    }

    private void lowerColours(UUID captainId, String messageKey) {
        Colours raised = colours.remove(captainId);
        if (raised == null) return;
        if (raised.task != null) raised.task.cancel();

        Location at = raised.stand.getLocation();
        raised.stand.remove();
        if (raised.display != null) raised.display.remove();
        at.getWorld().playSound(at, Sound.BLOCK_WOOD_BREAK, 1f, 0.8f);

        Player captain = Bukkit.getPlayer(captainId);
        if (captain != null && messageKey != null) actionBar(captain, messageKey, null);
    }

    // The banner never takes real damage, hits from enemy players are counted instead.
    @EventHandler(priority = EventPriority.LOWEST)
    public void onColoursHit(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof ArmorStand stand))
            return;
        String owner = stand.getPersistentDataContainer().get(coloursKey, PersistentDataType.STRING);
        if (owner == null)
            return;
        event.setCancelled(true);

        if (!(event instanceof EntityDamageByEntityEvent byEntity))
            return;
        if (byEntity.getDamager() instanceof AbstractWindCharge)
            return;
        Player attacker = resolvePlayer(byEntity.getDamager());
        if (attacker == null)
            return;

        UUID captainId = UUID.fromString(owner);
        Colours raised = colours.get(captainId);
        Player captain = Bukkit.getPlayer(captainId);
        if (raised == null || captain == null || !raised.stand.getUniqueId().equals(stand.getUniqueId()))
            return;
        // Friendlies can't knock their own banner down.
        if (isRegiment(captain, attacker))
            return;

        raised.hits++;
        stand.getWorld().playSound(stand.getLocation(), Sound.BLOCK_WOOD_HIT, 1f, 1f);
        if (raised.hits >= cfgInt("toy-colours.hits-to-destroy")) {
            lowerColours(captainId, "nutcracker-colours-destroyed");
        }
    }

    // +---------------------------------------+
    // |        Helpers/Common Methods         |
    // +---------------------------------------+

    private ItemStack createItem(String id) {
        try {
            ItemStack item = UnitedLib.getInstance().getItemFactory().getItemStack(id, 1);
            if (item != null) return item;
            Material material = Material.matchMaterial(id);
            if (material != null) return new ItemStack(material);
        } catch (Exception ignored) {}
        return new ItemStack(Material.GOLDEN_HELMET);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Entity damager = event.getDamager();
        if (damager instanceof AbstractWindCharge) return; // PvP rule: never alter wind charges.
        if (!(event.getEntity() instanceof LivingEntity victim) || victim instanceof ArmorStand) return;

        double multiplier = 1.0;

        // Crown the Rat King: the Captain's nearby regiment hits the crowned target harder.
        UUID crownedBy = crownedTargets.get(victim.getUniqueId());
        if (crownedBy != null) {
            Player captain = Bukkit.getPlayer(crownedBy);
            Player attacker = resolvePlayer(damager);
            if (captain != null && attacker != null && isNearbyRegiment(captain, attacker)) {
                double bonus = cfgDouble("crown.damage-bonus");
                if (isInsideRegimentColours(captain, victim.getLocation())) {
                    bonus += cfgDouble("crown.colours-bonus");
                }
                multiplier *= 1.0 + bonus;
            }
        }

        // Raise the Toy Colours: friendlies in the zone take less damage from mobs and enemy players.
        if (victim instanceof Player defender && !colours.isEmpty()
                && isHostileTo(defender, damager)
                && isInsideRegimentColours(defender, defender.getLocation())) {
            multiplier *= 1.0 - cfgDouble("toy-colours.damage-reduction");
        }

        if (multiplier != 1.0) {
            event.setDamage(event.getDamage() * multiplier);
        }
    }

    @Override
    public void handleSetUnequipped(Player player) {
        clearAbilities(player.getUniqueId());
    }

    @Override
    public void handleDeath(Player player) {
        clearAbilities(player.getUniqueId());
    }

    @Override
    public void shutdown() {
        for (UUID id : new ArrayList<>(crowns.keySet())) endCrown(id);
        for (UUID id : new ArrayList<>(colours.keySet())) lowerColours(id, null);
    }

    // Cooldowns are kept on purpose, so taking the armour off and on doesn't reset them.
    private void clearAbilities(UUID captainId) {
        endCrown(captainId);
        lowerColours(captainId, null);
        lastSneakPress.remove(captainId);
    }

    // Check for same player, same town, or same nation.
    private boolean isRegiment(Player captain, Player other) {
        if (captain.equals(other)) return true;
        Town captainTown = TownyAPI.getInstance().getTown(captain);
        Town otherTown = TownyAPI.getInstance().getTown(other);
        if (captainTown == null || otherTown == null) return false;
        if (captainTown.equals(otherTown)) return true;
        Nation captainNation = captainTown.getNationOrNull();
        return captainNation != null && captainNation.equals(otherTown.getNationOrNull());
    }

    private boolean isNearbyRegiment(Player captain, Player other) {
        if (captain.equals(other)) return true;
        double radius = cfgDouble("regiment-radius");
        return captain.getWorld() == other.getWorld()
                && captain.getLocation().distanceSquared(other.getLocation()) <= radius * radius
                && isRegiment(captain, other);
    }

    private boolean isInsideRegimentColours(Player member, Location location) {
        double radius = cfgDouble("toy-colours.radius");
        for (Map.Entry<UUID, Colours> entry : colours.entrySet()) {
            Location centre = entry.getValue().centre;
            if (centre.getWorld() != location.getWorld()) continue;
            if (centre.distanceSquared(location) > radius * radius) continue;
            Player owner = Bukkit.getPlayer(entry.getKey());
            if (owner != null && isRegiment(owner, member)) return true;
        }
        return false;
    }

    // Mobs and players outside the defender's town/nation.
    private boolean isHostileTo(Player defender, Entity damager) {
        Entity source = resolveSource(damager);
        if (source instanceof Player attacker) return !isRegiment(defender, attacker);
        return source instanceof LivingEntity;
    }

    private Player resolvePlayer(Entity damager) {
        return resolveSource(damager) instanceof Player player ? player : null;
    }

    private Entity resolveSource(Entity damager) {
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) return shooter;
        if (damager instanceof TNTPrimed tnt && tnt.getSource() != null) return tnt.getSource();
        return damager;
    }
    private boolean onCooldown(Player player, Map<UUID, Long> readyAt, long now, String messageKey) {
        long remaining = readyAt.getOrDefault(player.getUniqueId(), 0L) - now;
        if (remaining <= 0) return false;
        actionBar(player, messageKey, String.valueOf((remaining + 999) / 1000));
        return true;
    }

    private void startCooldown(Player player, Map<UUID, Long> readyAt, long now, long seconds, ItemStack display) {
        readyAt.put(player.getUniqueId(), now + seconds * 1000L);
        if (display != null && !display.getType().isAir()) {
            player.setCooldown(display, (int) (seconds * 20));
        }
    }

    private void clearItemCooldown(Player player, ItemStack item) {
        if (item != null && !item.getType().isAir()) player.setCooldown(item, 0);
    }

    private void actionBar(Player player, String key, String value) {
        String text = UnitedItems.getMessageProvider().get("messages." + key);
        if (text == null || text.isEmpty()) return;
        player.sendActionBar(MiniMessage.miniMessage().deserialize(text,
                Placeholder.unparsed("value", value == null ? "" : value)));
    }

    private int cfgInt(String path) {
        return plugin.getConfig().getInt(CONFIG + path);
    }

    private long cfgLong(String path) {
        return plugin.getConfig().getLong(CONFIG + path);
    }

    private double cfgDouble(String path) {
        return plugin.getConfig().getDouble(CONFIG + path);
    }
}

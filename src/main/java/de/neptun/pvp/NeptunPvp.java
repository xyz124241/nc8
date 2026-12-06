package de.neptun.pvp;

import de.neptun.core.Module;
import de.neptun.core.NeptunCore;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.BoundingBox;

/**
 * Einfaches PvP-Modul: /duel, /party und /pvpadmin.
 * Nach jedem Kill: echter Tod, Inventar von allen Beteiligten leeren, nach 5 s zum Spawn, Arena zuruecksetzen.
 */
public final class NeptunPvp extends Module implements Listener, TabCompleter {
   private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
   private static final String PREFIX = "&8[&bPvP&8] &f";

   private final Map<String, Area> areas = new LinkedHashMap<>();
   private final Map<UUID, Party> parties = new HashMap<>();
   private final Map<UUID, Invite> duelInvites = new HashMap<>();
   private final Map<UUID, Party> partyInvites = new HashMap<>();
   private final List<Round> rounds = new ArrayList<>();
   private final Map<UUID, Location> deathLoc = new HashMap<>();
   private final Map<UUID, Location[]> selection = new HashMap<>();
   private final Set<UUID> exitOnJoin = new HashSet<>();

   public NeptunPvp(NeptunCore host) {
      super(host, "pvp");
   }

   @Override
   public String[] commands() {
      return new String[]{"duel", "party", "pvpadmin"};
   }

   @Override
   public void onEnable() {
      this.saveDefaultConfig();
      this.loadAreas();
      this.getServer().getPluginManager().registerEvents(this, this.host());
      this.getLogger().info("[pvp] aktiv. Bereiche: " + this.areas.size());
   }

   // ------------------------------------------------------------------
   // Datentypen
   // ------------------------------------------------------------------

   private static final class Party {
      UUID leader;
      final Set<UUID> members = new HashSet<>();
   }

   private static final class Invite {
      final UUID from;
      final boolean party;
      final long time = System.currentTimeMillis();

      Invite(UUID from, boolean party) {
         this.from = from;
         this.party = party;
      }
   }

   private static final class Round {
      final Set<UUID> a = new HashSet<>();
      final Set<UUID> b = new HashSet<>();
      final Set<UUID> dead = new HashSet<>();
      final Map<UUID, GameMode> modes = new HashMap<>();
      Area area;
      boolean ended;
      boolean party;

      boolean has(UUID id) {
         return this.a.contains(id) || this.b.contains(id);
      }

      boolean teamDead(Set<UUID> team) {
         return this.dead.containsAll(team);
      }
   }

   private static final class Area {
      String name;
      String world;
      int x1;
      int y1;
      int z1;
      int x2;
      int y2;
      int z2;
      int[] idx;
      BlockData[] palette;
      Location spawn1;
      Location spawn2;
      boolean busy;

      int dx() {
         return this.x2 - this.x1 + 1;
      }

      int dy() {
         return this.y2 - this.y1 + 1;
      }

      int dz() {
         return this.z2 - this.z1 + 1;
      }

      boolean contains(Location l) {
         return l.getWorld() != null
            && l.getWorld().getName().equals(this.world)
            && l.getBlockX() >= this.x1 && l.getBlockX() <= this.x2
            && l.getBlockY() >= this.y1 && l.getBlockY() <= this.y2
            && l.getBlockZ() >= this.z1 && l.getBlockZ() <= this.z2;
      }
   }

   // ------------------------------------------------------------------
   // Hilfsfunktionen
   // ------------------------------------------------------------------

   private void msg(CommandSender to, String text) {
      to.sendMessage(LEGACY.deserialize(PREFIX + text));
   }

   private void msg(UUID id, String text) {
      Player p = Bukkit.getPlayer(id);
      if (p != null) {
         this.msg(p, text);
      }
   }

   private static boolean isAdmin(CommandSender s) {
      return s.isOp() || s.hasPermission("neptun.pvp.admin");
   }

   private Round roundOf(UUID id) {
      for (Round r : this.rounds) {
         if (r.has(id)) {
            return r;
         }
      }
      return null;
   }

   private Party partyOf(UUID id) {
      return this.parties.get(id);
   }

   private Location spawn() {
      String w = this.getConfig().getString("spawn.world");
      World world = w == null ? null : Bukkit.getWorld(w);
      if (world == null) {
         return Bukkit.getWorlds().get(0).getSpawnLocation();
      }
      return new Location(
         world,
         this.getConfig().getDouble("spawn.x"),
         this.getConfig().getDouble("spawn.y"),
         this.getConfig().getDouble("spawn.z"),
         (float) this.getConfig().getDouble("spawn.yaw"),
         (float) this.getConfig().getDouble("spawn.pitch")
      );
   }

   private boolean everywhere(World w) {
      if (!this.host().features().allowed("pvp", w)) {
         return false;
      }
      if (!this.getConfig().getBoolean("scope.everywhere.enabled", true)) {
         return false;
      }
      List<String> worlds = this.getConfig().getStringList("scope.everywhere.worlds");
      for (String s : worlds) {
         if (s.equals("*") || s.equalsIgnoreCase(w.getName())) {
            return true;
         }
      }
      return false;
   }

   private Area areaAt(Location l) {
      for (Area a : this.areas.values()) {
         if (a.idx != null && a.contains(l)) {
            return a;
         }
      }
      return null;
   }

   private static String locToString(Location l) {
      return l.getWorld().getName() + "," + l.getX() + "," + l.getY() + "," + l.getZ() + "," + l.getYaw() + "," + l.getPitch();
   }

   private static Location locFromString(String s) {
      if (s == null) {
         return null;
      }
      String[] p = s.split(",");
      World w = Bukkit.getWorld(p[0]);
      if (w == null || p.length < 6) {
         return null;
      }
      return new Location(w, Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]), Float.parseFloat(p[4]), Float.parseFloat(p[5]));
   }

   // ------------------------------------------------------------------
   // Kill-Regel: echter Tod, Inventar leeren, Teleport, Reset
   // ------------------------------------------------------------------

   @EventHandler(priority = EventPriority.HIGH)
   public void onDeath(PlayerDeathEvent e) {
      Player victim = e.getEntity();
      Player killer = victim.getKiller();
      Round r = this.roundOf(victim.getUniqueId());
      if (r != null && r.ended) {
         this.realDeath(e, victim);
         return;
      }
      if (r == null) {
         if (killer == null || killer.equals(victim) || !this.everywhere(victim.getWorld()) || this.roundOf(killer.getUniqueId()) != null) {
            return;
         }
         r = new Round();
         r.a.add(killer.getUniqueId());
         r.b.add(victim.getUniqueId());
         r.area = this.areaAt(victim.getLocation());
         r.modes.put(killer.getUniqueId(), killer.getGameMode());
         r.modes.put(victim.getUniqueId(), victim.getGameMode());
         this.rounds.add(r);
      }
      r.dead.add(victim.getUniqueId());
      this.deathLoc.put(victim.getUniqueId(), victim.getLocation());
      this.realDeath(e, victim);
      if (r.teamDead(r.a) || r.teamDead(r.b)) {
         this.finish(r, victim);
      }
   }

   /** Der Spieler stirbt wirklich, es droppt nichts. */
   private void realDeath(PlayerDeathEvent e, Player victim) {
      e.setKeepInventory(false);
      e.getDrops().clear();
      e.setDroppedExp(0);
      e.setKeepLevel(false);
      if (this.getConfig().getBoolean("auto-respawn", true)) {
         Bukkit.getScheduler().runTaskLater(this.host(), () -> {
            if (victim.isOnline() && victim.isDead()) {
               victim.spigot().respawn();
            }
         }, 3L);
      }
   }

   @EventHandler
   public void onRespawn(PlayerRespawnEvent e) {
      Player p = e.getPlayer();
      Location loc = this.deathLoc.get(p.getUniqueId());
      Round r = this.roundOf(p.getUniqueId());
      if (loc != null && r != null) {
         e.setRespawnLocation(loc);
         Bukkit.getScheduler().runTaskLater(this.host(), () -> {
            if (p.isOnline() && this.roundOf(p.getUniqueId()) != null) {
               p.setGameMode(GameMode.SPECTATOR);
            }
         }, 1L);
      }
   }

   private void finish(Round r, Player lastDead) {
      r.ended = true;
      Set<UUID> all = new HashSet<>(r.a);
      all.addAll(r.b);
      Set<UUID> winners = r.teamDead(r.a) ? r.b : r.a;
      StringBuilder names = new StringBuilder();
      for (UUID id : winners) {
         if (names.length() > 0) {
            names.append(", ");
         }
         names.append(Bukkit.getOfflinePlayer(id).getName());
      }
      int delay = Math.max(1, this.getConfig().getInt("exit-delay-seconds", 5));
      for (UUID id : all) {
         Player p = Bukkit.getPlayer(id);
         if (p == null) {
            continue;
         }
         this.msg(p, "&b" + names + " &fhat gewonnen. Inventar geleert, Teleport zum Spawn in &b" + delay + " &fSekunden.");
         if (!r.dead.contains(id)) {
            p.getInventory().clear();
            p.setItemOnCursor(null);
            p.setInvulnerable(true);
         }
      }
      if (r.area != null) {
         r.area.busy = true;
      }
      Bukkit.getScheduler().runTaskLater(this.host(), () -> this.exit(r, all), delay * 20L);
   }

   private void exit(Round r, Set<UUID> all) {
      Location spawn = this.spawn();
      for (UUID id : all) {
         Player p = Bukkit.getPlayer(id);
         this.deathLoc.remove(id);
         if (p == null) {
            this.exitOnJoin.add(id);
            continue;
         }
         if (p.isDead()) {
            p.spigot().respawn();
         }
         GameMode gm = r.modes.getOrDefault(id, GameMode.SURVIVAL);
         p.setGameMode(gm == GameMode.SPECTATOR ? GameMode.SURVIVAL : gm);
         p.setInvulnerable(false);
         this.fullReset(p);
         p.teleport(spawn);
      }
      this.rounds.remove(r);
      if (r.area != null) {
         this.resetArea(r.area, null);
      }
   }

   private void fullReset(Player p) {
      p.closeInventory();
      p.getInventory().clear();
      p.setItemOnCursor(null);
      for (PotionEffect pe : new ArrayList<>(p.getActivePotionEffects())) {
         p.removePotionEffect(pe.getType());
      }
      p.setFireTicks(0);
      p.setFallDistance(0f);
      p.setHealth(20.0);
      p.setFoodLevel(20);
      p.setSaturation(20f);
   }

   @EventHandler
   public void onQuit(PlayerQuitEvent e) {
      Player p = e.getPlayer();
      UUID id = p.getUniqueId();
      this.duelInvites.remove(id);
      this.partyInvites.remove(id);
      Round r = this.roundOf(id);
      if (r != null && !r.ended) {
         p.getInventory().clear();
         r.dead.add(id);
         this.exitOnJoin.add(id);
         if (r.teamDead(r.a) || r.teamDead(r.b)) {
            this.finish(r, p);
         }
      } else if (r != null) {
         this.exitOnJoin.add(id);
      }
      Party party = this.partyOf(id);
      if (party != null) {
         this.leaveParty(id);
      }
   }

   @EventHandler
   public void onJoin(PlayerJoinEvent e) {
      Player p = e.getPlayer();
      if (this.exitOnJoin.remove(p.getUniqueId())) {
         Bukkit.getScheduler().runTaskLater(this.host(), () -> {
            if (p.isOnline()) {
               p.setGameMode(GameMode.SURVIVAL);
               p.setInvulnerable(false);
               this.fullReset(p);
               p.teleport(this.spawn());
            }
         }, 5L);
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onDamage(EntityDamageByEntityEvent e) {
      if (!(e.getEntity() instanceof Player victim)) {
         return;
      }
      Player attacker = null;
      if (e.getDamager() instanceof Player p) {
         attacker = p;
      } else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player p) {
         attacker = p;
      }
      if (attacker == null || attacker.equals(victim)) {
         return;
      }
      Round rv = this.roundOf(victim.getUniqueId());
      Round ra = this.roundOf(attacker.getUniqueId());
      if (rv != null || ra != null) {
         boolean ok = rv != null && rv == ra && !rv.ended
            && (rv.a.contains(victim.getUniqueId()) != rv.a.contains(attacker.getUniqueId()))
            && !rv.dead.contains(victim.getUniqueId());
         if (!ok) {
            e.setCancelled(true);
         }
         return;
      }
      Party pa = this.partyOf(attacker.getUniqueId());
      if (pa != null && pa == this.partyOf(victim.getUniqueId())) {
         e.setCancelled(true);
      }
   }

   // ------------------------------------------------------------------
   // Bereiche (Map-Reset)
   // ------------------------------------------------------------------

   private File areaDir() {
      File d = new File(this.getDataFolder(), "areas");
      d.mkdirs();
      return d;
   }

   private void loadAreas() {
      File f = new File(this.getDataFolder(), "areas.yml");
      if (!f.exists()) {
         return;
      }
      YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
      for (String name : y.getKeys(false)) {
         Area a = new Area();
         a.name = name;
         a.world = y.getString(name + ".world");
         a.x1 = y.getInt(name + ".x1");
         a.y1 = y.getInt(name + ".y1");
         a.z1 = y.getInt(name + ".z1");
         a.x2 = y.getInt(name + ".x2");
         a.y2 = y.getInt(name + ".y2");
         a.z2 = y.getInt(name + ".z2");
         try {
            a.spawn1 = locFromString(y.getString(name + ".spawn1"));
            a.spawn2 = locFromString(y.getString(name + ".spawn2"));
         } catch (RuntimeException ex) {
            this.getLogger().warning("[pvp] Spawn von " + name + " ungueltig.");
         }
         File bin = new File(this.areaDir(), name + ".bin");
         if (bin.exists()) {
            try (InputStream in = Files.newInputStream(bin.toPath()); DataInputStream d = new DataInputStream(new GZIPInputStream(in))) {
               int n = d.readInt();
               BlockData[] pal = new BlockData[n];
               for (int i = 0; i < n; i++) {
                  pal[i] = Bukkit.createBlockData(d.readUTF());
               }
               int len = d.readInt();
               int[] idx = new int[len];
               for (int i = 0; i < len; i++) {
                  idx[i] = d.readInt();
               }
               a.palette = pal;
               a.idx = idx;
            } catch (IOException | RuntimeException ex) {
               this.getLogger().warning("[pvp] Snapshot von " + name + " konnte nicht gelesen werden: " + ex.getMessage());
            }
         }
         this.areas.put(name, a);
      }
   }

   private void saveAreaMeta() {
      YamlConfiguration y = new YamlConfiguration();
      for (Area a : this.areas.values()) {
         y.set(a.name + ".world", a.world);
         y.set(a.name + ".x1", a.x1);
         y.set(a.name + ".y1", a.y1);
         y.set(a.name + ".z1", a.z1);
         y.set(a.name + ".x2", a.x2);
         y.set(a.name + ".y2", a.y2);
         y.set(a.name + ".z2", a.z2);
         y.set(a.name + ".spawn1", a.spawn1 == null ? null : locToString(a.spawn1));
         y.set(a.name + ".spawn2", a.spawn2 == null ? null : locToString(a.spawn2));
      }
      try {
         y.save(new File(this.getDataFolder(), "areas.yml"));
      } catch (IOException ex) {
         this.getLogger().warning("[pvp] areas.yml konnte nicht gespeichert werden: " + ex.getMessage());
      }
   }

   private void saveSnapshot(Area a) {
      File bin = new File(this.areaDir(), a.name + ".bin");
      try (OutputStream out = Files.newOutputStream(bin.toPath()); DataOutputStream d = new DataOutputStream(new GZIPOutputStream(out))) {
         d.writeInt(a.palette.length);
         for (BlockData bd : a.palette) {
            d.writeUTF(bd.getAsString());
         }
         d.writeInt(a.idx.length);
         for (int v : a.idx) {
            d.writeInt(v);
         }
      } catch (IOException ex) {
         this.getLogger().warning("[pvp] Snapshot konnte nicht gespeichert werden: " + ex.getMessage());
      }
   }

   /** Speichert den aktuellen Zustand des Bereichs als Vorlage fuer spaetere Resets. */
   private String snapshot(Area a) {
      World w = Bukkit.getWorld(a.world);
      if (w == null) {
         return "Welt " + a.world + " ist nicht geladen.";
      }
      long total = (long) a.dx() * a.dy() * a.dz();
      if (total > this.getConfig().getInt("area.max-blocks", 2000000)) {
         return "Bereich zu gross (" + total + " Bloecke).";
      }
      Map<BlockData, Integer> pal = new LinkedHashMap<>();
      int[] idx = new int[(int) total];
      int i = 0;
      for (int x = a.x1; x <= a.x2; x++) {
         for (int y = a.y1; y <= a.y2; y++) {
            for (int z = a.z1; z <= a.z2; z++) {
               BlockData bd = w.getBlockAt(x, y, z).getBlockData();
               Integer k = pal.get(bd);
               if (k == null) {
                  k = pal.size();
                  pal.put(bd, k);
               }
               idx[i++] = k;
            }
         }
      }
      a.palette = pal.keySet().toArray(new BlockData[0]);
      a.idx = idx;
      this.saveSnapshot(a);
      this.saveAreaMeta();
      return null;
   }

   /** Setzt den Bereich schrittweise (blocks-per-tick) auf den gespeicherten Zustand zurueck. */
   private void resetArea(Area a, CommandSender notify) {
      World w = Bukkit.getWorld(a.world);
      if (w == null || a.idx == null) {
         a.busy = false;
         return;
      }
      a.busy = true;
      if (this.getConfig().getBoolean("area.clear-entities", true)) {
         BoundingBox box = new BoundingBox(a.x1, a.y1, a.z1, a.x2 + 1, a.y2 + 1, a.z2 + 1);
         Collection<Entity> list = w.getNearbyEntities(box);
         for (Entity en : list) {
            if (en instanceof Item || en instanceof Projectile || en instanceof ExperienceOrb || en instanceof TNTPrimed || en instanceof FallingBlock) {
               en.remove();
            }
         }
      }
      final int perTick = Math.max(1000, this.getConfig().getInt("area.blocks-per-tick", 25000));
      final int dy = a.dy();
      final int dz = a.dz();
      new BukkitRunnable() {
         int pos = 0;

         @Override
         public void run() {
            int end = Math.min(a.idx.length, this.pos + perTick);
            for (; this.pos < end; this.pos++) {
               int i = this.pos;
               int z = i % dz;
               int y = (i / dz) % dy;
               int x = i / (dz * dy);
               Block b = w.getBlockAt(a.x1 + x, a.y1 + y, a.z1 + z);
               BlockData want = a.palette[a.idx[i]];
               if (!b.getBlockData().equals(want)) {
                  b.setBlockData(want, false);
               }
            }
            if (this.pos >= a.idx.length) {
               this.cancel();
               a.busy = false;
               if (notify != null) {
                  NeptunPvp.this.msg(notify, "Bereich &b" + a.name + " &fzurueckgesetzt.");
               }
            }
         }
      }.runTaskTimer(this.host(), 1L, 1L);
   }

   // ------------------------------------------------------------------
   // Duelle und Partys
   // ------------------------------------------------------------------

   private Area freeArea() {
      for (Area a : this.areas.values()) {
         if (a.idx != null && !a.busy) {
            return a;
         }
      }
      return null;
   }

   private void startRound(Set<UUID> a, Set<UUID> b, boolean party) {
      Round r = new Round();
      r.a.addAll(a);
      r.b.addAll(b);
      r.party = party;
      boolean haveAreas = false;
      for (Area ar : this.areas.values()) {
         if (ar.idx != null) {
            haveAreas = true;
         }
      }
      if (haveAreas) {
         r.area = this.freeArea();
         if (r.area == null) {
            for (UUID id : a) {
               this.msg(id, "Alle Arenen sind gerade belegt. Versuch es gleich nochmal.");
            }
            for (UUID id : b) {
               this.msg(id, "Alle Arenen sind gerade belegt. Versuch es gleich nochmal.");
            }
            return;
         }
         r.area.busy = true;
      }
      this.rounds.add(r);
      this.place(r, r.a, r.area == null ? null : r.area.spawn1);
      this.place(r, r.b, r.area == null ? null : r.area.spawn2);
   }

   private void place(Round r, Set<UUID> team, Location where) {
      for (UUID id : team) {
         Player p = Bukkit.getPlayer(id);
         if (p == null) {
            continue;
         }
         r.modes.put(id, p.getGameMode());
         p.setGameMode(GameMode.SURVIVAL);
         p.setHealth(20.0);
         p.setFoodLevel(20);
         if (where != null) {
            p.teleport(where);
         }
         this.msg(p, "&bDer Kampf beginnt! &fWer stirbt, verliert. Danach wird alles geleert und zurueckgesetzt.");
      }
   }

   private Invite validInvite(Player target) {
      Invite inv = this.duelInvites.get(target.getUniqueId());
      if (inv == null) {
         return null;
      }
      long max = this.getConfig().getLong("invite-timeout-seconds", 60L) * 1000L;
      if (System.currentTimeMillis() - inv.time > max) {
         this.duelInvites.remove(target.getUniqueId());
         return null;
      }
      return inv;
   }

   private boolean duelCommand(CommandSender s, String[] a) {
      if (!(s instanceof Player p)) {
         this.msg(s, "Nur im Spiel.");
         return true;
      }
      if (!this.getConfig().getBoolean("scope.duel", true)) {
         this.msg(p, "Duelle sind deaktiviert.");
         return true;
      }
      if (a.length == 0) {
         this.msg(p, "/duel <Spieler> | /duel accept | /duel deny");
         return true;
      }
      String sub = a[0].toLowerCase(Locale.ROOT);
      if (sub.equals("accept") || sub.equals("deny")) {
         Invite inv = this.validInvite(p);
         if (inv == null) {
            this.msg(p, "Du hast keine offene Anfrage.");
            return true;
         }
         this.duelInvites.remove(p.getUniqueId());
         Player from = Bukkit.getPlayer(inv.from);
         if (sub.equals("deny")) {
            this.msg(p, "Anfrage abgelehnt.");
            if (from != null) {
               this.msg(from, "&b" + p.getName() + " &fhat abgelehnt.");
            }
            return true;
         }
         if (from == null) {
            this.msg(p, "Der Spieler ist nicht mehr online.");
            return true;
         }
         if (inv.party) {
            Party pa = this.partyOf(from.getUniqueId());
            Party pb = this.partyOf(p.getUniqueId());
            if (pa == null || pb == null) {
               this.msg(p, "Eine der Partys existiert nicht mehr.");
               return true;
            }
            if (this.anyBusy(pa.members) || this.anyBusy(pb.members)) {
               this.msg(p, "Jemand aus den Partys kaempft schon.");
               return true;
            }
            this.startRound(this.online(pa.members), this.online(pb.members), true);
         } else {
            if (this.roundOf(from.getUniqueId()) != null || this.roundOf(p.getUniqueId()) != null) {
               this.msg(p, "Einer von euch kaempft schon.");
               return true;
            }
            this.startRound(Set.of(from.getUniqueId()), Set.of(p.getUniqueId()), false);
         }
         return true;
      }
      Player target = Bukkit.getPlayerExact(a[0]);
      if (target == null || target.equals(p)) {
         this.msg(p, "Spieler nicht gefunden.");
         return true;
      }
      if (this.roundOf(p.getUniqueId()) != null || this.roundOf(target.getUniqueId()) != null) {
         this.msg(p, "Einer von euch kaempft schon.");
         return true;
      }
      this.duelInvites.put(target.getUniqueId(), new Invite(p.getUniqueId(), false));
      this.msg(p, "Anfrage an &b" + target.getName() + " &fgeschickt.");
      this.msg(target, "&b" + p.getName() + " &fwill ein Duell. &b/duel accept &foder &b/duel deny &f(" + this.getConfig().getInt("invite-timeout-seconds", 60) + " s).");
      return true;
   }

   private boolean anyBusy(Set<UUID> ids) {
      for (UUID id : ids) {
         if (this.roundOf(id) != null) {
            return true;
         }
      }
      return false;
   }

   private Set<UUID> online(Set<UUID> ids) {
      Set<UUID> out = new HashSet<>();
      for (UUID id : ids) {
         if (Bukkit.getPlayer(id) != null) {
            out.add(id);
         }
      }
      return out;
   }

   private void leaveParty(UUID id) {
      Party party = this.parties.remove(id);
      if (party == null) {
         return;
      }
      party.members.remove(id);
      if (party.members.isEmpty()) {
         return;
      }
      if (party.leader.equals(id)) {
         party.leader = party.members.iterator().next();
         this.msg(party.leader, "Du bist jetzt Party-Leiter.");
      }
      for (UUID m : party.members) {
         this.msg(m, "&b" + Bukkit.getOfflinePlayer(id).getName() + " &fhat die Party verlassen.");
      }
   }

   private boolean partyCommand(CommandSender s, String[] a) {
      if (!(s instanceof Player p)) {
         this.msg(s, "Nur im Spiel.");
         return true;
      }
      UUID me = p.getUniqueId();
      String sub = a.length == 0 ? "list" : a[0].toLowerCase(Locale.ROOT);
      Party party = this.partyOf(me);
      switch (sub) {
         case "create" -> {
            if (party != null) {
               this.msg(p, "Du bist schon in einer Party.");
               return true;
            }
            Party np = new Party();
            np.leader = me;
            np.members.add(me);
            this.parties.put(me, np);
            this.msg(p, "Party erstellt. Einladen mit &b/party invite <Spieler>&f.");
         }
         case "invite" -> {
            if (party == null || !party.leader.equals(me) || a.length < 2) {
               this.msg(p, "Nur der Leiter kann einladen: /party invite <Spieler> (erst /party create).");
               return true;
            }
            Player t = Bukkit.getPlayerExact(a[1]);
            if (t == null || this.partyOf(t.getUniqueId()) != null) {
               this.msg(p, "Spieler nicht gefunden oder schon in einer Party.");
               return true;
            }
            if (party.members.size() >= this.getConfig().getInt("party-max-size", 8)) {
               this.msg(p, "Die Party ist voll.");
               return true;
            }
            this.partyInvites.put(t.getUniqueId(), party);
            this.msg(p, "&b" + t.getName() + " &feingeladen.");
            this.msg(t, "&b" + p.getName() + " &flaedt dich in seine Party ein: &b/party accept");
         }
         case "accept" -> {
            Party inv = this.partyInvites.remove(me);
            if (inv == null || inv.members.isEmpty() || party != null) {
               this.msg(p, "Keine Einladung oder du bist schon in einer Party.");
               return true;
            }
            inv.members.add(me);
            this.parties.put(me, inv);
            for (UUID m : inv.members) {
               this.msg(m, "&b" + p.getName() + " &fist der Party beigetreten.");
            }
         }
         case "leave" -> {
            if (party == null) {
               this.msg(p, "Du bist in keiner Party.");
               return true;
            }
            this.leaveParty(me);
            this.msg(p, "Party verlassen.");
         }
         case "kick" -> {
            if (party == null || !party.leader.equals(me) || a.length < 2) {
               this.msg(p, "Nur der Leiter: /party kick <Spieler>");
               return true;
            }
            Player t = Bukkit.getPlayerExact(a[1]);
            if (t == null || !party.members.contains(t.getUniqueId()) || t.equals(p)) {
               this.msg(p, "Spieler nicht in deiner Party.");
               return true;
            }
            this.leaveParty(t.getUniqueId());
            this.msg(t, "Du wurdest aus der Party geworfen.");
         }
         case "disband" -> {
            if (party == null || !party.leader.equals(me)) {
               this.msg(p, "Nur der Leiter kann die Party aufloesen.");
               return true;
            }
            for (UUID m : new ArrayList<>(party.members)) {
               this.parties.remove(m);
               this.msg(m, "Die Party wurde aufgeloest.");
            }
         }
         case "duel" -> {
            if (!this.getConfig().getBoolean("scope.party", true)) {
               this.msg(p, "Party-Kaempfe sind deaktiviert.");
               return true;
            }
            if (party == null || !party.leader.equals(me) || a.length < 2) {
               this.msg(p, "Nur der Leiter: /party duel <Spieler aus der anderen Party>");
               return true;
            }
            Player t = Bukkit.getPlayerExact(a[1]);
            Party other = t == null ? null : this.partyOf(t.getUniqueId());
            if (other == null || other == party) {
               this.msg(p, "Der Spieler ist in keiner anderen Party.");
               return true;
            }
            Player lead = Bukkit.getPlayer(other.leader);
            if (lead == null) {
               this.msg(p, "Der Leiter der anderen Party ist offline.");
               return true;
            }
            this.duelInvites.put(lead.getUniqueId(), new Invite(me, true));
            this.msg(p, "Party-Kampf an &b" + lead.getName() + " &fgeschickt.");
            this.msg(lead, "&b" + p.getName() + " &fmoechte Party gegen Party kaempfen. &b/duel accept &foder &b/duel deny");
         }
         default -> {
            if (party == null) {
               this.msg(p, "/party create | invite | accept | leave | kick | disband | duel <Spieler>");
               return true;
            }
            StringBuilder sb = new StringBuilder();
            for (UUID m : party.members) {
               if (sb.length() > 0) {
                  sb.append(", ");
               }
               sb.append(Bukkit.getOfflinePlayer(m).getName());
            }
            this.msg(p, "Party (" + party.members.size() + "): &b" + sb);
         }
      }
      return true;
   }

   // ------------------------------------------------------------------
   // Admin
   // ------------------------------------------------------------------

   private boolean adminCommand(CommandSender s, String[] a) {
      if (!isAdmin(s)) {
         this.msg(s, "Keine Berechtigung.");
         return true;
      }
      if (a.length == 0) {
         this.msg(s, "/pvpadmin pos1 | pos2 | area <create|delete|list|reset|spawn1|spawn2> <name> | setspawn | reload");
         return true;
      }
      String sub = a[0].toLowerCase(Locale.ROOT);
      if (sub.equals("reload")) {
         this.reloadConfig();
         this.msg(s, "Config neu geladen.");
         return true;
      }
      if (!(s instanceof Player p)) {
         this.msg(s, "Nur im Spiel.");
         return true;
      }
      switch (sub) {
         case "pos1", "pos2" -> {
            Location[] sel = this.selection.computeIfAbsent(p.getUniqueId(), k -> new Location[2]);
            sel[sub.equals("pos1") ? 0 : 1] = p.getLocation().getBlock().getLocation();
            this.msg(p, sub + " gesetzt.");
         }
         case "setspawn" -> {
            Location l = p.getLocation();
            this.getConfig().set("spawn.world", l.getWorld().getName());
            this.getConfig().set("spawn.x", l.getX());
            this.getConfig().set("spawn.y", l.getY());
            this.getConfig().set("spawn.z", l.getZ());
            this.getConfig().set("spawn.yaw", l.getYaw());
            this.getConfig().set("spawn.pitch", l.getPitch());
            this.saveConfig();
            this.msg(p, "PvP-Spawn gesetzt.");
         }
         case "area" -> this.areaCommand(p, a);
         default -> this.msg(p, "Unbekannt. /pvpadmin fuer die Hilfe.");
      }
      return true;
   }

   private void areaCommand(Player p, String[] a) {
      if (a.length < 2) {
         this.msg(p, "/pvpadmin area <create|delete|list|reset|spawn1|spawn2> <name>");
         return;
      }
      String sub = a[1].toLowerCase(Locale.ROOT);
      if (sub.equals("list")) {
         this.msg(p, "Bereiche: &b" + (this.areas.isEmpty() ? "keine" : String.join(", ", this.areas.keySet())));
         return;
      }
      if (a.length < 3) {
         this.msg(p, "Name fehlt.");
         return;
      }
      String name = a[2].toLowerCase(Locale.ROOT);
      Area ar = this.areas.get(name);
      switch (sub) {
         case "create" -> {
            Location[] sel = this.selection.get(p.getUniqueId());
            if (sel == null || sel[0] == null || sel[1] == null || !sel[0].getWorld().equals(sel[1].getWorld())) {
               this.msg(p, "Erst /pvpadmin pos1 und pos2 setzen (gleiche Welt).");
               return;
            }
            if (!name.matches("[a-z0-9_\\-]+")) {
               this.msg(p, "Name nur a-z, 0-9, _ und -.");
               return;
            }
            Area n = ar != null ? ar : new Area();
            n.name = name;
            n.world = sel[0].getWorld().getName();
            n.x1 = Math.min(sel[0].getBlockX(), sel[1].getBlockX());
            n.y1 = Math.min(sel[0].getBlockY(), sel[1].getBlockY());
            n.z1 = Math.min(sel[0].getBlockZ(), sel[1].getBlockZ());
            n.x2 = Math.max(sel[0].getBlockX(), sel[1].getBlockX());
            n.y2 = Math.max(sel[0].getBlockY(), sel[1].getBlockY());
            n.z2 = Math.max(sel[0].getBlockZ(), sel[1].getBlockZ());
            this.msg(p, "Speichere Zustand ... (kann kurz dauern)");
            String err = this.snapshot(n);
            if (err != null) {
               this.msg(p, "&c" + err);
               return;
            }
            this.areas.put(name, n);
            this.saveAreaMeta();
            this.msg(p, "Bereich &b" + name + " &fgespeichert (" + (long) n.dx() * n.dy() * n.dz() + " Bloecke). Spawns: /pvpadmin area spawn1 " + name + " und spawn2.");
         }
         case "delete" -> {
            if (ar == null) {
               this.msg(p, "Bereich nicht gefunden.");
               return;
            }
            this.areas.remove(name);
            new File(this.areaDir(), name + ".bin").delete();
            this.saveAreaMeta();
            this.msg(p, "Bereich geloescht.");
         }
         case "reset" -> {
            if (ar == null) {
               this.msg(p, "Bereich nicht gefunden.");
               return;
            }
            this.resetArea(ar, p);
            this.msg(p, "Reset laeuft ...");
         }
         case "spawn1", "spawn2" -> {
            if (ar == null) {
               this.msg(p, "Bereich nicht gefunden.");
               return;
            }
            if (sub.equals("spawn1")) {
               ar.spawn1 = p.getLocation();
            } else {
               ar.spawn2 = p.getLocation();
            }
            this.saveAreaMeta();
            this.msg(p, sub + " gesetzt.");
         }
         default -> this.msg(p, "Unbekannt.");
      }
   }

   @Override
   public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
      String n = c.getName().toLowerCase(Locale.ROOT);
      return switch (n) {
         case "duel" -> this.duelCommand(s, a);
         case "party" -> this.partyCommand(s, a);
         default -> this.adminCommand(s, a);
      };
   }

   @Override
   public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
      List<String> out = new ArrayList<>();
      String n = c.getName().toLowerCase(Locale.ROOT);
      String cur = a.length == 0 ? "" : a[a.length - 1].toLowerCase(Locale.ROOT);
      List<String> base = new ArrayList<>();
      if (a.length == 1) {
         if (n.equals("duel")) {
            base.add("accept");
            base.add("deny");
            for (Player p : Bukkit.getOnlinePlayers()) {
               base.add(p.getName());
            }
         } else if (n.equals("party")) {
            base.addAll(List.of("create", "invite", "accept", "leave", "kick", "disband", "duel", "list"));
         } else if (isAdmin(s)) {
            base.addAll(List.of("pos1", "pos2", "area", "setspawn", "reload"));
         }
      } else if (a.length == 2) {
         if (n.equals("party") && List.of("invite", "kick", "duel").contains(a[0].toLowerCase(Locale.ROOT))) {
            for (Player p : Bukkit.getOnlinePlayers()) {
               base.add(p.getName());
            }
         } else if (n.equals("pvpadmin") && a[0].equalsIgnoreCase("area") && isAdmin(s)) {
            base.addAll(List.of("create", "delete", "list", "reset", "spawn1", "spawn2"));
         }
      } else if (a.length == 3 && n.equals("pvpadmin") && a[0].equalsIgnoreCase("area") && !a[1].equalsIgnoreCase("create")) {
         base.addAll(this.areas.keySet());
      }
      for (String b : base) {
         if (b.toLowerCase(Locale.ROOT).startsWith(cur)) {
            out.add(b);
         }
      }
      return out;
   }
}

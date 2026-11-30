package fr.worldfarm.tuto;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class TutoPlugin extends JavaPlugin implements Listener, TabExecutor {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final String PERM_ADMIN = "worldfarm.tuto.admin";

    private record Point(String world, double x, double y, double z, float yaw, float pitch) {
        Location toLocation() {
            World w = Bukkit.getWorld(world);
            return w == null ? null : new Location(w, x, y, z, yaw, pitch);
        }
    }

    private record Step(String key, String titre, List<String> messages, Point point) {
    }

    private final List<Step> steps = new ArrayList<>();
    private final Map<UUID, Integer> active = new HashMap<>();
    private final Map<UUID, BossBar> bars = new HashMap<>();
    private final Set<UUID> completed = new HashSet<>();

    private Point endPoint;
    private File dataFile;
    private YamlConfiguration data;

    // ------------------------------------------------------------------
    //  Cycle de vie
    // ------------------------------------------------------------------

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadData();
        loadSteps();
        getServer().getPluginManager().registerEvents(this, this);
        for (String name : List.of("tuto", "skiptutoriel")) {
            if (getCommand(name) != null) {
                getCommand(name).setExecutor(this);
                getCommand(name).setTabCompleter(this);
            }
        }
    }

    @Override
    public void onDisable() {
        for (Map.Entry<UUID, Integer> e : active.entrySet()) {
            data.set("progression." + e.getKey(), e.getValue());
        }
        saveData();
        for (Map.Entry<UUID, BossBar> e : bars.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null) {
                p.hideBossBar(e.getValue());
            }
        }
        bars.clear();
        active.clear();
    }

    // ------------------------------------------------------------------
    //  Chargement
    // ------------------------------------------------------------------

    private void loadData() {
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        completed.clear();
        for (String s : data.getStringList("termine")) {
            try {
                completed.add(UUID.fromString(s));
            } catch (IllegalArgumentException ignored) {
                // entrée invalide ignorée
            }
        }
    }

    private void saveData() {
        data.set("termine", completed.stream().map(UUID::toString).toList());
        try {
            data.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("Impossible de sauvegarder data.yml : " + e.getMessage());
        }
    }

    private void loadSteps() {
        steps.clear();
        endPoint = readPoint(getConfig().getConfigurationSection("fin.teleport"));
        ConfigurationSection sec = getConfig().getConfigurationSection("etapes");
        if (sec == null) {
            return;
        }
        List<String> keys = new ArrayList<>(sec.getKeys(false));
        keys.sort(Comparator.comparingInt(k -> {
            try {
                return Integer.parseInt(k);
            } catch (NumberFormatException e) {
                return Integer.MAX_VALUE;
            }
        }));
        for (String k : keys) {
            ConfigurationSection s = sec.getConfigurationSection(k);
            if (s == null) {
                continue;
            }
            steps.add(new Step(k, s.getString("titre", ""), s.getStringList("messages"),
                    readPoint(s.getConfigurationSection("teleport"))));
        }
    }

    private Point readPoint(ConfigurationSection s) {
        if (s == null) {
            return null;
        }
        return new Point(s.getString("monde", "world"), s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                (float) s.getDouble("yaw"), (float) s.getDouble("pitch"));
    }

    private void writePoint(String path, Location l) {
        getConfig().set(path + ".monde", l.getWorld().getName());
        getConfig().set(path + ".x", l.getX());
        getConfig().set(path + ".y", l.getY());
        getConfig().set(path + ".z", l.getZ());
        getConfig().set(path + ".yaw", (double) l.getYaw());
        getConfig().set(path + ".pitch", (double) l.getPitch());
    }

    // ------------------------------------------------------------------
    //  Messages
    // ------------------------------------------------------------------

    private TagResolver base(TagResolver... extra) {
        return TagResolver.resolver(
                Placeholder.parsed("prefix", getConfig().getString("messages.prefix", "")),
                TagResolver.resolver(extra));
    }

    private Component mm(String raw, TagResolver... extra) {
        return MM.deserialize(raw, base(extra));
    }

    private void msg(CommandSender to, String path, TagResolver... extra) {
        String raw = getConfig().getString("messages." + path, "<red>Message manquant : " + path);
        to.sendMessage(mm(raw, extra));
    }

    // ------------------------------------------------------------------
    //  Logique du tutoriel
    // ------------------------------------------------------------------

    private void teleport(Player p, Point pt) {
        if (pt == null) {
            return;
        }
        Location l = pt.toLocation();
        if (l != null) {
            p.teleportAsync(l);
        }
    }

    private void start(Player p, boolean restart) {
        if (steps.isEmpty()) {
            msg(p, "aucune-etape");
            return;
        }
        UUID id = p.getUniqueId();
        int index = restart ? 0 : data.getInt("progression." + id, 0);
        showStep(p, index);
    }

    private void showStep(Player p, int index) {
        if (steps.isEmpty()) {
            msg(p, "aucune-etape");
            return;
        }
        int i = Math.max(0, Math.min(index, steps.size() - 1));
        UUID id = p.getUniqueId();
        active.put(id, i);
        data.set("progression." + id, i);
        saveData();

        Step st = steps.get(i);
        TagResolver[] ph = {
                Placeholder.unparsed("joueur", p.getName()),
                Placeholder.unparsed("etape", String.valueOf(i + 1)),
                Placeholder.unparsed("total", String.valueOf(steps.size())),
                Placeholder.parsed("titre", st.titre())
        };

        teleport(p, st.point());

        int blank = getConfig().getInt("lignes-vides", 2);
        for (int n = 0; n < blank; n++) {
            p.sendMessage(Component.empty());
        }
        msg(p, "entete", ph);
        for (String line : st.messages()) {
            p.sendMessage(mm(line, ph));
        }
        p.sendMessage(Component.empty());
        boolean last = i == steps.size() - 1;
        msg(p, last ? "navigation-fin" : "navigation", ph);

        p.showTitle(Title.title(mm(st.titre(), ph), mm(getConfig().getString("messages.sous-titre", ""), ph)));

        String sound = getConfig().getString("son", "");
        if (sound != null && !sound.isBlank()) {
            try {
                p.playSound(Sound.sound(Key.key(sound), Sound.Source.MASTER, 1f, 1f));
            } catch (Exception ignored) {
                // nom de son invalide
            }
        }

        if (getConfig().getBoolean("bossbar.active", true)) {
            BossBar bar = bars.computeIfAbsent(id,
                    u -> BossBar.bossBar(Component.empty(), 0f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS));
            bar.name(mm(getConfig().getString("bossbar.titre", ""), ph));
            bar.progress((float) (i + 1) / steps.size());
            p.showBossBar(bar);
        }
    }

    private void next(Player p) {
        Integer idx = active.get(p.getUniqueId());
        if (idx == null) {
            msg(p, "pas-en-cours");
            return;
        }
        if (idx >= steps.size() - 1) {
            finish(p, false);
        } else {
            showStep(p, idx + 1);
        }
    }

    private void previous(Player p) {
        Integer idx = active.get(p.getUniqueId());
        if (idx == null) {
            msg(p, "pas-en-cours");
            return;
        }
        if (idx <= 0) {
            msg(p, "premiere-etape");
        } else {
            showStep(p, idx - 1);
        }
    }

    private void skip(Player p) {
        UUID id = p.getUniqueId();
        if (!active.containsKey(id) && completed.contains(id)) {
            msg(p, "deja-termine");
            return;
        }
        finish(p, true);
    }

    private void hideBar(Player p) {
        BossBar bar = bars.remove(p.getUniqueId());
        if (bar != null) {
            p.hideBossBar(bar);
        }
    }

    private void finish(Player p, boolean skipped) {
        UUID id = p.getUniqueId();
        active.remove(id);
        data.set("progression." + id, null);
        hideBar(p);
        boolean first = completed.add(id);
        saveData();

        TagResolver joueur = Placeholder.unparsed("joueur", p.getName());
        msg(p, skipped ? "skip" : "fin", joueur);

        if (first && (!skipped || getConfig().getBoolean("recompenses-si-skip", false))) {
            for (String cmd : getConfig().getStringList("fin.commandes")) {
                String c = cmd.replace("%player%", p.getName());
                if (c.startsWith("/")) {
                    c = c.substring(1);
                }
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c);
            }
        }
        teleport(p, endPoint);
    }

    // ------------------------------------------------------------------
    //  Commandes
    // ------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase("skiptutoriel")) {
            if (!(sender instanceof Player p)) {
                msg(sender, "joueur-seulement");
                return true;
            }
            skip(p);
            return true;
        }

        String sub = args.length == 0 ? "start" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload", "setpoint", "reset" -> {
                if (!sender.hasPermission(PERM_ADMIN)) {
                    msg(sender, "pas-permission");
                    return true;
                }
                admin(sender, sub, args);
            }
            default -> {
                if (!(sender instanceof Player p)) {
                    msg(sender, "joueur-seulement");
                    return true;
                }
                switch (sub) {
                    case "start" -> start(p, false);
                    case "restart" -> start(p, true);
                    case "next" -> next(p);
                    case "prev" -> previous(p);
                    default -> msg(p, "usage");
                }
            }
        }
        return true;
    }

    private void admin(CommandSender sender, String sub, String[] args) {
        switch (sub) {
            case "reload" -> {
                reloadConfig();
                loadSteps();
                msg(sender, "reload", Placeholder.unparsed("total", String.valueOf(steps.size())));
            }
            case "setpoint" -> {
                if (!(sender instanceof Player p)) {
                    msg(sender, "joueur-seulement");
                    return;
                }
                if (args.length < 2) {
                    msg(sender, "usage-setpoint");
                    return;
                }
                String key = args[1];
                String path;
                if (key.equalsIgnoreCase("fin")) {
                    path = "fin.teleport";
                } else if (getConfig().isConfigurationSection("etapes." + key)) {
                    path = "etapes." + key + ".teleport";
                } else {
                    msg(sender, "etape-inconnue");
                    return;
                }
                writePoint(path, p.getLocation());
                saveConfig();
                loadSteps();
                msg(sender, "setpoint", Placeholder.unparsed("etape", key));
            }
            case "reset" -> {
                if (args.length < 2) {
                    msg(sender, "usage-reset");
                    return;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[1]);
                if (target == null) {
                    msg(sender, "joueur-introuvable");
                    return;
                }
                UUID id = target.getUniqueId();
                completed.remove(id);
                active.remove(id);
                data.set("progression." + id, null);
                Player online = target.getPlayer();
                if (online != null) {
                    hideBar(online);
                }
                saveData();
                msg(sender, "reset", Placeholder.unparsed("joueur", args[1]));
            }
            default -> msg(sender, "usage");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase("skiptutoriel")) {
            return List.of();
        }
        boolean admin = sender.hasPermission(PERM_ADMIN);
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.addAll(List.of("start", "restart", "next", "prev"));
            if (admin) {
                out.addAll(List.of("reload", "setpoint", "reset"));
            }
            return filter(out, args[0]);
        }
        if (args.length == 2 && admin) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("setpoint")) {
                for (Step s : steps) {
                    out.add(s.key());
                }
                out.add("fin");
                return filter(out, args[1]);
            }
            if (sub.equals("reset")) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    out.add(p.getName());
                }
                return filter(out, args[1]);
            }
        }
        return List.of();
    }

    private List<String> filter(List<String> in, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return in.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(p)).toList();
    }

    // ------------------------------------------------------------------
    //  Événements
    // ------------------------------------------------------------------

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (!getConfig().getBoolean("demarrer-a-la-connexion", true)) {
            return;
        }
        Player p = event.getPlayer();
        UUID id = p.getUniqueId();
        if (completed.contains(id)) {
            return;
        }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (p.isOnline() && !active.containsKey(id) && !completed.contains(id)) {
                start(p, false);
            }
        }, 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player p = event.getPlayer();
        UUID id = p.getUniqueId();
        Integer idx = active.remove(id);
        if (idx != null) {
            data.set("progression." + id, idx);
            saveData();
        }
        hideBar(p);
    }
}

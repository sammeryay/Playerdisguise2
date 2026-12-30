package me.playerdisguise;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Team;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class PlayerDisguise extends JavaPlugin {

    static final Component HIDDEN = Component.text("XXXXXXXXXX").decorate(TextDecoration.OBFUSCATED);

    private final Map<UUID, PlayerProfile> originals = new HashMap<>();
    private final Map<UUID, String> fakeNames = new HashMap<>();
    private File file;
    private YamlConfiguration data;
    private Team team;
    private String startError;

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            file = new File(getDataFolder(), "data.yml");
            data = YamlConfiguration.loadConfiguration(file);

            var board = Bukkit.getScoreboardManager().getMainScoreboard();
            Team old = board.getTeam("pd_hidden");
            if (old != null) old.unregister();
            team = board.registerNewTeam("pd_hidden");
            try {
                team.setColor(ChatColor.MAGIC); // scrambles the nametag
            } catch (Throwable error) {
                getLogger().warning("Could not scramble nametags: " + error);
            }

            getServer().getPluginManager().registerEvents(new HideListener(this), this);
            // Re-apply the scrambled tab name in case something overwrites it
            Bukkit.getScheduler().runTaskTimer(this, () -> {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (!isOn(p.getUniqueId())) continue;
                    p.displayName(HIDDEN);
                    p.playerListName(HIDDEN);
                }
            }, 10L, 10L);
            Bukkit.getOnlinePlayers().forEach(p -> { if (isOn(p.getUniqueId())) disguise(p); });
        } catch (Throwable error) {
            startError = error.toString();
            getLogger().log(java.util.logging.Level.SEVERE, "Startup failed", error);
        }
    }

    @Override
    public void onDisable() {
        Bukkit.getOnlinePlayers().forEach(this::reveal);
        if (team != null) team.unregister();
    }

    // ---------- data ----------

    boolean isSet(UUID id) { return data.contains("players." + id); }

    boolean isOn(UUID id) { return data.getBoolean("players." + id + ".on"); }

    String realName(UUID id) { return data.getString("players." + id + ".name", "Unknown"); }

    void rememberName(UUID id, String name) {
        data.set("players." + id + ".name", name);
        save();
    }

    private Set<UUID> setPlayers() {
        var section = data.getConfigurationSection("players");
        Set<UUID> ids = new LinkedHashSet<>();
        if (section != null) section.getKeys(false).forEach(k -> ids.add(UUID.fromString(k)));
        return ids;
    }

    /** True if this word names a disguised player (real or internal name). */
    boolean isHiddenName(String word) {
        for (UUID id : setPlayers()) {
            if (!isOn(id)) continue;
            if (word.equalsIgnoreCase(realName(id)) || word.equalsIgnoreCase(fakeNames.get(id))) return true;
        }
        return false;
    }

    private void save() {
        try {
            data.save(file);
        } catch (IOException e) {
            getLogger().severe("Could not save data.yml: " + e.getMessage());
        }
    }

    // ---------- disguise ----------

    void disguise(Player player) {
        UUID id = player.getUniqueId();
        originals.putIfAbsent(id, player.getPlayerProfile());
        String code = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String fake = "\u00a7k" + code; // the name itself renders scrambled

        String value = getConfig().getString("skin.value", "");
        String signature = getConfig().getString("skin.signature", "");
        ProfileProperty skin = value.isEmpty() || signature.isEmpty()
                ? null : new ProfileProperty("textures", value, signature);
        try {
            apply(player, fake, skin);
        } catch (IllegalArgumentException error) {
            getLogger().warning("Server rejected the scrambled name: " + error.getMessage());
            fake = "pd" + code;
            apply(player, fake, skin);
        }

        String previous = fakeNames.put(id, fake);
        if (previous != null) team.removeEntry(previous);
        team.addEntry(fake);
        team.addEntry(realName(id)); // backup: scrambles the nametag if the rename fails
        player.displayName(HIDDEN);
        player.playerListName(HIDDEN);
        refresh(player);
    }

    private void apply(Player player, String name, ProfileProperty skin) {
        PlayerProfile profile = Bukkit.createProfile(player.getUniqueId(), name);
        if (skin != null) profile.setProperty(skin);
        player.setPlayerProfile(profile);
    }

    /** Makes everyone else's game forget the player and load them again. */
    private void refresh(Player player) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!player.isOnline()) return;
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (viewer.equals(player) || !viewer.canSee(player)) continue;
                viewer.hidePlayer(this, player);
                viewer.showPlayer(this, player);
            }
        }, 2L);
    }

    private void reveal(Player player) {
        PlayerProfile original = originals.remove(player.getUniqueId());
        if (original == null) return;
        player.setPlayerProfile(original);
        player.displayName(null);
        player.playerListName(null);
        forget(player.getUniqueId());
        if (isEnabled()) refresh(player);
    }

    /** Drops the temporary name, e.g. after the player leaves. */
    void forget(UUID id) {
        originals.remove(id);
        String fake = fakeNames.remove(id);
        if (fake != null) team.removeEntry(fake);
        if (isSet(id)) team.removeEntry(realName(id));
    }

    // ---------- commands ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (startError != null) {
            sender.sendMessage(sender.isOp() ? "Startup error: " + startError : "This command is unavailable.");
            return true;
        }
        try {
            return run(sender, args);
        } catch (Throwable error) {
            getLogger().log(java.util.logging.Level.SEVERE, "Command failed", error);
            if (sender.isOp()) {
                sender.sendMessage("Error: " + error);
                Arrays.stream(error.getStackTrace()).limit(8)
                        .forEach(line -> sender.sendMessage(" at " + line));
            } else {
                sender.sendMessage("Something went wrong.");
            }
            return true;
        }
    }

    private boolean run(CommandSender sender, String[] args) {
        if (args.length == 0) return false;
        String sub = args[0].toLowerCase(Locale.ROOT);

        if (sub.equals("on") || sub.equals("off")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("Only players can use this.");
                return true;
            }
            UUID id = player.getUniqueId();
            if (!isSet(id)) {
                sender.sendMessage(ChatColor.RED + "You are not allowed to disguise.");
                return true;
            }
            boolean on = sub.equals("on");
            if (on && (getConfig().getString("skin.value", "").isEmpty()
                    || getConfig().getString("skin.signature", "").isEmpty())) {
                sender.sendMessage(ChatColor.RED + "The black skin is not set up in config.yml yet.");
                return true;
            }
            if (on == isOn(id)) {
                sender.sendMessage(ChatColor.YELLOW + "Your disguise is already " + sub + ".");
                return true;
            }
            data.set("players." + id + ".on", on);
            save();
            if (on) {
                rememberName(id, player.getName()); // exact capitals, for the team entry
                disguise(player);
            } else {
                reveal(player);
            }
            sender.sendMessage(ChatColor.GREEN + "Disguise " + sub + ".");
            return true;
        }

        if (!sender.isOp()) {
            sender.sendMessage(ChatColor.RED + "Only operators can use this.");
            return true;
        }

        if (sub.equals("list")) {
            if (setPlayers().isEmpty()) sender.sendMessage("Nobody is set.");
            for (UUID id : setPlayers()) {
                Player online = Bukkit.getPlayer(id);
                String seenAs = online != null && isOn(id)
                        ? " (server name: " + online.getName().replace('\u00a7', '&') + ")" : "";
                sender.sendMessage(realName(id) + ": " + (isOn(id)
                        ? ChatColor.GREEN + "ON" : ChatColor.GRAY + "off") + seenAs);
            }
            return true;
        }

        if (args.length != 2) return false;

        if (sub.equals("set")) {
            Player online = Bukkit.getPlayerExact(args[1]);
            OfflinePlayer target = online != null ? online : Bukkit.getOfflinePlayerIfCached(args[1]);
            if (target == null) {
                sender.sendMessage(ChatColor.RED + "That player has never joined this server.");
                return true;
            }
            rememberName(target.getUniqueId(), args[1]);
            sender.sendMessage(ChatColor.GREEN + args[1] + " can now use /pd on.");
            return true;
        }

        if (sub.equals("unset")) {
            for (UUID id : setPlayers()) {
                if (!realName(id).equalsIgnoreCase(args[1])) continue;
                Player online = Bukkit.getPlayer(id);
                if (online != null) reveal(online);
                data.set("players." + id, null);
                save();
                sender.sendMessage(ChatColor.GREEN + args[1] + " removed.");
                return true;
            }
            sender.sendMessage(ChatColor.RED + "That player is not set.");
            return true;
        }
        return false;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(List.of("on", "off"));
            if (sender.isOp()) options.addAll(List.of("set", "unset", "list"));
        } else if (args.length == 2 && sender.isOp()) {
            if (args[0].equalsIgnoreCase("unset")) setPlayers().forEach(id -> options.add(realName(id)));
            if (args[0].equalsIgnoreCase("set")) {
                Bukkit.getOnlinePlayers().stream()
                        .filter(p -> !isOn(p.getUniqueId()))
                        .forEach(p -> options.add(p.getName()));
            }
        }
        String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(typed));
        return options;
    }
}

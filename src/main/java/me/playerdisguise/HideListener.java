package me.playerdisguise;

import com.destroystokyo.paper.event.brigadier.AsyncPlayerSendSuggestionsEvent;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.mojang.brigadier.suggestion.Suggestions;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.*;

import java.util.*;

final class HideListener implements Listener {

    private static final Set<String> WHISPER = Set.of("msg", "tell", "w");
    private final PlayerDisguise plugin;

    HideListener(PlayerDisguise plugin) {
        this.plugin = plugin;
    }

    private boolean hidden(Player p) {
        return plugin.isOn(p.getUniqueId());
    }

    private Component name(Entity e) {
        if (e instanceof Player p) return hidden(p) ? PlayerDisguise.HIDDEN : Component.text(p.getName());
        return e.name();
    }

    // ---------- join / leave ----------

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (plugin.isSet(p.getUniqueId())) plugin.rememberName(p.getUniqueId(), p.getName());
        if (hidden(p)) plugin.disguise(p); // before others are told about this player
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoinMessage(PlayerJoinEvent e) {
        if (hidden(e.getPlayer())) e.joinMessage(null);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent e) {
        if (hidden(e.getPlayer())) e.quitMessage(null);
        // The profile is deliberately not restored here, so the real name never flashes up
        plugin.forget(e.getPlayer().getUniqueId());
    }

    // ---------- messages ----------

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getPlayer();
        Entity killer = e.getDamageSource().getCausingEntity();
        if (killer == null) killer = victim.getKiller();
        boolean secretKiller = killer instanceof Player k && hidden(k);
        if (!hidden(victim) && !secretKiller) return;
        if (e.deathMessage() == null) return;

        // Rebuilt from scratch: no item names and no hover text containing UUIDs
        Component message = name(victim);
        message = killer != null && killer != victim
                ? message.append(Component.text(" was slain by ")).append(name(killer))
                : message.append(Component.text(" died"));
        e.deathMessage(message);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAdvancement(PlayerAdvancementDoneEvent e) {
        if (hidden(e.getPlayer())) e.message(null);
    }

    // Sent as a plain message, because signed chat carries the sender's identity
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        if (!hidden(e.getPlayer())) return;
        e.setCancelled(true);
        Component line = Component.text("<").append(PlayerDisguise.HIDDEN)
                .append(Component.text("> ")).append(e.message());
        e.viewers().forEach(v -> v.sendMessage(line));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPing(PaperServerListPingEvent e) {
        e.getListedPlayers().replaceAll(info -> plugin.isOn(info.id())
                ? new PaperServerListPingEvent.ListedPlayerInfo("\u00a7kXXXXXXXXXX", UUID.randomUUID())
                : info);
    }

    // ---------- commands ----------

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player sender = e.getPlayer();
        String[] parts = e.getMessage().substring(1).split(" ");
        if (parts.length == 0) return;
        String label = parts[0].toLowerCase(Locale.ROOT);
        label = label.substring(label.indexOf(':') + 1);
        if (label.equals("pd") || label.equals("playerdisguise")) return;

        if (label.equals("list") && Bukkit.getOnlinePlayers().stream().anyMatch(this::hidden)) {
            e.setCancelled(true);
            list(sender);
        } else if (WHISPER.contains(label) && parts.length >= 3) {
            whisper(e, sender, parts);
        } else if (hidden(sender) && (label.equals("me") || label.equals("say")) && parts.length >= 2) {
            e.setCancelled(true);
            if (!sender.hasPermission("minecraft.command." + label)) return;
            String text = String.join(" ", Arrays.copyOfRange(parts, 1, parts.length));
            Component start = label.equals("me")
                    ? Component.text("* ").append(PlayerDisguise.HIDDEN).append(Component.text(" "))
                    : Component.text("[").append(PlayerDisguise.HIDDEN).append(Component.text("] "));
            Bukkit.getServer().sendMessage(start.append(Component.text(text)));
        } else if (hidden(sender) && (label.equals("teammsg") || label.equals("tm"))) {
            e.setCancelled(true);
        } else if (!WHISPER.contains(label) && !label.equals("me") && !label.equals("say")) {
            // Swap the name for one nobody has, so the game gives its own "not found" error
            boolean changed = false;
            for (int i = 1; i < parts.length; i++) {
                if (parts[i].equalsIgnoreCase(plugin.realName(sender.getUniqueId()))) continue;
                if (!plugin.isHiddenName(parts[i])) continue;
                parts[i] = "nobody_" + new Random().nextInt(100000);
                changed = true;
            }
            if (changed) e.setMessage("/" + String.join(" ", parts));
        }
    }

    private void whisper(PlayerCommandPreprocessEvent e, Player sender, String[] parts) {
        Player target = Bukkit.getPlayerExact(parts[1]);
        boolean secretTarget = plugin.isHiddenName(parts[1]) && target != sender;
        if (!secretTarget && !hidden(sender)) return; // normal whisper
        e.setCancelled(true);
        if (!sender.hasPermission("minecraft.command.msg")) return;
        if (secretTarget || target == null) {
            sender.sendMessage(Component.translatable("argument.entity.notfound.player", NamedTextColor.RED));
            return;
        }
        String text = String.join(" ", Arrays.copyOfRange(parts, 2, parts.length));
        target.sendMessage(whisperLine(name(sender).append(Component.text(" whispers to you: " + text))));
        sender.sendMessage(whisperLine(Component.text("You whisper to ")
                .append(name(target)).append(Component.text(": " + text))));
    }

    private Component whisperLine(Component c) {
        return c.color(NamedTextColor.GRAY).decorate(TextDecoration.ITALIC);
    }

    private void list(Player viewer) {
        Component names = Component.empty();
        boolean first = true;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!viewer.canSee(p)) continue;
            if (!first) names = names.append(Component.text(", "));
            names = names.append(name(p));
            first = false;
        }
        long count = Bukkit.getOnlinePlayers().stream().filter(viewer::canSee).count();
        viewer.sendMessage(Component.text("There are " + count + " of a max of "
                + Bukkit.getMaxPlayers() + " players online: ").append(names));
    }

    @EventHandler
    public void onSuggest(AsyncPlayerSendSuggestionsEvent e) {
        String buffer = e.getBuffer().toLowerCase(Locale.ROOT);
        if (buffer.startsWith("/pd ") || buffer.startsWith("/playerdisguise ")) return;
        Suggestions s = e.getSuggestions();
        var kept = s.getList().stream().filter(x -> !plugin.isHiddenName(x.getText())).toList();
        if (kept.size() != s.getList().size()) e.setSuggestions(new Suggestions(s.getRange(), kept));
    }
}

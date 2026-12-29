package com.drakescraft.votes;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.util.*;
import java.util.regex.Pattern;

/** Votos Votifier -> recompensas con rachas. Idempotente (id de voto), con cooldown por sitio y rate-limit. */
public final class DrakesVotes extends JavaPlugin implements Listener {
    private static final Pattern NAME = Pattern.compile("^[.A-Za-z0-9_]{1,17}$");
    private File dataFile;
    private YamlConfiguration data;
    private final Deque<Long> recent = new ArrayDeque<>();
    private ZoneId zone;

    @Override public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        zone = ZoneId.of(getConfig().getString("timezone", "America/Santiago"));
        Bukkit.getPluginManager().registerEvents(this, this);
        registerVotifier();
    }

    @Override public void onDisable() { save(); }

    @SuppressWarnings("unchecked")
    private void registerVotifier() {
        try {
            Class<? extends Event> evt = (Class<? extends Event>) Class.forName("com.vexsoftware.votifier.model.VotifierEvent");
            Method getVote = evt.getMethod("getVote");
            Bukkit.getPluginManager().registerEvent(evt, this, EventPriority.NORMAL, (l, e) -> {
                try {
                    Object v = getVote.invoke(e);
                    Class<?> c = v.getClass();
                    String user = String.valueOf(c.getMethod("getUsername").invoke(v));
                    String svc = String.valueOf(c.getMethod("getServiceName").invoke(v));
                    String ts = String.valueOf(c.getMethod("getTimeStamp").invoke(v));
                    String addr = String.valueOf(c.getMethod("getAddress").invoke(v));
                    Bukkit.getScheduler().runTask(this, () -> vote(user, svc, ts + "|" + addr));
                } catch (ReflectiveOperationException ex) { getLogger().warning("voto ilegible: " + ex); }
            }, this, true);
            getLogger().info("Escuchando VotifierEvent.");
        } catch (ReflectiveOperationException e) { getLogger().warning("Votifier no disponible: sin votos."); }
    }

    private ConfigurationSection siteFor(String service) {
        ConfigurationSection sites = getConfig().getConfigurationSection("sites");
        if (sites == null) return null;
        for (String id : sites.getKeys(false)) {
            ConfigurationSection s = sites.getConfigurationSection(id);
            if (s != null && s.getBoolean("enabled", false) && service.equalsIgnoreCase(s.getString("service-name", ""))) return s;
        }
        return null;
    }

    private List<String> enabledSiteIds() {
        List<String> out = new ArrayList<>();
        ConfigurationSection sites = getConfig().getConfigurationSection("sites");
        if (sites != null) for (String id : sites.getKeys(false)) if (sites.getBoolean(id + ".enabled", false)) out.add(id);
        return out;
    }

    /** Pipeline unico de un voto. nonce distingue votos reales del mismo usuario y sitio. */
    void vote(String username, String service, String nonce) {
        long now = System.currentTimeMillis();
        while (!recent.isEmpty() && now - recent.peekFirst() > 60_000) recent.pollFirst();
        if (recent.size() >= getConfig().getInt("rate-limit-per-minute", 30)) {
            getLogger().warning("rate-limit: voto de " + username + " (" + service + ") descartado"); return;
        }
        recent.addLast(now);
        if (!NAME.matcher(username).matches()) { getLogger().warning("usuario invalido en voto: descartado"); return; }
        ConfigurationSection site = siteFor(service);
        if (site == null) { getLogger().warning("servicio desconocido o deshabilitado: " + service + " (voto de " + username + ")"); return; }
        String siteId = site.getName();
        OfflinePlayer op = Bukkit.getOfflinePlayer(username);
        if (!op.isOnline() && !op.hasPlayedBefore()) { getLogger().info("voto de " + username + " sin jugador conocido; ignorado."); return; }
        String name = op.getName() != null ? op.getName() : username;
        String vid = (op.getUniqueId() + "|" + siteId + "|" + nonce);
        List<String> done = data.getStringList("processed");
        if (done.contains(vid)) { getLogger().info("voto duplicado ignorado: " + name + " " + siteId); return; }
        String u = "users." + op.getUniqueId();
        long last = data.getLong(u + ".last." + siteId, 0);
        long cd = (long) (site.getDouble("cooldown-hours", 12) * 3_600_000L);
        if (now - last < cd) { getLogger().info("cooldown: " + name + " ya voto en " + siteId + " hace " + (now - last) / 60000 + " min; sin premio"); remember(done, vid); return; }
        remember(done, vid);

        // racha diaria y semana
        LocalDate today = LocalDate.now(zone);
        String lastDay = data.getString(u + ".day", "");
        int streak = data.getInt(u + ".streak", 0);
        boolean newDay = !today.toString().equals(lastDay);
        if (newDay) {
            streak = (!lastDay.isEmpty() && ChronoUnit.DAYS.between(LocalDate.parse(lastDay), today) == 1) ? streak + 1 : 1;
            data.set(u + ".streak", streak);
            data.set(u + ".day", today.toString());
        }
        String week = today.get(IsoFields.WEEK_BASED_YEAR) + "-W" + today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        if (!week.equals(data.getString(u + ".week", ""))) {
            data.set(u + ".week", week); data.set(u + ".week-sites", new ArrayList<String>()); data.set(u + ".week-paid", false);
        }
        List<String> ws = new ArrayList<>(data.getStringList(u + ".week-sites"));
        if (!ws.contains(siteId)) ws.add(siteId);
        data.set(u + ".week-sites", ws);
        data.set(u + ".last." + siteId, now);
        data.set(u + ".total", data.getInt(u + ".total", 0) + 1);
        data.set(u + ".name", name);

        double money = getConfig().getDouble("per-vote.money", 0);
        List<String> cmds = new ArrayList<>(getConfig().getStringList("per-vote.commands"));
        if (newDay) {
            money += getConfig().getDouble("streak.daily-money", 0) * Math.min(streak, getConfig().getInt("streak.cap-days", 7));
            ConfigurationSection m = getConfig().getConfigurationSection("streak.milestones." + streak);
            if (m != null) { money += m.getDouble("money", 0); cmds.addAll(m.getStringList("commands")); msg(op, "streak", site, streak, 0); }
        }
        List<String> all = enabledSiteIds();
        if (!all.isEmpty() && ws.containsAll(all) && !data.getBoolean(u + ".week-paid", false)) {
            data.set(u + ".week-paid", true);
            money += getConfig().getDouble("weekly-all-sites.money", 0);
            cmds.addAll(getConfig().getStringList("weekly-all-sites.commands"));
            msg(op, "weekly", site, streak, 0);
        }
        // pago: todo se registra antes de entregar (idempotente aunque falle algo despues)
        List<String> pend = new ArrayList<>(data.getStringList(u + ".pending"));
        Player p = op.getPlayer();
        boolean inSlimefun = p != null && isSlimefunModality(com.spearforge.sBank.model.Modality.of(p.getWorld().getName()));
        if (!inSlimefun) pend.addAll(cmds);
        data.set(u + ".pending", pend);
        save();
        String where = credit(op, name, money);
        if (inSlimefun) for (String c : cmds) run(c, name);
        msg(op, "vote", site, streak, money);
        if (p != null && !inSlimefun && !cmds.isEmpty()) {
            String pendingMsg = getConfig().getString("messages.pending",
                    "&6[Votos] &eTus objetos/llaves quedan pendientes hasta que entres a una modalidad Slimefun (Survival/OneBlock/SkyBlock/OneChunk). / Your items/keys are pending until you enter a Slimefun modality.");
            if (!pendingMsg.isEmpty()) {
                p.sendMessage(ChatColor.translateAlternateColorCodes('&', pendingMsg));
            }
        }
        getLogger().info("voto OK " + name + " " + siteId + " racha=" + streak + " dinero=" + money + "@" + where + " cmds=" + cmds.size()
                + (p == null ? " (pendientes: offline)" : (!inSlimefun && !cmds.isEmpty() ? " (pendientes: no-slimefun)" : "")));
    }

    private void remember(List<String> done, String vid) {
        List<String> l = new ArrayList<>(done); l.add(vid);
        int max = getConfig().getInt("processed-memory", 2000);
        if (l.size() > max) l = l.subList(l.size() - max, l.size());
        data.set("processed", l); save();
    }

    private void msg(OfflinePlayer op, String key, ConfigurationSection site, int streak, double money) {
        Player p = op.getPlayer();
        if (p == null) return;
        String m = getConfig().getString("messages." + key, "");
        p.sendMessage(ChatColor.translateAlternateColorCodes((char) 38, m.replace("{site}", site.getString("name", site.getName()))
                .replace("{streak}", String.valueOf(streak)).replace("{money}", String.valueOf((long) money))));
    }

    private void run(String cmd, String name) {
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("%player%", name));
    }

    /** Devuelve la modalidad acreditada. Online fuera del lobby: Vault (billetera del mundo actual). Si no: API de sBank. */
    private String credit(OfflinePlayer op, String name, double amount) {
        if (amount <= 0) return "-";
        Player p = op.getPlayer();
        try {
            if (p != null) {
                String mod = com.spearforge.sBank.model.Modality.of(p.getWorld().getName());
                if (isSlimefunModality(mod)) {
                    RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
                    if (rsp != null && rsp.getProvider().depositPlayer(p, amount).transactionSuccess()) return mod;
                }
            }
            String mod = getConfig().getString("money.fallback-modality", "survival");
            var sb = Class.forName("com.spearforge.sBank.SBank");
            var fdb = sb.getDeclaredField("db"); fdb.setAccessible(true);
            var fbanks = sb.getDeclaredField("banks"); fbanks.setAccessible(true);
            var db = (com.spearforge.sBank.database.DatabaseConnection) fdb.get(null);
            @SuppressWarnings("unchecked") Map<String, com.spearforge.sBank.model.Bank> banks = (Map<String, com.spearforge.sBank.model.Bank>) fbanks.get(null);
            String key = com.spearforge.sBank.model.Modality.key(name, mod);
            com.spearforge.sBank.model.Bank b = banks.get(key);
            if (b == null) {
                if (db.hasBank(name, mod)) b = db.getBank(name, mod);
                else {
                    b = new com.spearforge.sBank.model.Bank();
                    b.setUsername(name); b.setUuid(op.getUniqueId().toString()); b.setModality(mod);
                    b.setBankname(Bukkit.getPluginManager().getPlugin("sBank").getConfig().getString("default-bank-name"));
                    b.setBalance(0); db.setBankInDatabase(b);
                }
            }
            b.setBalance(b.getBalance() + amount);
            if (!com.spearforge.sBank.SBank.persistBank(b)) throw new IllegalStateException("persistBank fallo");
            return mod;
        } catch (Exception | LinkageError e) {
            // el dinero no se pierde: queda como comando pendiente de eco para cuando entre
            getLogger().warning("no pude acreditar " + amount + " a " + name + ": " + e + "; queda pendiente");
            String u = "users." + op.getUniqueId();
            List<String> pend = new ArrayList<>(data.getStringList(u + ".pending"));
            pend.add("eco give %player% " + (long) amount); data.set(u + ".pending", pend); save();
            return "pendiente";
        }
    }

    static boolean isSlimefunModality(String mod) {
        return "survival".equals(mod) || "oneblock".equals(mod) || "skyblock".equals(mod) || "onechunk".equals(mod);
    }

    private void tryFlushPending(Player p) {
        String mod = com.spearforge.sBank.model.Modality.of(p.getWorld().getName());
        if (!isSlimefunModality(mod)) return;
        String u = "users." + p.getUniqueId();
        if (data.getStringList(u + ".pending").isEmpty()) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline()) return;
            if (!isSlimefunModality(com.spearforge.sBank.model.Modality.of(p.getWorld().getName()))) return;
            List<String> pend = data.getStringList(u + ".pending");
            if (pend.isEmpty()) return;
            data.set(u + ".pending", new ArrayList<String>()); save();
            for (String c : pend) run(c, p.getName());
            p.sendMessage(ChatColor.GOLD + "[Votos] " + ChatColor.GREEN + "Premios de voto entregados / Vote rewards delivered.");
        }, 100L);
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        tryFlushPending(e.getPlayer());
    }

    @EventHandler public void onWorldChange(PlayerChangedWorldEvent e) {
        tryFlushPending(e.getPlayer());
    }

    @Override public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (a.length > 0 && s.hasPermission("drakesvotes.admin")) {
            if (a[0].equalsIgnoreCase("reload")) { reloadConfig(); s.sendMessage("DrakesVotes recargado."); return true; }
            if (a[0].equalsIgnoreCase("simular") && a.length == 3) {
                ConfigurationSection x = getConfig().getConfigurationSection("sites." + a[2]);
                if (x == null) { s.sendMessage("sitio desconocido"); return true; }
                vote(a[1], x.getString("service-name", ""), "sim|" + System.nanoTime()); return true;
            }
        }
        if (!(s instanceof Player p)) return true;
        String u = "users." + p.getUniqueId();
        long now = System.currentTimeMillis();
        p.sendMessage(ChatColor.GOLD + "== Votos / Votes ==  " + ChatColor.YELLOW + "Racha/Streak: " + data.getInt(u + ".streak", 0));
        ConfigurationSection sites = getConfig().getConfigurationSection("sites");
        if (sites != null) for (String id : sites.getKeys(false)) {
            ConfigurationSection x = sites.getConfigurationSection(id);
            if (x == null || !x.getBoolean("enabled", false)) continue;
            long left = data.getLong(u + ".last." + id, 0) + (long) (x.getDouble("cooldown-hours", 12) * 3_600_000L) - now;
            p.sendMessage(ChatColor.YELLOW + x.getString("name", id) + ChatColor.GRAY + " - " + (left > 0 ? ChatColor.RED + "" + (left / 60000) + " min" : ChatColor.GREEN + "listo/ready") + ChatColor.GRAY + " " + x.getString("url", ""));
        }
        return true;
    }

    private void save() { try { data.save(dataFile); } catch (IOException e) { getLogger().warning("no pude guardar data.yml: " + e); } }
}

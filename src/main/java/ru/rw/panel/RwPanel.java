package ru.rw.panel;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public class RwPanel extends JavaPlugin implements Listener {

    private static class Menu implements InventoryHolder {
        Inventory inv;
        final Map<Integer, Consumer<InventoryClickEvent>> actions = new HashMap<>();
        @Override public Inventory getInventory() { return inv; }
        void set(int slot, ItemStack item, Consumer<InventoryClickEvent> action) {
            inv.setItem(slot, item);
            actions.put(slot, action);
        }
    }

    private record Pending(UUID target, long expires) {}

    private final Map<UUID, Pending> input = new ConcurrentHashMap<>();
    private BukkitTask abuse;
    private int left;
    private int total;
    private String executor;
    private BossBar bar;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        if (abuse != null) abuse.cancel();
        if (bar != null) Bukkit.getOnlinePlayers().forEach(p -> p.hideBossBar(bar));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player p) main(p);
        return true;
    }

    private static Component text(String s, NamedTextColor color) {
        return Component.text(s, color).decoration(TextDecoration.ITALIC, false);
    }

    private Menu menu(int rows, String title) {
        Menu m = new Menu();
        Component t = text(title, NamedTextColor.WHITE);
        if (getConfig().getBoolean("resourcepack-gui")) {
            String glyph = rows == 3 ? "\uE003" : "\uE006";
            t = Component.text("\uF801" + glyph + "\uF802", NamedTextColor.WHITE)
                    .font(Key.key("rwpanel", "gui"))
                    .append(t.font(Key.key("minecraft", "default")));
        }
        m.inv = Bukkit.createInventory(m, rows * 9, t);
        return m;
    }

    private ItemStack item(Material material, String name, NamedTextColor color, String... lore) {
        ItemStack i = new ItemStack(material);
        i.editMeta(meta -> {
            meta.displayName(text(name, color));
            meta.lore(Arrays.stream(lore).map(l -> text(l, NamedTextColor.GRAY)).toList());
        });
        return i;
    }

    private void main(Player p) {
        Menu m = menu(3, "Панель управления");
        m.set(10, item(Material.EMERALD, "Выдать донат", NamedTextColor.GREEN),
                e -> players(p, "Кому донат?", 0, t -> donates(p, t), false));
        m.set(12, item(Material.GOLD_INGOT, "Выдать риллики", NamedTextColor.GOLD), e -> rillik(p));
        m.set(14, item(Material.ENDER_PEARL, "ТП к игроку", NamedTextColor.LIGHT_PURPLE),
                e -> players(p, "К кому тп?", 0, t -> {
                    p.closeInventory();
                    p.teleportAsync(t.getLocation());
                }, false));
        m.set(16, item(Material.CHEST, "Выдать кейсы", NamedTextColor.AQUA),
                e -> players(p, "Кому кейс?", 0, t -> cases(p, t), false));
        p.openInventory(m.inv);
    }

    private void rillik(Player p) {
        players(p, "Кому риллики?", 0, t -> {
            p.closeInventory();
            input.put(p.getUniqueId(), new Pending(t.getUniqueId(), System.currentTimeMillis() + 30_000));
            p.sendMessage(text("Напиши в чат количество рилликов для " + t.getName() + " (или «отмена»). 30 секунд.", NamedTextColor.GOLD));
        }, true);
    }

    private void players(Player p, String title, int page, Consumer<Player> pick, boolean withAbuse) {
        Menu m = menu(6, title);
        List<Player> all = new ArrayList<>(Bukkit.getOnlinePlayers());
        all.sort(Comparator.comparing(Player::getName));
        for (int i = 0; i < 45 && page * 45 + i < all.size(); i++) {
            Player t = all.get(page * 45 + i);
            ItemStack head = item(Material.PLAYER_HEAD, t.getName(), NamedTextColor.YELLOW, "Нажми, чтобы выбрать");
            head.editMeta(SkullMeta.class, s -> s.setPlayerProfile(t.getPlayerProfile()));
            m.set(i, head, e -> {
                if (t.isOnline()) pick.accept(t);
                else players(p, title, 0, pick, withAbuse);
            });
        }
        if (page > 0) m.set(45, item(Material.ARROW, "Назад по списку", NamedTextColor.WHITE),
                e -> players(p, title, page - 1, pick, withAbuse));
        if ((page + 1) * 45 < all.size()) m.set(53, item(Material.ARROW, "Дальше", NamedTextColor.WHITE),
                e -> players(p, title, page + 1, pick, withAbuse));
        m.set(49, item(Material.BARRIER, "В главное меню", NamedTextColor.RED), e -> main(p));
        if (withAbuse) {
            boolean on = abuse != null;
            m.set(51, item(on ? Material.REDSTONE_BLOCK : Material.NETHER_STAR,
                            "Админ абьюз: " + (on ? "ВКЛ" : "ВЫКЛ"), on ? NamedTextColor.GREEN : NamedTextColor.RED,
                            "Всем по 1 риллику в секунду", "Нажми, чтобы переключить"),
                    e -> {
                        if (abuse == null) startAbuse(p.getName()); else stopAbuse();
                        players(p, title, page, pick, true);
                    });
        }
        p.openInventory(m.inv);
    }

    private void donates(Player p, Player t) {
        Menu m = menu(3, "Донат: " + t.getName());
        List<String> list = getConfig().getStringList("donates");
        for (int i = 0; i < list.size() && i < 26; i++) {
            String group = list.get(i);
            m.set(i, item(Material.EMERALD, group, NamedTextColor.GREEN, "Выдать " + t.getName()), e -> {
                run("donate", t.getName(), "{group}", group);
                p.sendMessage(text("Донат " + group + " выдан игроку " + t.getName(), NamedTextColor.GREEN));
                p.closeInventory();
            });
        }
        m.set(26, item(Material.BARRIER, "Назад", NamedTextColor.RED), e -> main(p));
        p.openInventory(m.inv);
    }

    private void cases(Player p, Player t) {
        Menu m = menu(3, "Кейс: " + t.getName());
        List<String> list = getConfig().getStringList("cases");
        for (int i = 0; i < list.size() && i < 26; i++) {
            String name = list.get(i);
            m.set(i, item(Material.CHEST, name, NamedTextColor.AQUA, "ЛКМ: 1 шт.", "ПКМ: 5 шт."), e -> {
                int amount = e.isRightClick() ? 5 : 1;
                run("case", t.getName(), "{case}", name, "{amount}", String.valueOf(amount));
                p.sendMessage(text("Кейс " + name + " x" + amount + " → " + t.getName(), NamedTextColor.AQUA));
            });
        }
        m.set(26, item(Material.BARRIER, "Назад", NamedTextColor.RED), e -> main(p));
        p.openInventory(m.inv);
    }

    private void run(String key, String player, String... replace) {
        String cmd = getConfig().getString("commands." + key, "").replace("{player}", player);
        for (int i = 0; i < replace.length; i += 2) cmd = cmd.replace(replace[i], replace[i + 1]);
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
    }

    private void startAbuse(String name) {
        executor = name;
        total = Math.max(1, getConfig().getInt("abuse-seconds", 120));
        left = total;
        bar = BossBar.bossBar(barName(), 1f, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
        for (Player t : Bukkit.getOnlinePlayers()) t.showBossBar(bar);
        announce(text("АДМИН АБЬЮЗ!", NamedTextColor.GOLD),
                text("Начался админ абьюз!", NamedTextColor.YELLOW), "entity.player.levelup");
        abuse = Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player t : Bukkit.getOnlinePlayers()) {
                run("rillik", t.getName(), "{amount}", "1");
                t.sendActionBar(text("+1 риллик", NamedTextColor.GOLD));
            }
            if (--left <= 0) {
                stopAbuse();
                return;
            }
            bar.name(barName());
            bar.progress((float) left / total);
        }, 20L, 20L);
    }

    private void stopAbuse() {
        if (abuse == null) return;
        abuse.cancel();
        abuse = null;
        for (Player t : Bukkit.getOnlinePlayers()) t.hideBossBar(bar);
        bar = null;
        announce(text("АДМИН АБЬЮЗ", NamedTextColor.RED),
                text("Закончился админ абьюз!", NamedTextColor.GRAY), "block.beacon.deactivate");
    }

    private Component barName() {
        return text(String.format("Админ Абьюз | запустил %s | осталось %d:%02d", executor, left / 60, left % 60),
                NamedTextColor.GOLD);
    }

    private void announce(Component title, Component subtitle, String soundName) {
        Sound sound = Sound.sound(Key.key(soundName), Sound.Source.MASTER, 1f, 1f);
        for (Player t : Bukkit.getOnlinePlayers()) {
            t.showTitle(Title.title(title, subtitle));
            t.playSound(sound, Sound.Emitter.self());
        }
        Bukkit.broadcast(subtitle);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (bar != null) e.getPlayer().showBossBar(bar);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu m)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || !p.hasPermission("rwpanel.use")) return;
        Consumer<InventoryClickEvent> action = m.actions.get(e.getRawSlot());
        if (action != null) Bukkit.getScheduler().runTask(this, () -> action.accept(e));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        Pending pending = input.remove(p.getUniqueId());
        if (pending == null || System.currentTimeMillis() > pending.expires()) return;
        e.setCancelled(true);
        String msg = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        Bukkit.getScheduler().runTask(this, () -> {
            if (msg.equalsIgnoreCase("отмена") || !p.hasPermission("rwpanel.use")) {
                p.sendMessage(text("Отменено.", NamedTextColor.GRAY));
                return;
            }
            Player t = Bukkit.getPlayer(pending.target());
            int amount;
            try { amount = Integer.parseInt(msg); } catch (NumberFormatException ex) { amount = 0; }
            if (t == null || amount <= 0) {
                p.sendMessage(text("Неверное число или игрок вышел.", NamedTextColor.RED));
                return;
            }
            run("rillik", t.getName(), "{amount}", String.valueOf(amount));
            p.sendMessage(text("Выдано " + amount + " рилликов игроку " + t.getName(), NamedTextColor.GREEN));
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        input.remove(e.getPlayer().getUniqueId());
    }
}

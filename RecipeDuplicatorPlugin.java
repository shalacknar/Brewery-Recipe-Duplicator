package com.example.breweryduplicator;

import com.dre.brewery.Brew;
import com.dre.brewery.recipe.BRecipe;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;

public class RecipeDuplicatorPlugin extends JavaPlugin implements Listener {

    private NamespacedKey dummyRecipeKey;
    private NamespacedKey resultTagKey;
    private final MiniMessage mm = MiniMessage.miniMessage();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dummyRecipeKey = new NamespacedKey(this, "duplicate_brewery_recipe");
        resultTagKey = new NamespacedKey(this, "duplicated_recipe_id");

        registerDummyRecipe();
        getServer().getPluginManager().registerEvents(this, this);

        if (getCommand("recipedup") != null) {
            getCommand("recipedup").setExecutor((sender, cmd, label, args) -> {
                reloadConfig();
                sender.sendMessage(mm.deserialize("<green>BreweryRecipeDuplicator config reloaded!</green>"));
                return true;
            });
        }
    }

    private void registerDummyRecipe() {
        // Registers a base recipe so the crafting grid recognizes Potion + Paper + Emerald
        ItemStack placeholder = new ItemStack(Material.PAPER);
        ShapelessRecipe recipe = new ShapelessRecipe(dummyRecipeKey, placeholder);
        recipe.addIngredient(Material.POTION);
        recipe.addIngredient(Material.PAPER);
        recipe.addIngredient(Material.EMERALD);
        Bukkit.addRecipe(recipe);
    }

    @EventHandler
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        CraftingInventory inv = event.getInventory();
        ItemStack[] matrix = inv.getMatrix();

        ItemStack brewItem = null;
        int paperCount = 0;
        int emeraldCount = 0;
        int otherItems = 0;

        for (ItemStack item : matrix) {
            if (item == null || item.getType() == Material.AIR) continue;

            if (item.getType() == Material.POTION) {
                if (brewItem != null) {
                    otherItems++; // Only allow 1 brew at a time
                } else {
                    brewItem = item;
                }
            } else if (item.getType() == Material.PAPER) {
                paperCount += item.getAmount();
            } else if (item.getType() == Material.EMERALD) {
                emeraldCount += item.getAmount();
            } else {
                otherItems++;
            }
        }

        int requiredEmeralds = getConfig().getInt("emerald-cost", 5);
        int minQuality = getConfig().getInt("min-quality", 10);

        // Must have exactly 1 potion, 1 paper slot, enough emeralds, and no extra items
        if (brewItem == null || paperCount != 1 || emeraldCount < requiredEmeralds || otherItems > 0) {
            if (isOurDummyResult(inv.getResult())) {
                inv.setResult(null);
            }
            return;
        }

        // Check BreweryX Brew data
        Brew brew = Brew.get(brewItem);
        if (brew == null || brew.getCurrentRecipe() == null || brew.getQuality() < minQuality) {
            inv.setResult(null);
            return;
        }

        if (!(event.getView().getPlayer() instanceof Player player)) {
            inv.setResult(null);
            return;
        }

        BRecipe bRecipe = brew.getCurrentRecipe();
        String recipeId = bRecipe.getRecipeName().toLowerCase(Locale.ROOT).replace(" ", "_");
        String permNode = getConfig().getString("permission-format", "breweryrecipes.recipe.%recipe%")
                .replace("%recipe%", recipeId);

        // Verify the player has actually learned this recipe
        if (!player.hasPermission(permNode)) {
            inv.setResult(null);
            return;
        }

        // Build the preview item in the output slot
        ItemStack output = new ItemStack(Material.PAPER);
        ItemMeta meta = output.getItemMeta();
        String displayName = getConfig().getString("preview-item.name", "<gold>Duplicate Recipe: %recipe%</gold>")
                .replace("%recipe%", bRecipe.getRecipeName());
        meta.displayName(mm.deserialize(displayName));

        List<String> rawLore = getConfig().getStringList("preview-item.lore");
        meta.lore(rawLore.stream()
                .map(line -> mm.deserialize(line
                        .replace("%recipe%", bRecipe.getRecipeName())
                        .replace("%cost%", String.valueOf(requiredEmeralds))))
                .toList());

        meta.getPersistentDataContainer().set(resultTagKey, PersistentDataType.STRING, recipeId);
        output.setItemMeta(meta);

        inv.setResult(output);
    }

    @EventHandler
    public void onCraftItem(CraftItemEvent event) {
        ItemStack result = event.getCurrentItem();
        if (!isOurResult(result)) return;

        // Cancel default crafting behavior so we can cleanly deduct multi-item emerald stacks
        event.setCancelled(true);

        if (!(event.getWhoClicked() instanceof Player player)) return;

        String recipeId = result.getItemMeta().getPersistentDataContainer()
                .get(resultTagKey, PersistentDataType.STRING);
        if (recipeId == null) return;

        CraftingInventory inv = event.getInventory();
        ItemStack[] matrix = inv.getMatrix();
        int emeraldsToTake = getConfig().getInt("emerald-cost", 5);

        // Consume 1 Brew, 1 Paper, and X Emeralds from the grid
        for (int i = 0; i < matrix.length; i++) {
            ItemStack item = matrix[i];
            if (item == null || item.getType() == Material.AIR) continue;

            if (item.getType() == Material.POTION || item.getType() == Material.PAPER) {
                if (item.getAmount() > 1) {
                    item.setAmount(item.getAmount() - 1);
                } else {
                    matrix[i] = null;
                }
            } else if (item.getType() == Material.EMERALD && emeraldsToTake > 0) {
                int take = Math.min(item.getAmount(), emeraldsToTake);
                emeraldsToTake -= take;
                if (item.getAmount() - take > 0) {
                    item.setAmount(item.getAmount() - take);
                } else {
                    matrix[i] = null;
                }
            }
        }

        inv.setMatrix(matrix);
        inv.setResult(null);

        // Execute BreweryRecipes give command to hand the real physical recipe scroll to the player
        String cmd = getConfig().getString("give-command", "brewery recipes give %player% %recipe%")
                .replace("%player%", player.getName())
                .replace("%recipe%", recipeId);

        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        player.updateInventory();
    }

    private boolean isOurResult(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(resultTagKey, PersistentDataType.STRING);
    }

    private boolean isOurDummyResult(ItemStack item) {
        return item != null && item.getType() == Material.PAPER && !isOurResult(item);
    }
}

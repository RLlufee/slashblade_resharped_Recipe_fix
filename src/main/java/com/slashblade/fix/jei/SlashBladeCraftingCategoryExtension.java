package com.slashblade.fix.jei;

import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.IRecipeSlotBuilder;
import mezz.jei.api.gui.ingredient.ICraftingGridHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.category.extensions.vanilla.crafting.ICraftingCategoryExtension;
import mods.flammpfeil.slashblade.SlashBlade;
import mods.flammpfeil.slashblade.item.ItemSlashBlade;
import mods.flammpfeil.slashblade.item.SwordType;
import mods.flammpfeil.slashblade.recipe.RequestDefinition;
import mods.flammpfeil.slashblade.recipe.SlashBladeIngredient;
import mods.flammpfeil.slashblade.recipe.SlashBladeShapedRecipe;
import mods.flammpfeil.slashblade.registry.SlashBladeItems;
import mods.flammpfeil.slashblade.registry.slashblade.EnchantmentDefinition;
import mods.flammpfeil.slashblade.registry.slashblade.SlashBladeDefinition;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class SlashBladeCraftingCategoryExtension implements ICraftingCategoryExtension {

    private final SlashBladeShapedRecipe recipe;
    private static Field requestField = null;

    static {
        try {
            requestField = SlashBladeIngredient.class.getDeclaredField("request");
            requestField.setAccessible(true);
        } catch (Exception ignored) {
        }
    }

    public SlashBladeCraftingCategoryExtension(SlashBladeShapedRecipe recipe) {
        this.recipe = recipe;
    }

    @Override
    public void setRecipe(IRecipeLayoutBuilder builder, ICraftingGridHelper craftingGridHelper, IFocusGroup focuses) {
        ItemStack outputStack = getOutputStack();
        craftingGridHelper.createAndSetOutputs(builder, List.of(outputStack));

        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            builder.setShapeless();
            width = height = (int) Math.ceil(Math.sqrt(recipe.getIngredients().size()));
        }

        List<Ingredient> ingredients = recipe.getIngredients();
        List<List<ItemStack>> inputItemsList = new ArrayList<>();
        List<RequestDefinition> requests = new ArrayList<>();

        for (Ingredient ingredient : ingredients) {
            if (ingredient == null || ingredient.isEmpty()) {
                inputItemsList.add(Collections.emptyList());
                requests.add(null);
                continue;
            }

            if (ingredient instanceof SlashBladeIngredient bladeIngredient) {
                RequestDefinition req = getRequest(bladeIngredient);
                requests.add(req);
                inputItemsList.add(getBladeDisplayStacks(bladeIngredient, req));
            } else {
                requests.add(null);
                ItemStack[] items = ingredient.getItems();
                if (items.length > 0) {
                    inputItemsList.add(Arrays.asList(items));
                } else {
                    inputItemsList.add(Collections.emptyList());
                }
            }
        }

        List<IRecipeSlotBuilder> slotBuilders = craftingGridHelper.createAndSetInputs(builder, inputItemsList, width, height);

        if (slotBuilders != null) {
            for (int i = 0; i < ingredients.size(); i++) {
                RequestDefinition req = requests.get(i);
                if (req != null) {
                    int slotIndex = getCraftingIndex(i, width, height);
                    if (slotIndex >= 0 && slotIndex < slotBuilders.size()) {
                        IRecipeSlotBuilder slot = slotBuilders.get(slotIndex);
                        attachRequestTooltip(slot, req);
                    }
                }
            }
        }
    }

    public ItemStack getOutputStack() {
        ResourceLocation outputBlade = recipe.getOutputBlade();
        boolean hasNamedOutput = isNamedBladeId(outputBlade);

        // 1. 优先尝试从拔刀剑定义注册表中获取权威成品（无论物理上是基底刀还是独立刀物品）
        if (hasNamedOutput) {
            ItemStack resolved = getBladeFromRegistry(outputBlade);
            if (!resolved.isEmpty()) {
                return resolved;
            }
        }

        // 2. 尝试从配方自身的 getResultItem 获取（兼容派生配方如 NRBladeShapedRecipe 等自主产物逻辑）
        try {
            Minecraft mc = Minecraft.getInstance();
            RegistryAccess access = mc.level != null ? mc.level.registryAccess()
                    : (mc.getConnection() != null ? mc.getConnection().registryAccess() : RegistryAccess.EMPTY);
            ItemStack result = recipe.getResultItem(access);
            if (!result.isEmpty()) {
                syncCapFromNbt(result);
                // 仅在配方明确指定了名刀输出时补全 translationKey，避免给白板基础刀（大太刀/白鞘/银纸竹光等）注入伪 key
                if (hasNamedOutput) {
                    ensureBladeStateInitialized(result, outputBlade);
                }
                return result;
            }
        } catch (Exception ignored) {
        }

        // 3. 权威定义与配方自主解析均未成功时的智能保底
        if (hasNamedOutput) {
            return createFallbackBlade(outputBlade);
        }
        return outputBlade != null ? new ItemStack(SlashBladeItems.SLASHBLADE.get()) : ItemStack.EMPTY;
    }

    private static boolean isNamedBladeId(@Nullable ResourceLocation bladeName) {
        return bladeName != null
                && !bladeName.equals(SlashBlade.prefix("none"))
                && !bladeName.equals(SlashBlade.prefix("slashblade"));
    }

    private ItemStack getBladeFromRegistry(ResourceLocation bladeName) {
        if (!isNamedBladeId(bladeName)) {
            return ItemStack.EMPTY;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            RegistryAccess access = null;
            if (mc.level != null) {
                access = mc.level.registryAccess();
            } else if (mc.getConnection() != null) {
                access = mc.getConnection().registryAccess();
            }
            if (access != null) {
                var reg = access.registry(SlashBladeDefinition.REGISTRY_KEY);
                if (reg.isPresent()) {
                    SlashBladeDefinition def = reg.get().get(bladeName);
                    if (def != null) {
                        ItemStack blade = def.getBlade();
                        if (!blade.isEmpty()) {
                            syncCapFromNbt(blade);
                            return blade;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return ItemStack.EMPTY;
    }

    public static ItemStack createFallbackBlade(ResourceLocation bladeName) {
        Item item = SlashBladeItems.SLASHBLADE.get();
        if (bladeName != null && ForgeRegistries.ITEMS.containsKey(bladeName)) {
            Item customItem = ForgeRegistries.ITEMS.getValue(bladeName);
            if (customItem != null && customItem != net.minecraft.world.item.Items.AIR) {
                item = customItem;
            }
        }
        ItemStack blade = new ItemStack(item);
        if (isNamedBladeId(bladeName)) {
            String translationKey = Util.makeDescriptionId("item", bladeName);
            CompoundTag tag = blade.getOrCreateTagElement("bladeState");
            tag.putString("translationKey", translationKey);
            tag.putBoolean("isNonEmpty", true);
            syncCapFromNbt(blade);
        }
        return blade;
    }

    private static void ensureBladeStateInitialized(ItemStack blade, @Nullable ResourceLocation bladeName) {
        if (blade.isEmpty() || !(blade.getItem() instanceof ItemSlashBlade) || !isNamedBladeId(bladeName)) {
            return;
        }
        syncCapFromNbt(blade);
        boolean needsKey = blade.getCapability(ItemSlashBlade.BLADESTATE)
                .map(cap -> {
                    String key = cap.getTranslationKey();
                    return key == null || key.isEmpty() || "item.slashblade.namedblade".equals(key);
                })
                .orElse(true);

        if (needsKey) {
            String translationKey = Util.makeDescriptionId("item", bladeName);
            CompoundTag tag = blade.getOrCreateTagElement("bladeState");
            tag.putString("translationKey", translationKey);
            tag.putBoolean("isNonEmpty", true);
            syncCapFromNbt(blade);
        }
    }

    private static void syncCapFromNbt(ItemStack blade) {
        if (!blade.hasTag()) {
            return;
        }
        CompoundTag rootTag = blade.getTag();
        if (rootTag != null && rootTag.contains("bladeState")) {
            blade.getCapability(ItemSlashBlade.BLADESTATE)
                    .ifPresent(cap -> cap.deserializeNBT(rootTag.getCompound("bladeState")));
        }
    }

    @Nullable
    private RequestDefinition getRequest(SlashBladeIngredient ingredient) {
        if (requestField != null) {
            try {
                return (RequestDefinition) requestField.get(ingredient);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private List<ItemStack> getBladeDisplayStacks(SlashBladeIngredient ingredient, @Nullable RequestDefinition req) {
        List<ItemStack> list = new ArrayList<>();
        if (req != null && isNamedBladeId(req.name())) {
            ItemStack stack = getBladeFromRegistry(req.name());
            if (stack.isEmpty()) {
                stack = createFallbackBlade(req.name());
            }
            req.initItemStack(stack);
            syncCapFromNbt(stack);
            list.add(stack);
        }

        if (list.isEmpty()) {
            ItemStack[] items = ingredient.getItems();
            if (items.length > 0) {
                for (ItemStack item : items) {
                    ItemStack copy = item.copy();
                    // 仅同步已有 NBT 到 Capability，不再给无名基础刀（大太刀/白鞘/银纸竹光等）强行写入 translationKey
                    syncCapFromNbt(copy);
                    list.add(copy);
                }
            } else {
                list.add(new ItemStack(SlashBladeItems.SLASHBLADE.get()));
            }
        }
        return list;
    }

    private void attachRequestTooltip(IRecipeSlotBuilder slot, RequestDefinition request) {
        slot.addRichTooltipCallback((recipeSlotView, tooltip) -> {
            if (request.killCount() > 0) {
                tooltip.add(Component.translatable("slashblade_resharped_recipe_fix.jei.req_kill", request.killCount())
                        .withStyle(ChatFormatting.RED));
            }
            if (request.proudSoulCount() > 0) {
                tooltip.add(Component.translatable("slashblade_resharped_recipe_fix.jei.req_proud_soul", request.proudSoulCount())
                        .withStyle(ChatFormatting.LIGHT_PURPLE));
            }
            if (request.refineCount() > 0) {
                tooltip.add(Component.translatable("slashblade_resharped_recipe_fix.jei.req_refine", request.refineCount())
                        .withStyle(ChatFormatting.AQUA));
            }
            for (EnchantmentDefinition enchDef : request.enchantments()) {
                Enchantment ench = ForgeRegistries.ENCHANTMENTS.getValue(enchDef.getEnchantmentID());
                if (ench != null) {
                    tooltip.add(Component.translatable("slashblade_resharped_recipe_fix.jei.req_enchantment", ench.getFullname(enchDef.getEnchantmentLevel()))
                            .withStyle(ChatFormatting.YELLOW));
                }
            }
            for (SwordType type : request.defaultType()) {
                tooltip.add(Component.translatable("slashblade_resharped_recipe_fix.jei.req_sword_type", getSwordTypeName(type))
                        .withStyle(ChatFormatting.GOLD));
            }
        });
    }

    private static Component getSwordTypeName(SwordType type) {
        return switch (type) {
            case BEWITCHED -> Component.translatable("slashblade.sword_type.bewitched");
            case ENCHANTED -> Component.translatable("slashblade.sword_type.enchanted");
            case SEALED -> Component.translatable("slashblade.sword_type.noname");
            default -> Component.literal(type.name());
        };
    }

    private static int getCraftingIndex(int i, int width, int height) {
        int index;
        if (width == 1) {
            if (height == 3) {
                index = (i * 3) + 1;
            } else if (height == 2) {
                index = (i * 3) + 1;
            } else {
                index = 4;
            }
        } else if (height == 1) {
            index = i + 3;
        } else if (width == 2) {
            index = i;
            if (i > 1) {
                index++;
                if (i > 3) {
                    index++;
                }
            }
        } else if (height == 2) {
            index = i + 3;
        } else {
            index = i;
        }
        return index;
    }

    @Nullable
    @Override
    public ResourceLocation getRegistryName() {
        return recipe.getId();
    }

    @Override
    public int getWidth() {
        return recipe.getWidth();
    }

    @Override
    public int getHeight() {
        return recipe.getHeight();
    }
}
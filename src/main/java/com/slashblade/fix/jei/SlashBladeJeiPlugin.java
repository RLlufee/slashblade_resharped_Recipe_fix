package com.slashblade.fix.jei;

import com.slashblade.fix.SlashBladeResharpedFix;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.subtypes.IIngredientSubtypeInterpreter;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.ISubtypeRegistration;
import mezz.jei.api.registration.IVanillaCategoryExtensionRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import mods.flammpfeil.slashblade.SlashBlade;
import mods.flammpfeil.slashblade.capability.slashblade.ISlashBladeState;
import mods.flammpfeil.slashblade.item.ItemSlashBlade;
import mods.flammpfeil.slashblade.recipe.SlashBladeShapedRecipe;
import mods.flammpfeil.slashblade.registry.slashblade.SlashBladeDefinition;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@JeiPlugin
@SuppressWarnings("removal")
public class SlashBladeJeiPlugin implements IModPlugin {

    public static final ResourceLocation PLUGIN_UID = new ResourceLocation(SlashBladeResharpedFix.MODID, "jei_plugin");
    private static final String DEFAULT_NAMED_BLADE_KEY = "item.slashblade.namedblade";

    @Override
    public @NotNull ResourceLocation getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void registerItemSubtypes(ISubtypeRegistration registration) {
        for (Item item : ForgeRegistries.ITEMS) {
            if (item instanceof ItemSlashBlade) {
                IIngredientSubtypeInterpreter<ItemStack> interpreter = createUnifiedBladeInterpreter(item);
                registerOrReplaceInterpreter(registration, item, interpreter);
            }
        }
    }

    /**
     * 统一的拔刀剑 JEI Subtype 解释器：
     * - 名刀：仅按规范化后的 translationKey 区分；
     * - 无名基础刀 / 独立刀（大太刀、白鞘、银纸竹光等）：统一按 Item 本身的固定 descriptionId 归类，
     *   忽略断刀（isBroken）、耐久（Damage）、杀敌/耀魂/精炼/附魔等前置条件 NBT，确保 R/U 键完全互通。
     */
    private static IIngredientSubtypeInterpreter<ItemStack> createUnifiedBladeInterpreter(Item item) {
        final String baseKey = item.getDescriptionId();
        return (stack, context) -> {
            String key = extractNormalizedTranslationKey(stack, baseKey);
            return key.isEmpty() ? baseKey : key;
        };
    }

    private static String extractNormalizedTranslationKey(ItemStack stack, String baseKey) {
        String key = "";
        if (stack.hasTag()) {
            CompoundTag rootTag = stack.getTag();
            if (rootTag != null && rootTag.contains("bladeState")) {
                CompoundTag bladeState = rootTag.getCompound("bladeState");
                if (bladeState.contains("translationKey")) {
                    key = bladeState.getString("translationKey");
                }
            }
        }

        if (key == null || key.isEmpty()) {
            key = stack.getCapability(ItemSlashBlade.BLADESTATE)
                    .map(ISlashBladeState::getTranslationKey)
                    .orElse("");
        }

        if (key == null || key.isEmpty()
                || DEFAULT_NAMED_BLADE_KEY.equals(key)
                || baseKey.equals(key)) {
            return "";
        }
        return key;
    }

    private void registerOrReplaceInterpreter(
            ISubtypeRegistration registration,
            Item item,
            IIngredientSubtypeInterpreter<ItemStack> interpreter
    ) {
        try {
            removeExistingInterpreter(registration, item);
            registration.registerSubtypeInterpreter(item, interpreter);
        } catch (Throwable ignored) {
        }
    }

    private void removeExistingInterpreter(ISubtypeRegistration registration, Item item) {
        try {
            if (registration instanceof mezz.jei.library.load.registration.SubtypeRegistration internalReg) {
                Object interpreters = internalReg.getInterpreters();
                if (interpreters == null) {
                    return;
                }
                for (Field field : interpreters.getClass().getDeclaredFields()) {
                    field.setAccessible(true);
                    Object value = field.get(interpreters);
                    if (value instanceof Map<?, ?> map) {
                        map.remove(item);
                    } else if (value != null && value.getClass().getName().contains("Table")) {
                        try {
                            var removeMethod = value.getClass().getMethod("remove", Object.class, Object.class);
                            removeMethod.invoke(value, VanillaTypes.ITEM_STACK, item);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void registerVanillaCategoryExtensions(IVanillaCategoryExtensionRegistration registration) {
        registration.getCraftingCategory().addCategoryExtension(
                SlashBladeShapedRecipe.class,
                SlashBladeCraftingCategoryExtension::new
        );
    }

    @Override
    public void registerRecipes(IRecipeRegistration registration) {
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() == null) {
            return;
        }

        try {
            var registry = SlashBlade.getSlashBladeDefinitionRegistry(mc.getConnection().registryAccess());
            List<ItemStack> bladesToAdd = new ArrayList<>();
            registry.listElements().sorted(SlashBladeDefinition.COMPARATOR).forEach(holder -> {
                SlashBladeDefinition definition = holder.value();
                try {
                    ItemStack blade = definition.getBlade();
                    if (!blade.isEmpty()) {
                        if (blade.hasTag() && blade.getTag() != null && blade.getTag().contains("bladeState")) {
                            CompoundTag bladeState = blade.getTag().getCompound("bladeState");
                            blade.getCapability(ItemSlashBlade.BLADESTATE)
                                    .ifPresent(cap -> cap.deserializeNBT(bladeState));
                        }
                        bladesToAdd.add(blade);
                    }
                } catch (Exception ignored) {
                }
            });

            if (!bladesToAdd.isEmpty()) {
                jeiRuntime.getIngredientManager().addIngredientsAtRuntime(VanillaTypes.ITEM_STACK, bladesToAdd);
            }
        } catch (Exception ignored) {
        }
    }
}
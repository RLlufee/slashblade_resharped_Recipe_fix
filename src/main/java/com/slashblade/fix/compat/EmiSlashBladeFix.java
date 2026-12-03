package com.slashblade.fix.compat;

import com.slashblade.fix.SlashBladeResharpedFix;
import mods.flammpfeil.slashblade.capability.slashblade.ISlashBladeState;
import mods.flammpfeil.slashblade.item.ItemSlashBlade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 修复官方拔刀剑针对 EMI 注入的 Comparison 存在未判空缺陷以及白板刀/独立刀按严格 NBT 比对的问题。
 * 1. 避免在游戏内按下 U/R 键查找物品关系时比较器抛出异常导致被 EMI 全局禁用；
 * 2. 统一大太刀、白鞘、银纸竹光等基础刀的全耐久、断刀与带前置条件形态，确保合成与用途完全互通。
 */
public class EmiSlashBladeFix {

    private static final String DEFAULT_NAMED_BLADE_KEY = "item.slashblade.namedblade";

    private static boolean patched = false;
    private static Object cachedSafeComparison = null;
    private static Method getItemStackMethod = null;
    private static Method getNbtMethod = null;

    public static synchronized void init() {
        if (!ModList.get().isLoaded("emi")) {
            if (!patched) {
                SlashBladeResharpedFix.LOGGER.info("[EmiSlashBladeFix] EMI 未安装，无需应用 EMI 比较器修复补丁。");
            }
            return;
        }

        if (patched) {
            if (cachedSafeComparison != null) {
                applyToAllSlashBladeItems(cachedSafeComparison);
            }
            return;
        }

        try {
            Class<?> emiStackClass = Class.forName("dev.emi.emi.api.stack.EmiStack");
            getItemStackMethod = emiStackClass.getMethod("getItemStack");
            getItemStackMethod.setAccessible(true);
            getNbtMethod = emiStackClass.getMethod("getNbt");
            getNbtMethod.setAccessible(true);

            Class<?> predicateClass = Class.forName("dev.emi.emi.api.stack.Comparison$Predicate");
            Class<?> comparisonClass = Class.forName("dev.emi.emi.api.stack.Comparison");

            // 动态代理实现 Comparison.Predicate 接口
            Object proxyPredicate = Proxy.newProxyInstance(
                    predicateClass.getClassLoader(),
                    new Class<?>[]{predicateClass},
                    (proxy, method, args) -> {
                        if ("test".equals(method.getName()) && args != null && args.length == 2) {
                            return safeCompare(args[0], args[1]);
                        }
                        if ("equals".equals(method.getName())) {
                            return proxy == (args != null && args.length > 0 ? args[0] : null);
                        }
                        if ("hashCode".equals(method.getName())) {
                            return System.identityHashCode(proxy);
                        }
                        if ("toString".equals(method.getName())) {
                            return "SlashBladeSafeEmiComparisonPredicate";
                        }
                        return false;
                    }
            );

            Method ofMethod = comparisonClass.getMethod("of", predicateClass);
            Object safeComparison = ofMethod.invoke(null, proxyPredicate);
            cachedSafeComparison = safeComparison;

            // 替换官方拔刀剑的 EMIUtils.SLASHBLADE_COMPARISON 静态字段
            Class<?> emiUtilsClass = Class.forName("mods.flammpfeil.slashblade.compat.emi.EMIUtils");
            Field field = emiUtilsClass.getDeclaredField("SLASHBLADE_COMPARISON");
            field.setAccessible(true);
            field.set(null, safeComparison);

            // 同步覆盖所有 ItemSlashBlade 物品（包括银纸竹光、白鞘等独立刀）的 EMI 默认比较器
            applyToAllSlashBladeItems(safeComparison);

            patched = true;
            SlashBladeResharpedFix.LOGGER.info("[EmiSlashBladeFix] 成功修复并替换 EMI 拔刀剑比较器，已统一基础刀/断刀/名刀比对逻辑。");
        } catch (Throwable t) {
            SlashBladeResharpedFix.LOGGER.warn("[EmiSlashBladeFix] 尝试修复 EMIUtils.SLASHBLADE_COMPARISON 时遇到异常: {}", t.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static void applyToAllSlashBladeItems(Object safeComparison) {
        try {
            Class<?> defaultsClass = Class.forName("dev.emi.emi.registry.EmiComparisonDefaults");
            Field comparisonsField = defaultsClass.getDeclaredField("comparisons");
            comparisonsField.setAccessible(true);
            Object mapObj = comparisonsField.get(null);
            if (!(mapObj instanceof Map<?, ?> rawMap)) {
                return;
            }

            Map<Object, Object> comparisons = (Map<Object, Object>) rawMap;
            try {
                for (Item item : ForgeRegistries.ITEMS) {
                    if (item instanceof ItemSlashBlade) {
                        comparisons.put(item, safeComparison);
                    }
                }
            } catch (UnsupportedOperationException immutableMap) {
                comparisons = new HashMap<>(comparisons);
                for (Item item : ForgeRegistries.ITEMS) {
                    if (item instanceof ItemSlashBlade) {
                        comparisons.put(item, safeComparison);
                    }
                }
                comparisonsField.set(null, comparisons);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 安全比对两个 EmiStack：
     * - 名刀按规范化后的 translationKey 比对；
     * - 同一种无名基础刀/独立刀（如大太刀、白鞘、银纸竹光）直接视为同一类物品，
     *   忽略断刀、耐久、杀敌数、耀魂、附魔等前置条件 NBT，解决全耐久/断刀/附属配方不互通问题。
     */
    private static boolean safeCompare(Object aObj, Object bObj) {
        if (aObj == bObj) {
            return true;
        }
        if (aObj == null || bObj == null) {
            return false;
        }

        try {
            ItemStack stackA = (ItemStack) getItemStackMethod.invoke(aObj);
            ItemStack stackB = (ItemStack) getItemStackMethod.invoke(bObj);

            if (stackA == null && stackB == null) {
                return true;
            }
            if (stackA == null || stackB == null) {
                return false;
            }
            if (stackA.getItem() != stackB.getItem()) {
                return false;
            }

            CompoundTag nbtA = (CompoundTag) getNbtMethod.invoke(aObj);
            CompoundTag nbtB = (CompoundTag) getNbtMethod.invoke(bObj);

            String keyA = getNormalizedTranslationKey(stackA, nbtA);
            String keyB = getNormalizedTranslationKey(stackB, nbtB);

            // 1. 双方均有名刀 translationKey：按名刀唯一标识比对（忽略断刀/耐久/附魔/杀敌等状态）
            if (!keyA.isEmpty() && !keyB.isEmpty()) {
                return Objects.equals(keyA, keyB);
            }

            // 2. 双方均无名刀 key（同种基础刀，如大太刀、银纸竹光、白鞘）：
            //    上方已确认 stackA.getItem() == stackB.getItem()，直接视为互通，不再按严格 NBT 比对
            if (keyA.isEmpty() && keyB.isEmpty()) {
                return true;
            }

            // 3. 一方为名刀、另一方为无名基础刀，不相等
            return false;
        } catch (Throwable t) {
            // 发生任何异常直接返回 false，绝不向上抛出导致 EMI 禁用比较器
            return false;
        }
    }

    /**
     * 提取规范化后的名刀 translationKey。
     * 若为空、默认占位符（item.slashblade.namedblade）或等于该物品自身的固定 descriptionId，
     * 均视为无名基础刀并返回空字符串 ""。
     */
    private static String getNormalizedTranslationKey(ItemStack stack, CompoundTag nbt) {
        String baseKey = stack.getItem().getDescriptionId();
        String key = "";

        CompoundTag state = getBladeStateTag(nbt);
        if (state != null && state.contains("translationKey")) {
            key = state.getString("translationKey");
        }

        if ((key == null || key.isEmpty()) && stack.getItem() instanceof ItemSlashBlade) {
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

    private static CompoundTag getBladeStateTag(CompoundTag nbt) {
        if (nbt == null) {
            return null;
        }
        if (nbt.contains("bladeState")) {
            return nbt.getCompound("bladeState");
        }
        // EMI 1.20 序列化器把 Capability 状态放在 Parent 标签中。
        if (nbt.contains("Parent")) {
            return nbt.getCompound("Parent");
        }
        return null;
    }
}

package cn.autoforged.module_shop.shop;

import cn.autoforged.module_shop.ModuleShopMod;
import cn.autoforged.module_shop.config.ShopTemplate;
import cn.autoforged.module_shop.config.ShopTemplateStore;
import cn.autoforged.module_shop.data.ConfiguredOffer;
import cn.autoforged.module_shop.data.ExchangeEntry;
import cn.autoforged.module_shop.data.MallItem;
import cn.autoforged.module_shop.data.ShopSavedData;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

/**
 * 模板服务：在「世界数据」和「模板文件」之间做**单向白名单**转换。
 *
 * <ul>
 *   <li>{@link #extract} 只读取模板字段（商品 / 价格 / 权重 / 签到参数 / 货币名），
 *       余额、购买记录、拍卖、求购、邮件、兑换码等运行数据**永远不会**被带出；</li>
 *   <li>{@link #apply} 只写模板字段，绝不触碰运行数据；</li>
 *   <li>{@link #initNewWorldIfNeeded} 只在"新世界 + 池子仍是默认种子 + 未初始化过"时执行一次。</li>
 * </ul>
 */
public final class TemplateService {
    private TemplateService() {
    }

    /** 应用模式。 */
    public enum Mode {
        /** 替换：清空现有池子，全部用模板内容。 */
        REPLACE,
        /** 合并：保留现有条目，模板里没有的物品追加；同物品按模板价格覆盖。 */
        MERGE
    }

    /** 应用结果（用于提示与预览）。 */
    public record ApplyResult(int applied, int invalid, int duplicates, int removed, String error) {
        public boolean ok() {
            return error == null || error.isEmpty();
        }

        public String summary() {
            return "applied=" + applied + " invalid=" + invalid + " duplicates=" + duplicates + " removed=" + removed;
        }
    }

    /** 预览结果。 */
    public record Preview(int total, int valid, int invalid, int conflicts, String name, String createdAt) {
    }

    // ------------------------------------------------------------------ 世界 -> 模板

    /** 从世界数据提取模板（白名单）。 */
    public static ShopTemplate extract(ShopSavedData data, String name, net.minecraft.core.HolderLookup.Provider registries) {
        ShopTemplate template = new ShopTemplate();
        template.modVersion = ShopTemplate.currentModVersion();
        template.createdAt = Instant.now().toString();
        template.name = name == null || name.isBlank() ? "商店配置" : name;

        template.shopSlots = data.shopSlotCount;
        template.shopWeights = copy(data.shopWeights);
        template.shopGuarantee = copy(data.shopGuarantee);
        for (ConfiguredOffer offer : data.shopPool) {
            template.shopOffers.add(ShopTemplate.Offer.of(offer, registries));
        }

        template.buybackSlots = data.buybackSlotCount;
        template.buybackWeights = copy(data.buybackWeights);
        template.buybackGuarantee = copy(data.buybackGuarantee);
        for (ConfiguredOffer offer : data.buybackPool) {
            template.buybackOffers.add(ShopTemplate.Offer.of(offer, registries));
        }

        for (MallItem item : data.mallPool) {
            template.mallItems.add(ShopTemplate.MallEntry.of(item, registries));
        }
        for (ExchangeEntry entry : data.exchangePool) {
            template.exchangeEntries.add(ShopTemplate.Exchange.of(entry, registries));
        }

        template.signInEnabled = data.signInEnabled;
        template.signInBaseDaily = data.signInBaseDaily;
        template.signInMakeupCost = data.signInMakeupCost;
        template.signInMakeupDays = data.signInMakeupDays;
        template.signInTierDays = copy(data.signInTierDays);
        template.signInTierBonus = copy(data.signInTierBonus);
        template.signInMileDays = copy(data.signInMileDays);
        template.signInMileMoney = copy(data.signInMileMoney);

        template.currency = data.shopCurrency == null ? "" : data.shopCurrency;
        template.buybackBonusEnabled = data.buybackBonusEnabled;
        return template;
    }

    /** 导出当前世界模板到 `exports/`；返回写出的文件（失败 {@code null}）。 */
    public static Path export(MinecraftServer server, ShopSavedData data, Path configDir, String name) {
        ShopTemplate template = extract(data, name, server.registryAccess());
        return ShopTemplateStore.exportTo(configDir, template, "moduleshop_shop");
    }

    /** 把当前世界模板写进默认文件 `shop_config.json`（作为"客户端默认模板/整合包模板"）。 */
    public static String saveAsDefault(ShopSavedData data, Path configDir, String name,
            net.minecraft.core.HolderLookup.Provider registries) {
        ShopTemplate template = extract(data, name, registries);
        return ShopTemplateStore.write(ShopTemplateStore.defaultFile(configDir), template);
    }

    // ------------------------------------------------------------------ 模板 -> 世界

    /** 统计预览信息（不改世界数据）。 */
    public static Preview preview(ShopTemplate template, ShopSavedData data,
            net.minecraft.core.HolderLookup.Provider registries) {
        int total = 0;
        int valid = 0;
        int invalid = 0;
        int conflicts = 0;

        // 用「物品 ID + 组件数据」做键：同 ID 不同变体（TACZ 子弹、神化宝石…）不会被当成同一个商品。
        Set<String> existingShop = keys(data.shopPool, registries);
        Set<String> existingBuyback = keys(data.buybackPool, registries);
        Set<String> existingMall = mallKeys(data.mallPool, registries);

        for (ShopTemplate.Offer offer : template.shopOffers) {
            total++;
            ItemStack stack = stackOf(offer, registries);
            if (stack.isEmpty()) {
                invalid++;
            } else {
                valid++;
                if (existingShop.contains(keyOf(stack, registries))) {
                    conflicts++;
                }
            }
        }
        for (ShopTemplate.Offer offer : template.buybackOffers) {
            total++;
            ItemStack stack = stackOf(offer, registries);
            if (stack.isEmpty()) {
                invalid++;
            } else {
                valid++;
                if (existingBuyback.contains(keyOf(stack, registries))) {
                    conflicts++;
                }
            }
        }
        for (ShopTemplate.MallEntry entry : template.mallItems) {
            total++;
            ItemStack stack = stackOf(entry, registries);
            if (stack.isEmpty()) {
                invalid++;
            } else {
                valid++;
                if (existingMall.contains(keyOf(stack, registries))) {
                    conflicts++;
                }
            }
        }
        for (ShopTemplate.Exchange entry : template.exchangeEntries) {
            total++;
            if (stackOf(entry, registries).isEmpty()) {
                invalid++;
            } else {
                valid++;
            }
        }
        return new Preview(total, valid, invalid, conflicts, template.name, template.createdAt);
    }

    /**
     * 应用模板。
     *
     * <p>只写模板字段；运行数据（accounts / signIns / mallRecent / auctions / demands / redeemCodes）不动。
     * 无效物品**跳过并计数**，不会让整次导入失败。
     */
    public static ApplyResult apply(ShopTemplate template, ShopSavedData data, Mode mode, net.minecraft.core.HolderLookup.Provider registries) {
        if (template == null || data == null) {
            return new ApplyResult(0, 0, 0, 0, "invalid");
        }
        boolean replace = mode == Mode.REPLACE;
        int applied = 0;
        int invalid = 0;
        int duplicates = 0;
        int removed = 0;

        // ---- 每日商店 ----
        if (replace) {
            removed += data.shopPool.size();
            data.shopPool.clear();
        }
        data.shopSlotCount = Math.max(1, Math.min(27, template.shopSlots));
        if (template.shopWeights != null && template.shopWeights.length > 0) {
            System.arraycopy(template.shopWeights, 0, data.shopWeights, 0,
                    Math.min(template.shopWeights.length, data.shopWeights.length));
        }
        if (template.shopGuarantee != null && template.shopGuarantee.length > 0) {
            System.arraycopy(template.shopGuarantee, 0, data.shopGuarantee, 0,
                    Math.min(template.shopGuarantee.length, data.shopGuarantee.length));
        }
        applied += mergeOffers(template.shopOffers, data.shopPool, replace, registries);
        invalid += countInvalid(template.shopOffers);
        duplicates += countDuplicates(template.shopOffers, data.shopPool, replace, registries);

        // ---- 每日收购 ----
        if (replace) {
            removed += data.buybackPool.size();
            data.buybackPool.clear();
        }
        data.buybackSlotCount = Math.max(1, Math.min(27, template.buybackSlots));
        if (template.buybackWeights != null && template.buybackWeights.length > 0) {
            System.arraycopy(template.buybackWeights, 0, data.buybackWeights, 0,
                    Math.min(template.buybackWeights.length, data.buybackWeights.length));
        }
        if (template.buybackGuarantee != null && template.buybackGuarantee.length > 0) {
            System.arraycopy(template.buybackGuarantee, 0, data.buybackGuarantee, 0,
                    Math.min(template.buybackGuarantee.length, data.buybackGuarantee.length));
        }
        applied += mergeOffers(template.buybackOffers, data.buybackPool, replace, registries);
        invalid += countInvalid(template.buybackOffers);

        // ---- 购物城 ----
        if (replace) {
            removed += data.mallPool.size();
            data.mallPool.clear();
        }
        for (ShopTemplate.MallEntry entry : template.mallItems) {
            MallItem item = entry.toMallItem(registries);
            if (item == null) {
                invalid++;
                continue;
            }
            MallItem existing = findMallByKey(data.mallPool, keyOf(item.stack, registries), registries);
            if (existing != null) {
                if (replace) {
                    data.mallPool.remove(existing);
                } else {
                    existing.price = item.price;
                    existing.stock = item.stock;
                    existing.stockMax = item.stockMax;
                    existing.sort = item.sort;
                    existing.rarity = item.rarity;
                    applied++;
                    duplicates++;
                    continue;
                }
            }
            data.mallPool.add(item);
            applied++;
        }

        // ---- 货币兑换 ----
        if (replace) {
            removed += data.exchangePool.size();
            data.exchangePool.clear();
        }
        for (ShopTemplate.Exchange entry : template.exchangeEntries) {
            ExchangeEntry converted = entry.toEntry(registries);
            if (converted == null) {
                invalid++;
                continue;
            }
            ExchangeEntry existing = findExchangeByKey(data.exchangePool, keyOf(converted.stack, registries), registries);
            if (existing != null) {
                existing.value = converted.value;
                existing.stack = converted.stack;
                duplicates++;
                continue;
            }
            data.exchangePool.add(converted);
            applied++;
        }

        // ---- 签到 / 货币 / 收购奖励 ----
        data.signInEnabled = template.signInEnabled;
        data.signInBaseDaily = Math.max(0L, template.signInBaseDaily);
        data.signInMakeupCost = Math.max(0L, template.signInMakeupCost);
        data.signInMakeupDays = Math.max(0, Math.min(30, template.signInMakeupDays));
        copyInto(template.signInTierDays, data.signInTierDays);
        copyInto(template.signInTierBonus, data.signInTierBonus);
        copyInto(template.signInMileDays, data.signInMileDays);
        copyInto(template.signInMileMoney, data.signInMileMoney);
        if (template.currency != null && !template.currency.isBlank()) {
            data.shopCurrency = template.currency;
        }
        data.buybackBonusEnabled = template.buybackBonusEnabled;

        data.setDirty();
        return new ApplyResult(applied, invalid, duplicates, removed, "");
    }

    // ------------------------------------------------------------------ 新世界初始化

    /**
     * 新世界首次启动：用客户端 / 服务器的默认模板初始化商店。
     *
     * <p>三个前置条件缺一不可：
     * <ol>
     *   <li>配置开关 `templateInitEnabled` 为真；</li>
     *   <li>世界从未初始化过（`templateInitDone == false`）；</li>
     *   <li>池子仍然是"默认种子"（说明没人改过商品），避免覆盖已配置好的老世界。</li>
     * </ol>
     * 执行后立即把 `templateInitDone` 置真并落盘，之后进多少次都不会再跑。
     */
    public static void initNewWorldIfNeeded(MinecraftServer server) {
        if (server == null) {
            return;
        }
        try {
            ShopSavedData data = ShopSavedData.get(server);
            org.slf4j.LoggerFactory.getLogger("module_shop").info(
                    "模板初始化检查：initDone={} seedDefault={} 模板文件={}", data.templateInitDone,
                    data.isSeedDefaultPools(),
                    cn.autoforged.module_shop.config.ShopTemplateStore.defaultFile(
                            net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get()));
            if (data.templateInitDone) {
                return;
            }

            if (!data.isSeedDefaultPools()) {
                data.templateInitDone = true;
                data.setDirty();
                return;
            }
            Path configDir = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get();
            ShopTemplateStore.ReadResult result = ShopTemplateStore.read(ShopTemplateStore.defaultFile(configDir));
            if (!result.ok()) {
                // 没有模板 / 模板损坏：保留模组自带默认池，打标记避免反复尝试
                data.templateInitDone = true;
                data.setDirty();
                if ("bad_json".equals(result.error()) || "newer_format".equals(result.error())) {
                    org.slf4j.LoggerFactory.getLogger("module_shop")
                            .warn("默认商店模板无法使用（{}），新世界使用模组自带默认商品", result.error());
                }
                return;
            }
            ApplyResult applied = apply(result.template(), data, Mode.REPLACE, server.registryAccess());
            data.templateInitDone = true;
            data.setDirty();
            org.slf4j.LoggerFactory.getLogger("module_shop").info(
                    "已用默认商店模板初始化新世界：{}（{}）", result.template().name, applied.summary());
        } catch (Throwable error) {
            org.slf4j.LoggerFactory.getLogger("module_shop").warn("新世界商店初始化失败：{}", error.toString());
        }
    }

    // ------------------------------------------------------------------ 内部工具

    private static int mergeOffers(List<ShopTemplate.Offer> source, List<ConfiguredOffer> target,
            boolean replace, net.minecraft.core.HolderLookup.Provider registries) {
        int applied = 0;
        for (ShopTemplate.Offer offer : source) {
            ConfiguredOffer converted = offer.toConfigured(registries);
            if (converted == null) {
                continue;
            }
            String key = keyOf(converted.stack, registries);
            ConfiguredOffer existing = findByKey(target, key, registries);
            if (existing != null) {
                existing.price = converted.price;
                existing.rarity = converted.rarity;
                existing.amount = converted.amount;
                existing.stack = converted.stack;
                applied++;
                continue;
            }
            target.add(converted);
            applied++;
        }
        return applied;
    }

    private static int countInvalid(List<ShopTemplate.Offer> source) {
        int invalid = 0;
        for (ShopTemplate.Offer offer : source) {
            boolean hasData = offer.data != null && !offer.data.isBlank();
            if (!hasData && ShopTemplate.stackOf(offer.item, offer.count).isEmpty()) {
                invalid++;
            }
        }
        return invalid;
    }

    private static int countDuplicates(List<ShopTemplate.Offer> source, List<ConfiguredOffer> target,
            boolean replace, net.minecraft.core.HolderLookup.Provider registries) {
        if (replace) {
            // 替换模式下"冲突"没有意义（旧内容本来就清空）
            return 0;
        }
        int duplicates = 0;
        Set<String> seen = new HashSet<>();
        for (ShopTemplate.Offer offer : source) {
            ItemStack stack = stackOf(offer, registries);
            if (stack.isEmpty()) {
                continue;
            }
            String key = keyOf(stack, registries);
            if (findByKey(target, key, registries) != null || !seen.add(key)) {
                duplicates++;
            }
        }
        return duplicates;
    }

    /** 模板条目对应的实际物品：优先用内嵌组件数据还原，失败再按 ID 重建。 */
    private static ItemStack stackOf(ShopTemplate.Offer offer, net.minecraft.core.HolderLookup.Provider registries) {
        ItemStack fromData = ShopTemplate.decodeData(offer.data, registries);
        return fromData.isEmpty() ? ShopTemplate.stackOf(offer.item, offer.count) : fromData;
    }

    private static ItemStack stackOf(ShopTemplate.MallEntry entry, net.minecraft.core.HolderLookup.Provider registries) {
        ItemStack fromData = ShopTemplate.decodeData(entry.data, registries);
        return fromData.isEmpty() ? ShopTemplate.stackOf(entry.item, entry.count) : fromData;
    }

    private static ItemStack stackOf(ShopTemplate.Exchange entry, net.minecraft.core.HolderLookup.Provider registries) {
        ItemStack fromData = ShopTemplate.decodeData(entry.data, registries);
        return fromData.isEmpty() ? ShopTemplate.stackOf(entry.item, entry.count) : fromData;
    }

    /** 商品唯一键：物品 ID + 完整组件数据。同 ID 不同变体不会被合并成一条。 */
    private static String keyOf(ItemStack stack, net.minecraft.core.HolderLookup.Provider registries) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        return ShopTemplate.itemId(stack) + "|" + ShopTemplate.encodeData(stack, registries);
    }

    private static ConfiguredOffer findByKey(List<ConfiguredOffer> pool, String key,
            net.minecraft.core.HolderLookup.Provider registries) {
        for (ConfiguredOffer offer : pool) {
            if (key.equals(keyOf(offer.stack, registries))) {
                return offer;
            }
        }
        return null;
    }

    private static MallItem findMallByKey(List<MallItem> pool, String key,
            net.minecraft.core.HolderLookup.Provider registries) {
        for (MallItem item : pool) {
            if (key.equals(keyOf(item.stack, registries))) {
                return item;
            }
        }
        return null;
    }

    private static ExchangeEntry findExchangeByKey(List<ExchangeEntry> pool, String key,
            net.minecraft.core.HolderLookup.Provider registries) {
        for (ExchangeEntry entry : pool) {
            if (key.equals(keyOf(entry.stack, registries))) {
                return entry;
            }
        }
        return null;
    }

    private static int[] copy(int[] source) {
        return source == null ? new int[0] : source.clone();
    }

    private static long[] copy(long[] source) {
        return source == null ? new long[0] : source.clone();
    }

    private static Set<String> keys(List<ConfiguredOffer> pool,
            net.minecraft.core.HolderLookup.Provider registries) {
        Set<String> out = new HashSet<>();
        for (ConfiguredOffer offer : pool) {
            String key = keyOf(offer.stack, registries);
            if (!key.isEmpty()) {
                out.add(key);
            }
        }
        return out;
    }

    private static Set<String> mallKeys(List<MallItem> pool,
            net.minecraft.core.HolderLookup.Provider registries) {
        Set<String> out = new HashSet<>();
        for (MallItem item : pool) {
            String key = keyOf(item.stack, registries);
            if (!key.isEmpty()) {
                out.add(key);
            }
        }
        return out;
    }

    private static void copyInto(int[] source, int[] target) {
        if (source == null || target == null) {
            return;
        }
        int n = Math.min(source.length, target.length);
        System.arraycopy(source, 0, target, 0, n);
    }

    private static void copyInto(long[] source, long[] target) {
        if (source == null || target == null) {
            return;
        }
        int n = Math.min(source.length, target.length);
        System.arraycopy(source, 0, target, 0, n);
    }

    /** 诊断用：模板里各池子的条目数。 */
    public static Map<String, Integer> counts(ShopTemplate template) {
        Map<String, Integer> map = new HashMap<>();
        if (template == null) {
            return map;
        }
        map.put("shop", template.shopOffers.size());
        map.put("buyback", template.buybackOffers.size());
        map.put("mall", template.mallItems.size());
        map.put("exchange", template.exchangeEntries.size());
        return map;
    }
}

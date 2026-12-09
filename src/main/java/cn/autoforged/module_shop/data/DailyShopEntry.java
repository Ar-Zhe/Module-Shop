package cn.autoforged.module_shop.data;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

/**
 * 玩家当天的每日商店报价（含已购数量）。
 * 需求 11：购买上限改为“每个物品各自一个上限”，而非同一品质共用一个上限。
 */
public final class DailyShopEntry {
    public ItemStack stack = ItemStack.EMPTY;
    public long price;
    public PriceSpec priceSpec = PriceSpec.ZERO;
    public Rarity rarity = Rarity.COMMON;
    public int bought;
    /** 需求 7/11：该物品当日的可购买上限（来自管理员配置的数量，按物品区分）。 */
    public int limit = 1;
    /**
     * 生成这条报价的商品池条目的稳定 ID（{@link ConfiguredOffer#entryId}，需求 2.1）。
     * 空串表示未记录（旧存档），此时按物品回查池条目，与旧版行为一致。
     * 只在非空时写入存档键 {@code sourceOfferId}。
     */
    public String sourceOfferId = "";

    /**
     * 仅客户端使用：该条目当前是否被访问策略锁定（服务端快照键 {@code accessLocked}）。
     * 不进存档（{@link #save} 不写这两个字段），服务端重建条目时一律从快照重新下发。
     */
    public transient boolean accessLocked;
    /** 仅客户端使用：锁定原因（服务端已序列化为 JSON 文本，界面解析后显示）。 */
    public transient String lockReason = "";
    /** 仅客户端使用：该条目在服务端 account.dailyShop 中的原始下标（HIDDEN 剥离后与列表位置不同）。 */
    public transient int serverIndex = -1;
    /** 仅客户端使用：是否已翻开（服务端按条目下发，不再依赖列表位置）。 */
    public transient boolean flipped;
    public DailyShopEntry() {
    }

    public DailyShopEntry(ItemStack stack, long price, Rarity rarity) {
        this(stack, PriceSpec.star(price), rarity);
    }

    public DailyShopEntry(ItemStack stack, PriceSpec priceSpec, Rarity rarity) {
        this.stack = stack;
        setPriceSpec(priceSpec);
        this.rarity = rarity;
    }

    public void setPriceSpec(PriceSpec spec) {
        this.priceSpec = spec == null ? PriceSpec.ZERO : spec;
        this.price = this.priceSpec.supportsStar() ? this.priceSpec.starPrice : 0L;
    }

    public PriceSpec resolvePriceSpec() {
        if (priceSpec == null) {
            return PriceSpec.star(price);
        }
        if (priceSpec.mode == PriceSpec.CurrencyMode.STAR_ONLY && priceSpec.starPrice != price) {
            return PriceSpec.star(price);
        }
        return priceSpec;
    }

    public int remaining() {
        return Math.max(0, limit - bought);
    }

    public CompoundTag save(HolderLookup.Provider registries) {
        CompoundTag tag = ShopNbt.saveStack(stack, registries);
        resolvePriceSpec().writeToParent(tag, "priceSpec", "price");
        tag.putString("rarity", rarity.id());
        tag.putInt("bought", bought);
        tag.putInt("limit", limit);
        if (!EntryIds.isBlank(sourceOfferId)) {
            tag.putString("sourceOfferId", sourceOfferId);
        }
        return tag;
    }

    public static DailyShopEntry load(CompoundTag tag, HolderLookup.Provider registries) {
        DailyShopEntry entry = new DailyShopEntry();
        entry.stack = ShopNbt.loadStack(tag, registries);
        entry.setPriceSpec(PriceSpec.readFromParent(tag, "priceSpec", "price"));
        entry.rarity = Rarity.byId(tag.getString("rarity"));
        entry.bought = tag.getInt("bought");
        // 兼容旧存档：没有 limit 时退回品质默认上限，保证已有数据仍可玩。
        entry.limit = tag.contains("limit") ? tag.getInt("limit") : entry.rarity.purchaseLimit();
        // 旧存档没有 sourceOfferId：读成空串（按物品回查池条目）。
        entry.sourceOfferId = tag.getString("sourceOfferId");
        return entry;
    }
}

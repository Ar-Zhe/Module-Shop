package cn.autoforged.module_shop.client;

import cn.autoforged.module_shop.data.DailyBuybackEntry;
import cn.autoforged.module_shop.data.DailyShopEntry;
import net.minecraft.nbt.CompoundTag;

/**
 * 每日商店/收购请求的寻址：同时带列表位置（旧服务端兼容）与原始池下标/稳定 ID。
 *
 * <p>需求 8.1：HIDDEN 条目已被服务端剥离，列表位置不再等于 account 列表下标，
 * 服务端按 serverIndex + entryId 校验，陈旧请求会被拒绝并要求重选。</p>
 */
public final class DailyAddressing {

    private DailyAddressing() {
    }

    public static void shop(CompoundTag tag, DailyShopEntry entry, int listIndex) {
        tag.putInt("index", listIndex);
        if (entry != null) {
            tag.putInt("serverIndex", entry.serverIndex >= 0 ? entry.serverIndex : listIndex);
            if (entry.sourceOfferId != null && !entry.sourceOfferId.isBlank()) {
                tag.putString("entryId", entry.sourceOfferId);
            }
        }
    }

    public static void buyback(CompoundTag tag, DailyBuybackEntry entry, int listIndex) {
        tag.putInt("index", listIndex);
        if (entry != null) {
            tag.putInt("serverIndex", entry.serverIndex >= 0 ? entry.serverIndex : listIndex);
            if (entry.sourceOfferId != null && !entry.sourceOfferId.isBlank()) {
                tag.putString("entryId", entry.sourceOfferId);
            }
        }
    }
}

package cn.autoforged.module_shop.api.catalog;

import java.util.Objects;
import net.minecraft.world.item.ItemStack;

/**
 * 只读：商品目录里的一件商品定义（见 {@link ShopCatalogApi}）。
 *
 * <p>构造时复制 {@code stack}，{@link #stack()} 每次再返回新副本：修改拿到的物品不会影响本视图，也不会影响商店数据。
 *
 * @param scope 所属商店范围（不能为 {@code null}）
 * @param entryId 商品稳定 ID，重启与配置变更后保持不变；{@code null} 视为空串
 * @param stack 商品物品；{@code null} 视为 {@link ItemStack#EMPTY}
 * @param price 单价（星币）
 * @param stock 库存或数量上限（按商品定义，不含玩家个人进度）；{@link #unlimited()} 为 true 时无意义
 * @param unlimited 是否无限量供应
 * @since API 1.6
 */
public record CatalogEntryView(ShopScope scope, String entryId, ItemStack stack,
                               long price, int stock, boolean unlimited) {
    public CatalogEntryView {
        Objects.requireNonNull(scope, "scope");
        entryId = entryId == null ? "" : entryId;
        stack = stack == null ? ItemStack.EMPTY : stack.copy();
    }

    /** 商品物品的副本（每次调用返回新对象，可随意修改）。 */
    @Override
    public ItemStack stack() {
        return this.stack.copy();
    }
}

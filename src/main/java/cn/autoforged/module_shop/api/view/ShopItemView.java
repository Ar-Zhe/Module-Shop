package cn.autoforged.module_shop.api.view;

import java.util.Objects;

import net.minecraft.world.item.ItemStack;

/**
 * 只读：一件商品/收购项。
 *
 * <p>1.6 起新增商品稳定 ID：{@link #entryId()} 跨重启、跨配置变更保持不变，附属模组用它绑定标签与条件；
 * {@link #id()} 仍是模块内临时标识（如 {@code daily-3}、{@code mall-7}），会随列表顺序变化，只用于界面定位。
 */
public final class ShopItemView {
    private final String id;
    private final String entryId;
    private final ItemStack stack;
    private final long price;
    private final int stock;
    private final boolean unlimited;

    /** 兼容旧签名：不携带稳定 ID（{@link #entryId()} 为空串）。 */
    public ShopItemView(String id, ItemStack stack, long price, int stock, boolean unlimited) {
        this(id, "", stack, price, stock, unlimited);
    }

    /**
     * @param id 模块内标识（如 {@code daily-3}、{@code mall-7}）
     * @param entryId 商品稳定 ID；未知时传空串
     * @param stack 展示用物品（**请当只读**，不要修改）
     * @param price 单价（星币）
     * @param stock 剩余数量；{@code unlimited} 为 true 时无意义
     * @param unlimited 是否无限量供应
     */
    public ShopItemView(String id, String entryId, ItemStack stack, long price, int stock, boolean unlimited) {
        this.id = id == null ? "" : id;
        this.entryId = entryId == null ? "" : entryId;
        this.stack = stack == null ? ItemStack.EMPTY : stack;
        this.price = price;
        this.stock = stock;
        this.unlimited = unlimited;
    }

    public String id() {
        return id;
    }

    /** 商品稳定 ID（1.6 新增）；旧数据/未分配时为空串。 */
    public String entryId() {
        return entryId;
    }

    public ItemStack stack() {
        return stack;
    }

    public long price() {
        return price;
    }

    public int stock() {
        return stock;
    }

    public boolean unlimited() {
        return unlimited;
    }

    /** 是否还能买/卖。 */
    public boolean available() {
        return unlimited || stock > 0;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ShopItemView other)) {
            return false;
        }
        return price == other.price
                && stock == other.stock
                && unlimited == other.unlimited
                && id.equals(other.id)
                && entryId.equals(other.entryId)
                && Objects.equals(stack, other.stack);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, entryId, stack, price, stock, unlimited);
    }

    @Override
    public String toString() {
        return "ShopItemView[id=" + id + ", entryId=" + entryId + ", stack=" + stack
                + ", price=" + price + ", stock=" + stock + ", unlimited=" + unlimited + "]";
    }
}

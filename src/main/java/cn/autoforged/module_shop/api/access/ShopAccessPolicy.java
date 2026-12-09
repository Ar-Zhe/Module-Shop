package cn.autoforged.module_shop.api.access;

import cn.autoforged.module_shop.api.catalog.ShopScope;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * 服务端访问判定 SPI：让附属参与「某玩家能否看到 / 购买某件商品」的判定。
 *
 * <p>用 {@link ShopAccessRegistry#register} 注册（同一实例重复注册会被忽略）。主模组在这些地方询问策略：
 * 商店快照下发与每日抽卡传 {@code authoritative = false}，购买 / 收购扣款前的终审传 {@code authoritative = true}。
 *
 * <p>实现约定：
 * <ul>
 *     <li>只做判定：不修改参数、不阻塞、不做 IO。打开商店时每件商品都会调用一次，必须足够快；</li>
 *     <li>抛出的任何异常（含 {@link LinkageError}）都会被主模组捕获并按 {@link AccessDecision#ALLOW} 处理，
 *     返回 {@code null} 同样按 {@code ALLOW} 处理；</li>
 *     <li>与本策略无关的商品（例如没有绑定条件）应返回 {@link AccessDecision#ALLOW}，保持商品原有行为。</li>
 * </ul>
 *
 * @since API 1.6
 */
public interface ShopAccessPolicy {
    /**
     * 判定 {@code player} 对某件商品的访问状态。
     *
     * @param player        要判定的玩家
     * @param scope         商品所在的商店
     * @param entryId       商品稳定 ID；旧数据尚未补齐时可能为空串
     * @param stack         商品物品（只读，不要修改）
     * @param authoritative {@code false}：快照 / 抽卡，可以使用缓存、容忍短暂陈旧；
     *                      {@code true}：购买 / 收购终审，必须使用最新的权威数据
     * @return 判定结果
     */
    AccessDecision evaluate(ServerPlayer player, ShopScope scope, String entryId, ItemStack stack,
            boolean authoritative);

    /**
     * 影响 {@code player} 在 {@code scope} 中可见性的全部输入的摘要。
     *
     * <p>输入不变时必须返回相同的值；任一输入（例如玩家资格、商品的条件绑定）变化时应返回不同的值。
     * 主模组把它混入购物城增量下发的指纹，值变化时向该玩家重推商品列表。
     *
     * @return 64 位摘要
     */
    long playerViewFingerprint(ServerPlayer player, ShopScope scope);
}

package cn.autoforged.module_shop.api.catalog;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 商品目录**只读**查询 API：按 {@link ShopScope} 列出商品定义及其稳定 ID。
 *
 * <p>目录面向**商品定义**，即管理员配置的商品池：{@link ShopScope#MALL} 为购物城商品池，
 * {@link ShopScope#DAILY_SHOP} / {@link ShopScope#DAILY_BUYBACK} 为每日商店 / 每日收购的配置池。
 * 玩家每天抽到的商品由配置池派生，不在这里列出（需要时用 {@link cn.autoforged.module_shop.api.ShopApi}）。
 *
 * <p>本接口**不做访问判定**：返回管理视角的全量，不按玩家过滤。
 *
 * <p>线程：只在服务端主线程调用。入口为 {@code ModuleShopApi.catalog()}。
 *
 * @since API 1.6
 */
public interface ShopCatalogApi {
    /**
     * 某个商店范围内的全部商品（管理视角全量）。
     *
     * @return 只读快照；没有商品时返回空列表
     */
    List<CatalogEntryView> entries(ShopScope scope);

    /**
     * 按稳定 ID 查找某个商店范围内的商品。
     *
     * @param entryId 商品稳定 ID（见 {@link CatalogEntryView#entryId()}）
     * @return {@code entryId} 为空或不属于该商店范围时返回 {@link Optional#empty()}
     */
    Optional<CatalogEntryView> find(ShopScope scope, String entryId);

    /**
     * 请求重算该玩家可见的商品，并**静默**重推商店快照（只更新数据，不打开或切换界面）。
     *
     * <p>不立即发送：同一 tick 内的多次请求合并，在 tick 末尾统一下发。玩家不在线时忽略。
     */
    void invalidatePlayerView(UUID playerId);

    /** 请求对所有在线玩家静默重推商店快照（合并方式同 {@link #invalidatePlayerView}）。 */
    void invalidateAllViews();
}

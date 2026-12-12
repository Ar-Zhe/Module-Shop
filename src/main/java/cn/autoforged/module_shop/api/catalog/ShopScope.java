package cn.autoforged.module_shop.api.catalog;

/**
 * 商品所属的商店范围。
 *
 * <p>用于 {@link ShopCatalogApi} 目录查询与 {@link CatalogEntryView#scope()}，
 * 也供访问判定、目录变更事件等按商店区分的扩展点使用。
 *
 * @since API 1.6
 */
public enum ShopScope {
    /** 购物城（服务器常驻商品池）。 */
    MALL,
    /** 每日商店（玩家每天从这个配置池抽取出售商品）。 */
    DAILY_SHOP,
    /** 每日收购（玩家每天从这个配置池抽取收购项）。 */
    DAILY_BUYBACK
}

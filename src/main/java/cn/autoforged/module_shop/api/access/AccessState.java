package cn.autoforged.module_shop.api.access;

/**
 * 某玩家对某件商品的访问状态，严格程度 {@code HIDDEN > LOCKED > ALLOW}。
 *
 * @since API 1.6
 */
public enum AccessState {
    /** 正常显示，可以购买 / 出售（没有策略或商品未绑定条件时的默认值）。 */
    ALLOW,
    /** 照常下发给玩家但标记为锁定：看得到，不能购买 / 出售。 */
    LOCKED,
    /** 服务端剥离：不向该玩家下发这件商品的任何数据，每日抽卡时也排除。 */
    HIDDEN
}

package cn.autoforged.module_shop.shop;

import cn.autoforged.module_shop.api.catalog.ShopScope;
import cn.autoforged.module_shop.api.event.ApiEvents;
import cn.autoforged.module_shop.api.event.ShopCatalogChangedEvent;
import java.util.Collection;
import java.util.List;

/**
 * 商品目录变更事件的统一发布口（内部使用）。
 *
 * <p>只在对应改动**已经生效**后调用：管理员增删改分别发布 {@code ADDED} / {@code REMOVED} / {@code UPDATED}，
 * 批量导入与 {@code /shop reload}、模板导入发布 {@code RELOADED}（空 ID 列表表示整池变化）。
 * 发布异常由 {@link ApiEvents#post} 吞掉，绝不会破坏已完成的改动。
 */
public final class CatalogEvents {
    private CatalogEvents() {
    }

    public static void added(ShopScope scope, Collection<String> entryIds) {
        publish(scope, ShopCatalogChangedEvent.Kind.ADDED, entryIds);
    }

    public static void removed(ShopScope scope, Collection<String> entryIds) {
        publish(scope, ShopCatalogChangedEvent.Kind.REMOVED, entryIds);
    }

    public static void updated(ShopScope scope, Collection<String> entryIds) {
        publish(scope, ShopCatalogChangedEvent.Kind.UPDATED, entryIds);
    }

    /** 整池变化：监听者应按整池失效处理。 */
    public static void reloaded(ShopScope scope) {
        publish(scope, ShopCatalogChangedEvent.Kind.RELOADED, List.of());
    }

    private static void publish(ShopScope scope, ShopCatalogChangedEvent.Kind kind, Collection<String> entryIds) {
        if (scope == null || kind == null) {
            return;
        }
        // 商品池变了 → 让跨存档镜像在下一个 tick 重写一次（见 CatalogSync）。
        // 放在这里而不是各调用点，是为了保证所有增删改 / 批量导入 / 模板导入 / 热重载都覆盖到。
        CatalogSync.markDirty();
        ApiEvents.post(new ShopCatalogChangedEvent(scope, kind, entryIds));
    }
}

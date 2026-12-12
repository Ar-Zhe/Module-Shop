package cn.autoforged.module_shop.api.event;

import cn.autoforged.module_shop.api.catalog.ShopScope;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.minecraftforge.eventbus.api.Event;

/**
 * 商品目录已变化（**改动生效之后**发布，通知型，不可取消）。
 *
 * <p>范围是购物城、每日商店、每日回收三个配置池，即管理员可打标签的商品定义（玩家的每日实例由它们派生）。
 * 触发点：导入、管理员增删改、{@code /shop reload}、模板导入；由服务端在业务成功后经
 * {@link ApiEvents#post(Event)} 发布。附属可据此失效与这些商品相关的缓存或索引。
 *
 * <p>{@link #affectedEntryIds()} 是受影响商品的稳定 ID（池条目的 {@code entryId}，与只读目录
 * {@code ShopCatalogApi} 中的 {@code entryId} 一致），为不可变列表。{@link Kind#RELOADED} 时可以为空列表，
 * 表示该商店整池变化，监听者应按整池失效处理。
 *
 * <p>监听器**不能**通过本事件撤销改动；异常会被捕获并记录，不影响已完成的改动。
 *
 * @since API 1.6
 */
public final class ShopCatalogChangedEvent extends Event {
    /** {@link #toString()} 最多列出的 ID 个数：{@link ApiEvents#post(Event)} 会把事件写进日志，大批量导入时不刷屏。 */
    private static final int LOG_ID_LIMIT = 5;

    /** 变化类型。 */
    public enum Kind {
        /** 新增了商品。 */
        ADDED,
        /** 删除了商品。 */
        REMOVED,
        /** 已有商品被修改。 */
        UPDATED,
        /** 整池重载（如 {@code /shop reload}、模板导入）；{@link #affectedEntryIds()} 可为空列表，表示整池变化。 */
        RELOADED
    }

    private final ShopScope scope;
    private final Kind kind;
    private final List<String> affectedEntryIds;

    /**
     * @param scope 发生变化的商店（发布方保证非 {@code null}）
     * @param kind 变化类型；{@code null} 按 {@link Kind#RELOADED}（整池变化）处理
     * @param affectedEntryIds 受影响商品的 {@code entryId}；{@code null} 视为空列表，其中的 {@code null} 与空白 ID 被忽略
     */
    public ShopCatalogChangedEvent(ShopScope scope, Kind kind, Collection<String> affectedEntryIds) {
        this.scope = scope;
        this.kind = kind == null ? Kind.RELOADED : kind;
        this.affectedEntryIds = copyIds(affectedEntryIds);
    }

    /** 发生变化的商店。 */
    public ShopScope scope() {
        return this.scope;
    }

    /** 变化类型。 */
    public Kind kind() {
        return this.kind;
    }

    /** 受影响商品的 {@code entryId}（不可变列表，保持发布时的顺序）；{@link Kind#RELOADED} 时可为空列表，表示整池变化。 */
    public List<String> affectedEntryIds() {
        return this.affectedEntryIds;
    }

    private static List<String> copyIds(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                out.add(id);
            }
        }
        return List.copyOf(out);
    }

    @Override
    public String toString() {
        int size = this.affectedEntryIds.size();
        String ids = size <= LOG_ID_LIMIT
                ? this.affectedEntryIds.toString()
                : "[" + String.join(", ", this.affectedEntryIds.subList(0, LOG_ID_LIMIT)) + ", ...]";
        return "ShopCatalogChanged(" + this.scope + " " + this.kind + " ids(" + size + ")=" + ids + ")";
    }
}

package cn.autoforged.module_shop.shop;

import cn.autoforged.module_shop.api.access.AccessDecision;
import cn.autoforged.module_shop.api.access.AccessState;
import cn.autoforged.module_shop.api.access.ShopAccessRegistry;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * 访问过滤的内部小工具：把「一件商品能不能给这个玩家看」的判定从下发代码里抽出来。
 *
 * <p>约定（与 API 文档一致）：
 * <ul>
 *     <li>没有任何 {@link ShopAccessRegistry} 策略时，列表原样返回，判定函数一次都不调用；</li>
 *     <li>管理端视图（{@code adminView = true}）不过滤，管理员始终看到全部商品；</li>
 *     <li>{@link AccessState#HIDDEN} 的条目从列表里剥离，但其原始下标仍保留给可见条目，
 *     客户端按下标定位商品时不会错位；</li>
 *     <li>{@link AccessState#LOCKED} 的条目保留，带锁定标记与锁定原因；</li>
 *     <li>判定函数返回 {@code null} 或抛异常都按允许处理，绝不因为附属出错而让商品消失。</li>
 * </ul>
 */
public final class AccessFilters {

    private AccessFilters() {
    }

    /**
     * 一条保留下来的商品。
     *
     * @param index     在原列表中的下标（过滤只删除条目，不改下标）
     * @param value     原始条目
     * @param locked    可见但被锁定（不能购买 / 出售）
     * @param lockReason 锁定原因（可能为 {@code null}，表示使用默认锁定提示）
     */
    public record Visible<E>(int index, E value, boolean locked, @Nullable Component lockReason) {
    }

    /** 单件商品的判定函数。 */
    @FunctionalInterface
    public interface Decider<E> {
        @Nullable
        AccessDecision decide(int index, E value);
    }

    /** 当前是否需要过滤：管理端不过滤，且没有注册任何策略时也不过滤。 */
    public static boolean shouldFilter(boolean adminView) {
        return !adminView && ShopAccessRegistry.hasPolicies();
    }

    /**
     * 判定结果是否代表「可以正常购买/出售」。
     *
     * <p>{@link AccessState#LOCKED} 与 {@link AccessState#HIDDEN} 都不算可交易：
     * 购物城保留 LOCKED 条目并展示锁标；每日商店/每日收购只接受 ALLOW，
     * 避免把玩家买不到的条目刷新进当日列表。
     */
    public static boolean playable(@Nullable AccessDecision decision) {
        return decision == null || decision.state() == AccessState.ALLOW;
    }

    /**
     * 过滤一件列表。
     *
     * @param source       原始列表（只读，不会被修改）
     * @param applyFilters 是否真的过滤；由 {@link #shouldFilter(boolean)} 计算，测试里可直接指定
     * @param decider      单件判定函数
     */
    public static <E> List<Visible<E>> resolve(List<E> source, boolean applyFilters, Decider<E> decider) {
        List<Visible<E>> out = new ArrayList<>(source.size());
        for (int i = 0; i < source.size(); i++) {
            E value = source.get(i);
            if (!applyFilters) {
                out.add(new Visible<>(i, value, false, null));
                continue;
            }
            AccessDecision decision;
            try {
                decision = decider.decide(i, value);
            } catch (Throwable t) {
                // 附属判定出错不能让商品凭空消失：退回允许。
                decision = AccessDecision.ALLOW;
            }
            if (decision == null || decision.state() == AccessState.ALLOW) {
                out.add(new Visible<>(i, value, false, null));
            } else if (decision.state() == AccessState.LOCKED) {
                out.add(new Visible<>(i, value, true, decision.lockReason()));
            }
            // HIDDEN：服务端剥离，不向该玩家下发。
        }
        return out;
    }

    /** 把锁定原因序列化成 JSON 文本（客户端用 {@link #parseLockReason} 还原）；失败时退回纯文本。 */
    @Nullable
    public static String lockReasonJson(@Nullable Component reason, @Nullable HolderLookup.Provider registries) {
        if (reason == null) {
            return null;
        }
        if (registries != null) {
            try {
                return Component.Serializer.toJson(reason, registries);
            } catch (Throwable ignored) {
                // 含非常规组件的文本可能无法序列化，退回纯文本。
            }
        }
        try {
            return reason.getString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 还原 {@link #lockReasonJson} 的结果；解析失败时按纯文本显示。 */
    @Nullable
    public static Component parseLockReason(@Nullable String json, @Nullable HolderLookup.Provider registries) {
        if (json == null || json.isBlank()) {
            return null;
        }
        if (registries != null) {
            try {
                Component parsed = Component.Serializer.fromJson(json, registries);
                if (parsed != null) {
                    return parsed;
                }
            } catch (Throwable ignored) {
                // 不是 JSON（旧数据 / 纯文本回退）：按文本显示。
            }
        }
        return Component.literal(json);
    }
}

package cn.autoforged.module_shop.api.access;

import java.util.Objects;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * 一次访问判定的结果。
 *
 * @param state      访问状态（不能为 {@code null}）
 * @param lockReason 展示给玩家的锁定原因：只在 {@link AccessState#LOCKED} 时保留，其它状态一律置为 {@code null}；
 *                   锁定但没有原因时显示默认锁定提示
 * @since API 1.6
 */
public record AccessDecision(AccessState state, @Nullable Component lockReason) {
    /** 允许（共享实例）。 */
    public static final AccessDecision ALLOW = new AccessDecision(AccessState.ALLOW, null);

    private static final AccessDecision HIDDEN = new AccessDecision(AccessState.HIDDEN, null);

    public AccessDecision {
        Objects.requireNonNull(state, "state");
        if (state != AccessState.LOCKED) {
            lockReason = null;
        }
    }

    /** 锁定：玩家看得到但不能购买 / 出售；{@code reason} 为 {@code null} 时显示默认锁定提示。 */
    public static AccessDecision locked(@Nullable Component reason) {
        return new AccessDecision(AccessState.LOCKED, reason);
    }

    /** 隐藏：服务端剥离，不向该玩家下发（共享实例）。 */
    public static AccessDecision hidden() {
        return HIDDEN;
    }
}

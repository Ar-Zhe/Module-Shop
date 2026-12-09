package cn.autoforged.module_shop.api;

import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

/**
 * 管理员权限查询（API 1.6）：供附属模组的服务端处理复用商店的管理员判定，避免各自重写 OP 与密码锁逻辑。
 *
 * <p>这里只有<b>判定</b>，没有解锁/上锁：解锁流程仍由商店自己的界面与服务端动作完成。
 *
 * <p>线程：服务端主线程。入口为 {@link ModuleShopApi#adminAuth()}。
 *
 * @since API 1.6
 */
public interface AdminAuthApi {
    /**
     * 该玩家当前是否<b>可以编辑</b>商店管理员内容：OP 2 级，且管理密码锁未启用或本次会话已解锁。
     *
     * @param player 目标玩家；{@code null} 返回 {@code false}
     */
    boolean canEditAdmin(@Nullable ServerPlayer player);

    /**
     * 编辑前的守卫：不满足条件时会给玩家发提示（并弹出密码框），然后返回 {@code false}。
     *
     * <p>调用方拿到 {@code false} 后应直接放弃这次操作；返回 {@code true} 才继续执行。
     *
     * @param player 目标玩家；{@code null} 返回 {@code false}
     */
    boolean requireUnlockedAdmin(@Nullable ServerPlayer player);
}

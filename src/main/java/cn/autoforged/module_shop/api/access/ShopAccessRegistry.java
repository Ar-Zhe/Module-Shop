package cn.autoforged.module_shop.api.access;

import cn.autoforged.module_shop.api.catalog.ShopScope;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 服务端访问判定注册表：汇总所有已注册的 {@link ShopAccessPolicy}。
 *
 * <ul>
 *     <li>没有注册任何策略时，{@link #evaluate} 直接返回 {@link AccessDecision#ALLOW}，{@link #viewFingerprint}
 *     直接返回 {@code 0}，都不读取参数，商店行为与未安装附属时一致；</li>
 *     <li>多个策略按 {@code HIDDEN > LOCKED > ALLOW} 取最严，锁定原因取注册顺序中第一个 {@code LOCKED} 判定的原因；</li>
 *     <li>策略抛出的任何异常（含 {@link LinkageError}）都会被捕获并按 {@code ALLOW} 处理，不影响购买与收购流程；
 *     同一策略类 60 秒内最多记一条错误日志。</li>
 * </ul>
 *
 * <p>线程安全：注册与查询可以在任意线程并发调用。策略列表写时复制，查询不加锁，每次查询看到的是一份一致的快照。
 *
 * @since API 1.6
 */
public final class ShopAccessRegistry {
    private static final Logger LOG = LoggerFactory.getLogger("module_shop_api/access");
    /** 同一策略类两条异常日志之间的最短间隔。 */
    private static final long FAILURE_LOG_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(60L);
    /** 多策略指纹合成的初值（与购物城视图指纹 {@code mallViewHash} 同一写法：{@code h = 31 * h + x}）。 */
    private static final long FINGERPRINT_SEED = 1125899906842597L;

    /** 已注册的策略（注册顺序）。 */
    private static final CopyOnWriteArrayList<ShopAccessPolicy> POLICIES = new CopyOnWriteArrayList<>();
    /** 串行化「查重 + 追加」，并发注册同一实例也只生效一次。 */
    private static final Object REGISTER_LOCK = new Object();
    /** 策略类名 → 上次记异常日志的时刻（{@link System#nanoTime()}）。 */
    private static final Map<String, Long> LAST_FAILURE_LOG = new ConcurrentHashMap<>();

    private ShopAccessRegistry() {
    }

    /**
     * 注册一个访问判定策略。幂等：同一实例（按引用判断）重复注册会被忽略。
     *
     * @throws NullPointerException {@code policy} 为 {@code null}
     */
    public static void register(ShopAccessPolicy policy) {
        Objects.requireNonNull(policy, "policy");
        synchronized (REGISTER_LOCK) {
            for (ShopAccessPolicy existing : POLICIES) {
                if (existing == policy) {
                    return;
                }
            }
            POLICIES.add(policy);
        }
        LOG.info("[API-access] 已注册访问判定策略 {}", policy.getClass().getName());
    }

    /** 是否注册了任何策略。主模组的接入点先用它短路：没有策略时不做任何额外计算。 */
    public static boolean hasPolicies() {
        return !POLICIES.isEmpty();
    }

    /**
     * 汇总所有策略对某件商品的判定。
     *
     * <p>没有策略时直接返回 {@link AccessDecision#ALLOW}，不读取参数。有策略时按注册顺序逐个询问：
     * 某个策略给出 {@code HIDDEN} 就立即返回隐藏，之后的策略不再询问；否则返回第一个 {@code LOCKED} 判定（带它的锁定原因）；
     * 都允许时返回 {@link AccessDecision#ALLOW}。策略抛异常或返回 {@code null} 都按 {@code ALLOW} 计，其余策略照常询问。
     */
    public static AccessDecision evaluate(ServerPlayer player, ShopScope scope, String entryId, ItemStack stack,
            boolean authoritative) {
        if (POLICIES.isEmpty()) {
            return AccessDecision.ALLOW;
        }
        AccessDecision firstLocked = null;
        for (ShopAccessPolicy policy : POLICIES) {
            AccessDecision decision;
            try {
                decision = policy.evaluate(player, scope, entryId, stack, authoritative);
            } catch (Throwable error) {
                reportFailure(policy, "evaluate", "已按 ALLOW 处理", scope, entryId, error);
                continue;
            }
            if (decision == null) {
                continue;
            }
            if (decision.state() == AccessState.HIDDEN) {
                return AccessDecision.hidden();
            }
            if (decision.state() == AccessState.LOCKED && firstLocked == null) {
                firstLocked = decision;
            }
        }
        return firstLocked == null ? AccessDecision.ALLOW : firstLocked;
    }

    /**
     * 把所有策略的 {@link ShopAccessPolicy#playerViewFingerprint} 合成一个 64 位指纹。
     *
     * <p>没有策略时直接返回 {@code 0}，不读取参数。有策略时按注册顺序计算 {@code h = 31 * h + fingerprint}：
     * 策略和各自的指纹不变时结果不变；只有一个策略的指纹变化时结果一定变化（31 为奇数，乘法在 64 位上可逆）。
     * 策略抛异常时它的指纹按 {@code 0} 计。
     */
    public static long viewFingerprint(ServerPlayer player, ShopScope scope) {
        if (POLICIES.isEmpty()) {
            return 0L;
        }
        long h = FINGERPRINT_SEED;
        for (ShopAccessPolicy policy : POLICIES) {
            long fingerprint;
            try {
                fingerprint = policy.playerViewFingerprint(player, scope);
            } catch (Throwable error) {
                reportFailure(policy, "playerViewFingerprint", "指纹按 0 计", scope, "-", error);
                fingerprint = 0L;
            }
            h = 31L * h + fingerprint;
        }
        return h;
    }

    /** 记录策略异常：同一策略类 60 秒内最多一条。记日志本身出错也不外抛，不能拖垮交易。 */
    private static void reportFailure(ShopAccessPolicy policy, String call, String fallback,
            @Nullable ShopScope scope, @Nullable String entryId, Throwable error) {
        try {
            String name = policy.getClass().getName();
            if (!tryAcquireLogSlot(name)) {
                return;
            }
            LOG.error("[API-access] 访问判定策略 {} 的 {} 抛出异常，{}（scope={}，entryId={}；同一策略 60 秒内只记一条）",
                    name, call, fallback, scope, entryId, error);
        } catch (Throwable ignored) {
            // 日志失败同样忽略。
        }
    }

    /** 按策略类名节流：距上次记录不足 60 秒时返回 {@code false}；并发时同一时间窗内只有一个线程拿到。 */
    private static boolean tryAcquireLogSlot(String key) {
        long now = System.nanoTime();
        Long last = LAST_FAILURE_LOG.get(key);
        if (last == null) {
            return LAST_FAILURE_LOG.putIfAbsent(key, now) == null;
        }
        return now - last >= FAILURE_LOG_INTERVAL_NANOS && LAST_FAILURE_LOG.replace(key, last, now);
    }

    /** 仅供本包的单元测试在用例结束时清空注册表与日志节流状态，不属于公共 API。 */
    static void clearForTests() {
        synchronized (REGISTER_LOCK) {
            POLICIES.clear();
        }
        LAST_FAILURE_LOG.clear();
    }
}

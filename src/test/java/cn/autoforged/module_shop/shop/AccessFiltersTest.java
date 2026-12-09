package cn.autoforged.module_shop.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.autoforged.module_shop.api.access.AccessDecision;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class AccessFiltersTest {

    @Test
    void noFilterKeepsListVerbatimAndNeverCallsDecider() {
        AtomicInteger calls = new AtomicInteger();
        List<AccessFilters.Visible<String>> out = AccessFilters.resolve(List.of("a", "b"), false, (i, v) -> {
            calls.incrementAndGet();
            return AccessDecision.hidden();
        });
        assertEquals(2, out.size());
        assertEquals("a", out.get(0).value());
        assertEquals("b", out.get(1).value());
        assertEquals(0, out.get(0).index());
        assertEquals(1, out.get(1).index());
        assertFalse(out.get(0).locked());
        assertFalse(out.get(1).locked());
        assertEquals(0, calls.get(), "不过滤时判定函数不应被调用");
    }

    @Test
    void hiddenEntriesAreStrippedButIndexesStayOriginal() {
        List<String> source = List.of("keep0", "hide1", "keep2");
        List<AccessFilters.Visible<String>> out = AccessFilters.resolve(source, true, (i, v) ->
                i == 1 ? AccessDecision.hidden() : AccessDecision.ALLOW);
        assertEquals(2, out.size());
        assertEquals("keep0", out.get(0).value());
        assertEquals(0, out.get(0).index());
        assertEquals("keep2", out.get(1).value());
        assertEquals(2, out.get(1).index(), "过滤不重排下标，客户端按下标定位不会错位");
        assertFalse(out.get(1).locked());
    }

    @Test
    void lockedEntriesStayVisibleWithReason() {
        Component reason = Component.literal("需要 VIP");
        List<AccessFilters.Visible<String>> out = AccessFilters.resolve(List.of("vip"), true, (i, v) ->
                AccessDecision.locked(reason));
        assertEquals(1, out.size());
        assertTrue(out.get(0).locked());
        assertSame(reason, out.get(0).lockReason());
    }

    @Test
    void lockedWithoutReasonIsStillLocked() {
        List<AccessFilters.Visible<String>> out = AccessFilters.resolve(List.of("x"), true, (i, v) ->
                AccessDecision.locked(null));
        assertTrue(out.get(0).locked());
        assertNull(out.get(0).lockReason());
    }

    @Test
    void deciderFailureOrNullFallsBackToAllow() {
        List<AccessFilters.Visible<String>> throwing = AccessFilters.resolve(List.of("x"), true, (i, v) -> {
            throw new IllegalStateException("boom");
        });
        assertEquals(1, throwing.size());
        assertFalse(throwing.get(0).locked());

        List<AccessFilters.Visible<String>> nulled = AccessFilters.resolve(List.of("y"), true, (i, v) -> null);
        assertEquals(1, nulled.size());
        assertFalse(nulled.get(0).locked());
    }

    @Test
    void shouldFilterRespectsAdminView() {
        // 管理端永不过滤；本测试未注册任何策略，普通视图也不过过滤。
        assertFalse(AccessFilters.shouldFilter(true));
        assertFalse(AccessFilters.shouldFilter(false));
    }

    @Test
    void playableOnlyAllowsAllow() {
        assertTrue(AccessFilters.playable(null), "没有策略/没有判定时视为可交易");
        assertTrue(AccessFilters.playable(AccessDecision.ALLOW));
        assertFalse(AccessFilters.playable(AccessDecision.locked(Component.literal("需要 VIP"))),
                "锁定条目在每日列表中不可交易");
        assertFalse(AccessFilters.playable(AccessDecision.hidden()));
    }

    @Test
    void lockReasonJsonRoundTripsPlainText() {
        assertEquals("需要 VIP", AccessFilters.lockReasonJson(Component.literal("需要 VIP"), null));
        assertNull(AccessFilters.lockReasonJson(null, null));
        assertNull(AccessFilters.parseLockReason(null, null));
        assertEquals("需要 VIP", AccessFilters.parseLockReason("需要 VIP", null).getString());
    }
}

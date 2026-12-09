package cn.autoforged.module_shop.api.access;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.autoforged.module_shop.api.catalog.ShopScope;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ShopAccessRegistryTest {

    @AfterEach
    void cleanup() {
        ShopAccessRegistry.clearForTests();
    }

    private static ShopAccessPolicy allowing(AtomicInteger calls) {
        return new ShopAccessPolicy() {
            @Override
            public AccessDecision evaluate(ServerPlayer player, ShopScope scope, String entryId, ItemStack stack,
                    boolean authoritative) {
                calls.incrementAndGet();
                return AccessDecision.ALLOW;
            }

            @Override
            public long playerViewFingerprint(ServerPlayer player, ShopScope scope) {
                return 7L;
            }
        };
    }

    private static ShopAccessPolicy returning(AccessDecision decision) {
        return new ShopAccessPolicy() {
            @Override
            public AccessDecision evaluate(ServerPlayer player, ShopScope scope, String entryId, ItemStack stack,
                    boolean authoritative) {
                return decision;
            }

            @Override
            public long playerViewFingerprint(ServerPlayer player, ShopScope scope) {
                return 11L;
            }
        };
    }

    @Test
    void withoutPoliciesEverythingIsAllowedEvenWithNullArguments() {
        assertFalse(ShopAccessRegistry.hasPolicies());
        AccessDecision decision = ShopAccessRegistry.evaluate(null, ShopScope.MALL, null, null, true);
        assertSame(AccessDecision.ALLOW, decision);
        assertEquals(0L, ShopAccessRegistry.viewFingerprint(null, ShopScope.MALL));
    }

    @Test
    void hiddenWinsOverLockedAndFirstLockReasonIsKept() {
        Component first = Component.literal("first");
        ShopAccessRegistry.register(returning(AccessDecision.ALLOW));
        ShopAccessRegistry.register(returning(AccessDecision.locked(first)));
        ShopAccessRegistry.register(returning(AccessDecision.hidden()));
        assertEquals(AccessState.HIDDEN,
                ShopAccessRegistry.evaluate(null, ShopScope.MALL, "e-1", null, false).state());
    }

    @Test
    void lockedAggregatesAndKeepsFirstReason() {
        Component first = Component.literal("first");
        ShopAccessRegistry.register(returning(AccessDecision.ALLOW));
        ShopAccessRegistry.register(returning(AccessDecision.locked(first)));
        ShopAccessRegistry.register(returning(AccessDecision.locked(Component.literal("second"))));
        AccessDecision decision = ShopAccessRegistry.evaluate(null, ShopScope.MALL, "e-1", null, false);
        assertEquals(AccessState.LOCKED, decision.state());
        assertSame(first, decision.lockReason());
    }

    @Test
    void throwingPolicyIsTreatedAsAllowAndOthersStillRun() {
        AtomicInteger calls = new AtomicInteger();
        ShopAccessRegistry.register(new ShopAccessPolicy() {
            @Override
            public AccessDecision evaluate(ServerPlayer player, ShopScope scope, String entryId, ItemStack stack,
                    boolean authoritative) {
                throw new IllegalStateException("boom");
            }

            @Override
            public long playerViewFingerprint(ServerPlayer player, ShopScope scope) {
                return 1L;
            }
        });
        ShopAccessRegistry.register(allowing(calls));
        AccessDecision decision = ShopAccessRegistry.evaluate(null, ShopScope.MALL, "e-1", null, false);
        assertEquals(AccessState.ALLOW, decision.state());
        assertEquals(1, calls.get(), "抛异常的策略不能阻止后面的策略执行");
    }

    @Test
    void linkageErrorIsTreatedAsAllow() {
        ShopAccessRegistry.register(new ShopAccessPolicy() {
            @Override
            public AccessDecision evaluate(ServerPlayer player, ShopScope scope, String entryId, ItemStack stack,
                    boolean authoritative) {
                throw new LinkageError("missing mod class");
            }

            @Override
            public long playerViewFingerprint(ServerPlayer player, ShopScope scope) {
                return 1L;
            }
        });
        assertEquals(AccessState.ALLOW,
                ShopAccessRegistry.evaluate(null, ShopScope.MALL, "e-1", null, false).state());
    }

    @Test
    void nullDecisionIsTreatedAsAllow() {
        ShopAccessRegistry.register(returning(null));
        assertEquals(AccessState.ALLOW,
                ShopAccessRegistry.evaluate(null, ShopScope.MALL, "e-1", null, false).state());
    }

    @Test
    void duplicateRegistrationIsIgnored() {
        AtomicInteger calls = new AtomicInteger();
        ShopAccessPolicy policy = allowing(calls);
        ShopAccessRegistry.register(policy);
        ShopAccessRegistry.register(policy);
        ShopAccessRegistry.evaluate(null, ShopScope.MALL, "e-1", null, false);
        assertEquals(1, calls.get());
    }

    @Test
    void fingerprintCombinesPolicyValues() {
        ShopAccessRegistry.register(returning(AccessDecision.ALLOW));
        ShopAccessRegistry.register(returning(AccessDecision.locked(null)));
        long expected = 1125899906842597L;
        expected = 31L * expected + 11L;
        expected = 31L * expected + 11L;
        assertEquals(expected, ShopAccessRegistry.viewFingerprint(null, ShopScope.MALL));
        assertTrue(ShopAccessRegistry.hasPolicies());
    }

    @Test
    void clearForTestsResetsRegistry() {
        ShopAccessRegistry.register(returning(AccessDecision.hidden()));
        assertTrue(ShopAccessRegistry.hasPolicies());
        ShopAccessRegistry.clearForTests();
        assertFalse(ShopAccessRegistry.hasPolicies());
        assertEquals(AccessState.ALLOW,
                ShopAccessRegistry.evaluate(null, ShopScope.MALL, "e-1", null, false).state());
    }
}

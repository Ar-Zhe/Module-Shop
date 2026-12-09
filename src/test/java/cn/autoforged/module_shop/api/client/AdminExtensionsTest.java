package cn.autoforged.module_shop.api.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link AdminExtensions} 的注册表语义（需求 2.27）：入口增删、过滤、非法 id、重复注册与容错。 */
class AdminExtensionsTest {
    @BeforeEach
    void setUp() {
        AdminExtensions.clearForTests();
    }

    @AfterEach
    void tearDown() {
        AdminExtensions.clearForTests();
    }

    private static void register(String id, Set<AdminExtensions.AdminMode> modes) {
        AdminExtensions.registerAdminAction(id, () -> Component.literal(id), modes, ctx -> {
        });
    }

    @Test
    void noRegistrationMeansNoEntries() {
        assertTrue(AdminExtensions.actions().isEmpty());
        assertTrue(AdminExtensions.visibleActions("shop", true).isEmpty());
        assertTrue(AdminExtensions.visibleActions("mall", true).isEmpty());
    }

    @Test
    void nonAdminSeesNothing() {
        register("addon_tags", EnumSet.allOf(AdminExtensions.AdminMode.class));
        assertEquals(1, AdminExtensions.actions().size());
        assertTrue(AdminExtensions.visibleActions("shop", false).isEmpty());
        assertTrue(AdminExtensions.visibleActions("mall", false).isEmpty());
        assertTrue(AdminExtensions.visibleActions("buyback", false).isEmpty());
    }

    @Test
    void applicableModesFilterTheList() {
        register("addon_shop", EnumSet.of(AdminExtensions.AdminMode.SHOP));
        register("addon_mall", EnumSet.of(AdminExtensions.AdminMode.MALL, AdminExtensions.AdminMode.BUYBACK));

        assertEquals(List.of("addon_shop"), ids("shop", true));
        assertEquals(List.of("addon_mall"), ids("mall", true));
        assertEquals(List.of("addon_mall"), ids("buyback", true));
        assertTrue(AdminExtensions.visibleActions("shipping", true).isEmpty());
        assertTrue(AdminExtensions.visibleActions("demand", true).isEmpty());
        assertTrue(AdminExtensions.visibleActions(null, true).isEmpty());
        assertTrue(AdminExtensions.visibleActions("", true).isEmpty());
    }

    @Test
    void invalidIdsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> register(null, EnumSet.of(AdminExtensions.AdminMode.SHOP)));
        assertThrows(IllegalArgumentException.class, () -> register("", EnumSet.of(AdminExtensions.AdminMode.SHOP)));
        assertThrows(IllegalArgumentException.class, () -> register("Addon_Tags", EnumSet.of(AdminExtensions.AdminMode.SHOP)));
        assertThrows(IllegalArgumentException.class, () -> register("addon tags", EnumSet.of(AdminExtensions.AdminMode.SHOP)));
        assertThrows(IllegalArgumentException.class,
                () -> register("a" + "b".repeat(48), EnumSet.of(AdminExtensions.AdminMode.SHOP)));
        assertTrue(AdminExtensions.actions().isEmpty());
    }

    @Test
    void emptyModeSetIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> register("addon_tags", EnumSet.noneOf(AdminExtensions.AdminMode.class)));
        assertTrue(AdminExtensions.actions().isEmpty());
    }

    @Test
    void duplicateIdKeepsTheFirstRegistration() {
        AtomicInteger firstCalls = new AtomicInteger();
        AtomicInteger secondCalls = new AtomicInteger();
        AdminExtensions.registerAdminAction("addon_tags", () -> Component.literal("第一次"),
                EnumSet.of(AdminExtensions.AdminMode.SHOP), ctx -> firstCalls.incrementAndGet());
        AdminExtensions.registerAdminAction("addon_tags", () -> Component.literal("第二次"),
                EnumSet.allOf(AdminExtensions.AdminMode.class), ctx -> secondCalls.incrementAndGet());

        assertEquals(1, AdminExtensions.actions().size());
        AdminExtensions.Action action = AdminExtensions.actions().get(0);
        assertEquals("第一次", action.labelText());
        assertTrue(action.click(context(AdminExtensions.AdminMode.SHOP)));
        assertEquals(1, firstCalls.get());
        assertEquals(0, secondCalls.get());
        assertTrue(AdminExtensions.visibleActions("mall", true).isEmpty());
    }

    @Test
    void labelFailureFallsBackToId() {
        AdminExtensions.registerAdminAction("addon_broken", () -> {
            throw new IllegalStateException("boom");
        }, EnumSet.of(AdminExtensions.AdminMode.SHOP), ctx -> {
        });
        assertEquals("addon_broken", AdminExtensions.actions().get(0).labelText());
    }

    @Test
    void clickFailureIsContained() {
        AdminExtensions.registerAdminAction("addon_click", () -> Component.literal("点击"),
                EnumSet.of(AdminExtensions.AdminMode.SHOP), ctx -> {
                    throw new LinkageError("missing dependency");
                });
        assertFalse(AdminExtensions.actions().get(0).click(context(AdminExtensions.AdminMode.SHOP)));
    }

    @Test
    void contextIsPassedThrough() {
        AtomicInteger modeSeen = new AtomicInteger(-1);
        AdminExtensions.registerAdminAction("addon_ctx", () -> Component.literal("ctx"),
                EnumSet.of(AdminExtensions.AdminMode.MALL), ctx -> modeSeen.set(ctx.currentMode().ordinal()));
        AdminExtensions.Action action = AdminExtensions.actions().get(0);
        assertTrue(action.appliesTo(AdminExtensions.AdminMode.MALL));
        assertFalse(action.appliesTo(AdminExtensions.AdminMode.SHOP));
        assertFalse(action.appliesTo(null));
        assertTrue(action.click(context(AdminExtensions.AdminMode.MALL)));
        assertEquals(AdminExtensions.AdminMode.MALL.ordinal(), modeSeen.get());
    }

    @Test
    void actionSnapshotCannotBeMutated() {
        register("addon_snapshot", EnumSet.of(AdminExtensions.AdminMode.SHOP));
        List<AdminExtensions.Action> snapshot = AdminExtensions.actions();
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
    }

    private static List<String> ids(String mode, boolean canAdmin) {
        return AdminExtensions.visibleActions(mode, canAdmin).stream().map(AdminExtensions.Action::id).toList();
    }

    private static AdminExtensions.AdminContext context(AdminExtensions.AdminMode mode) {
        return new AdminExtensions.AdminContext() {
            @Override
            public AdminExtensions.AdminMode currentMode() {
                return mode;
            }

            @Override
            public net.minecraft.client.gui.screens.Screen parentScreen() {
                return null;
            }

            @Override
            public boolean hasAdminPermission() {
                return true;
            }

            @Override
            public boolean isAdminUnlocked() {
                return true;
            }
        };
    }
}

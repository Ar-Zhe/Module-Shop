package cn.autoforged.module_shop.api.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 客户端扩展点：让<b>附属模组</b>在<b>每日商店 / 每日收购 / 购物城</b>的管理页里加自己的入口按钮（例如「标签管理」）。
 *
 * <p>注册后，管理员打开这三类商店的管理页时，顶部按钮区末尾会多出你的按钮；其它管理模块（出货箱、摊位、求购、签到）
 * 不显示。没有任何注册时，管理页与之前完全一样。
 *
 * <pre>{@code
 * // 仅客户端：在 FMLClientSetupEvent 里注册
 * AdminExtensions.registerAdminAction("my_addon_tags",
 *         () -> Component.translatable("gui.my_addon.tags"),
 *         EnumSet.allOf(AdminExtensions.AdminMode.class),
 *         ctx -> Minecraft.getInstance().setScreen(new MyTagScreen(ctx.parentScreen(), ctx.currentMode())));
 * }</pre>
 *
 * <ul>
 *     <li>只在客户端调用（专用服务器上不要加载这个类）；可以在任意线程注册，内部已同步；</li>
 *     <li>{@code id} 全局唯一（{@code [a-z0-9_]{1,48}}，建议 {@code modid_xxx}）；同一 id 重复注册时保留第一次，之后的忽略；</li>
 *     <li>按钮只对管理员（OP 2 级）显示；点击时若管理密码锁未解锁，商店先弹密码框，解锁后再调用 {@code onClick}；</li>
 *     <li>{@code onClick} 和按钮文字抛出的任何异常（含 {@link LinkageError}）只记日志，商店界面不受影响；</li>
 *     <li>这只是界面入口：附属的服务端处理仍要自己再校验管理员（{@code ModuleShopApi.adminAuth()}）。</li>
 * </ul>
 *
 * @since API 1.6
 */
public final class AdminExtensions {
    /** 可以挂入口的三类商店管理页。 */
    public enum AdminMode {
        /** 每日商店（管理页模块键 {@code shop}）。 */
        SHOP("shop"),
        /** 每日收购（模块键 {@code buyback}）。 */
        BUYBACK("buyback"),
        /** 购物城（模块键 {@code mall}）。 */
        MALL("mall");

        private final String key;

        AdminMode(String key) {
            this.key = key;
        }

        /** 管理页的模块键：{@code shop} / {@code buyback} / {@code mall}。 */
        public String key() {
            return this.key;
        }

        /**
         * 按管理页的模块键取模式。只认 {@code shop} / {@code buyback} / {@code mall}（区分大小写）；
         * 其它模块键（{@code shipping}、{@code stall}、{@code demand}、{@code signin} 等）和 {@code null} 返回 {@code null}。
         */
        @Nullable
        public static AdminMode fromKey(@Nullable String key) {
            if (key == null) {
                return null;
            }
            return switch (key) {
                case "shop" -> SHOP;
                case "buyback" -> BUYBACK;
                case "mall" -> MALL;
                default -> null;
            };
        }
    }

    /** 点击入口时交给 {@code onClick} 的上下文，由商店管理页提供。 */
    public interface AdminContext {
        /** 当前所在的商店管理页；附属据此只展示、只操作这一类商店的商品。 */
        AdminMode currentMode();

        /** 当前的商店界面；附属打开自己的界面时可以把它当作上一级。 */
        Screen parentScreen();

        /** 当前玩家是否有管理员权限（OP 2 级，等同 {@code ClientShopData.canAdmin}）。 */
        boolean hasAdminPermission();

        /** 当前是否可以编辑：有管理员权限，且管理密码锁未启用或已解锁（等同 {@code ClientShopData.canEditAdmin()}）。 */
        boolean isAdminUnlocked();
    }

    /** 一个已注册的入口。商店渲染管理页时用 {@link #visibleActions} 查询，附属一般用不到。 */
    public static final class Action {
        private final String id;
        private final Supplier<Component> label;
        private final Set<AdminMode> modes;
        private final Consumer<AdminContext> onClick;
        private final AtomicBoolean labelErrorLogged = new AtomicBoolean();

        private Action(String id, Supplier<Component> label, Set<AdminMode> modes, Consumer<AdminContext> onClick) {
            this.id = id;
            this.label = Objects.requireNonNull(label, "labelSupplier");
            Objects.requireNonNull(modes, "applicableModes");
            if (modes.isEmpty()) {
                throw new IllegalArgumentException("applicableModes 至少要有一个: " + id);
            }
            this.modes = Collections.unmodifiableSet(EnumSet.copyOf(modes));
            this.onClick = Objects.requireNonNull(onClick, "onClick");
        }

        public String id() {
            return this.id;
        }

        /** 适用的管理页（只读，注册时已复制）。 */
        public Set<AdminMode> applicableModes() {
            return this.modes;
        }

        /** 是否在该管理页显示；{@code null} 返回 {@code false}。 */
        public boolean appliesTo(@Nullable AdminMode mode) {
            return mode != null && this.modes.contains(mode);
        }

        /**
         * 按钮文字（每帧取值，可以跟随语言）。附属的 {@code labelSupplier} 抛异常、返回 {@code null} 或空文字时
         * 改为显示 {@link #id()}；异常只在第一次记日志。
         */
        public String labelText() {
            try {
                Component text = this.label.get();
                if (text != null) {
                    String plain = text.getString();
                    if (plain != null && !plain.isEmpty()) {
                        return plain;
                    }
                }
            } catch (Throwable error) {
                if (this.labelErrorLogged.compareAndSet(false, true)) {
                    LOG.error("[module_shop] 附属管理入口 {} 的按钮文字出错，已改为显示 id（多半是附属与当前模块商店版本不兼容）",
                            this.id, error);
                }
            }
            return this.id;
        }

        /**
         * 调用附属的点击回调。回调抛出的任何异常（含 {@link LinkageError}）都在这里捕获并记日志，不会传到商店界面。
         * 管理员权限与密码锁由调用方（管理页）在调用前处理。
         *
         * @return 回调正常返回为 {@code true}，抛出异常为 {@code false}
         */
        public boolean click(AdminContext context) {
            try {
                this.onClick.accept(context);
                return true;
            } catch (Throwable error) {
                LOG.error("[module_shop] 附属管理入口 {} 的点击处理出错（已忽略，不影响商店）", this.id, error);
                return false;
            }
        }

        @Override
        public String toString() {
            return "AdminExtensions.Action[" + this.id + ", modes=" + this.modes + "]";
        }
    }

    /**
     * 一个注册进「选择模块」下拉的内嵌管理页。与 {@link #registerAdminAction} 的按钮不同，
     * 内嵌页直接画在管理页内容区，不走独立 Screen。
     *
     * @since API 1.6
     */
    public static final class PageEntry {
        private final String id;
        private final Supplier<Component> label;
        private final Supplier<? extends AddonPage> page;
        private final AtomicBoolean labelErrorLogged = new AtomicBoolean();

        private PageEntry(String id, Supplier<Component> label, Supplier<? extends AddonPage> page) {
            this.id = id;
            this.label = Objects.requireNonNull(label, "labelSupplier");
            this.page = Objects.requireNonNull(page, "pageSupplier");
        }

        public String id() {
            return this.id;
        }

        /** 下拉项与当前模块标题使用的文字；出错时退回 id。 */
        public String labelText() {
            try {
                Component text = this.label.get();
                if (text != null) {
                    String plain = text.getString();
                    if (plain != null && !plain.isEmpty()) {
                        return plain;
                    }
                }
            } catch (Throwable error) {
                if (this.labelErrorLogged.compareAndSet(false, true)) {
                    LOG.error("[module_shop] 附属管理页 {} 的名称出错，已改为显示 id", this.id, error);
                }
            }
            return this.id;
        }

        /** 新建一页；附属的构造器抛异常时由管理页记录并显示错误，不影响商店。 */
        public AddonPage create() {
            return this.page.get();
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger("module_shop/addon");
    private static final Map<String, Action> ACTIONS = Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, PageEntry> PAGES = Collections.synchronizedMap(new LinkedHashMap<>());

    private AdminExtensions() {
    }

    /**
     * 注册一个管理页入口按钮。
     *
     * @param id              入口 id（{@code [a-z0-9_]{1,48}}，建议 {@code modid_xxx}）；已注册过的 id 再注册会被忽略
     * @param labelSupplier   按钮文字（每帧取值，可以用 translatable 跟随语言）
     * @param applicableModes 在哪些商店管理页显示（至少一个；注册时复制，之后再改传入的集合不影响已注册的入口）
     * @param onClick         点击回调（管理密码锁解锁后才调用）
     * @throws IllegalArgumentException id 为 null 或不符合 {@code [a-z0-9_]{1,48}}，或 applicableModes 为空
     * @throws NullPointerException     labelSupplier、applicableModes、onClick 为 null，或 applicableModes 含 null
     */
    public static void registerAdminAction(String id, Supplier<Component> labelSupplier,
            Set<AdminMode> applicableModes, Consumer<AdminContext> onClick) {
        Action action = new Action(checkId(id), labelSupplier, applicableModes, onClick);
        if (ACTIONS.putIfAbsent(action.id(), action) != null) {
            LOG.warn("[module_shop] 管理入口 id {} 已经注册过，忽略这次重复注册", action.id());
        }
    }

    /**
     * 把一个 {@link AddonPage} 注册成「选择模块」下拉里的一个模块。管理页会在内容区直接渲染它，
     * 不打开独立界面；附属负责页面内的全部交互与服务端校验。
     *
     * <p>同一 id 重复注册保留第一次。下拉项只对管理员显示（管理页本身已经过权限校验），页面里的写操作
     * 仍应走自己的服务端鉴权。</p>
     *
     * @param id            模块 id（{@code [a-z0-9_]{1,48}}），也是管理页的模块键
     * @param labelSupplier 下拉项与标题文字（每帧取值）
     * @param pageSupplier  页面工厂（首次进入该模块时调用一次）
     * @throws IllegalArgumentException id 不合法
     * @throws NullPointerException     labelSupplier 或 pageSupplier 为 null
     * @since API 1.6
     */
    public static void registerAdminPage(String id, Supplier<Component> labelSupplier,
            Supplier<? extends AddonPage> pageSupplier) {
        PageEntry entry = new PageEntry(checkId(id), labelSupplier, pageSupplier);
        if (PAGES.putIfAbsent(entry.id(), entry) != null) {
            LOG.warn("[module_shop] 管理页模块 id {} 已经注册过，忽略这次重复注册", entry.id());
        }
    }

    /** 已注册的内嵌管理页（注册顺序，只读快照）。 */
    public static List<PageEntry> pages() {
        synchronized (PAGES) {
            return List.copyOf(PAGES.values());
        }
    }

    /** 按模块键查找内嵌管理页；没有返回 {@code null}。 */
    @Nullable
    public static PageEntry findPage(@Nullable String id) {
        if (id == null) {
            return null;
        }
        return PAGES.get(id);
    }

    /** 内嵌管理页的显示名；未注册返回 {@code null}。 */
    @Nullable
    public static String pageLabel(@Nullable String id) {
        PageEntry entry = findPage(id);
        return entry == null ? null : entry.labelText();
    }

    /** 已注册的全部入口（注册顺序，只读快照）。 */
    public static List<Action> actions() {
        synchronized (ACTIONS) {
            return List.copyOf(ACTIONS.values());
        }
    }

    /**
     * 管理页当前模块下应显示的入口（注册顺序，只读）。纯计算：只读注册表，不调用附属代码，也不加载 Minecraft 类。
     *
     * @param adminMode 管理页当前的模块键：{@code shop} / {@code buyback} / {@code mall} 才可能有结果，其它值和
     *                  {@code null} 返回空列表
     * @param canAdmin  当前玩家是否有管理员权限（{@code ClientShopData.canAdmin}）；为 {@code false} 时返回空列表
     */
    public static List<Action> visibleActions(@Nullable String adminMode, boolean canAdmin) {
        if (!canAdmin) {
            return List.of();
        }
        AdminMode mode = AdminMode.fromKey(adminMode);
        if (mode == null) {
            return List.of();
        }
        List<Action> visible = new ArrayList<>();
        synchronized (ACTIONS) {
            for (Action action : ACTIONS.values()) {
                if (action.appliesTo(mode)) {
                    visible.add(action);
                }
            }
        }
        return visible.isEmpty() ? List.of() : List.copyOf(visible);
    }

    private static String checkId(String id) {
        if (id == null || !id.matches("[a-z0-9_]{1,48}")) {
            throw new IllegalArgumentException("Invalid admin action id: " + id);
        }
        return id;
    }

    /** 仅供单元测试：清空注册表，让每个用例从“没有任何注册”开始。 */
    static void clearForTests() {
        ACTIONS.clear();
        PAGES.clear();
    }
}

package cn.autoforged.module_shop.shop;

import cn.autoforged.module_shop.Config;
import cn.autoforged.module_shop.api.catalog.ShopScope;
import cn.autoforged.module_shop.config.ShopTemplate;
import cn.autoforged.module_shop.config.ShopTemplateStore;
import cn.autoforged.module_shop.data.ConfiguredOffer;
import cn.autoforged.module_shop.data.ExchangeEntry;
import cn.autoforged.module_shop.data.MallItem;
import cn.autoforged.module_shop.data.ShopSavedData;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 商品配置的「跨存档同步」（1.20.1 / Forge 版）。
 *
 * <h2>为什么需要</h2>
 * 商品池（每日商店 / 每日收购 / 购物城 / 货币兑换）原本只存在**世界存档**里
 * （{@code world/data/module_shop_data.dat}），而刷新价格、补货、手续费、出货箱规则等存在
 * **全局配置** {@code config/module_shop-common.toml} 里。结果是：服主在同一页配置完，
 * 换个存档商品就「不见了」，但刷新价格还在 —— 看起来像保存失败，其实是两个存储域。
 *
 * <h2>做法</h2>
 * 管理员改动商品池后，把当前池**镜像**到全局文件
 * {@code config/moduleshop/catalog_sync.mshop}；换到新存档（商品仍是模组自带的种子默认）
 * 时自动套用，管理员也可以用「一键导入」强制覆盖。
 *
 * <h2>与 1.21.1 版的差异</h2>
 * 1.20.1 分支没有 {@code CatalogEvents} 这个统一发布口，商品池的改动点分散在十余处。
 * 这里改用**内容指纹**判断：每 5 秒比一次商品域指纹，变了才重写镜像。
 * 这样任何改动路径（单件上架 / 批量导入 / 删模组 / 改价 / 模板导入 / reload）都不会漏。
 * 指纹**刻意不含库存**（{@code stock}/{@code stockMax}）：否则玩家每次购买都会写一次盘；
 * 库存本来就是随存档走的运行态，不需要跨存档同步。
 *
 * <p>只在服务端主线程读写。
 */
public final class CatalogSync {
    private static final Logger LOG = LoggerFactory.getLogger("module_shop/catalog_sync");

    /** 镜像文件名：放在 {@code config/moduleshop/} 下，但不占用 {@code shop_config.*} 这个名字。 */
    public static final String FILE_NAME = "catalog_sync.mshop";

    /** 检查间隔（tick）：100 tick = 5 秒。 */
    private static final int CHECK_INTERVAL_TICKS = 100;

    private static int tickCounter;
    /** 上次检查时三个池各自的内容指纹（同时用于判断「哪个池变了」以发布目录事件）。 */
    private static long lastShopHash;
    private static long lastBuybackHash;
    private static long lastMallHash;
    private static long lastExchangeHash;
    /** 有目录事件主动通知过：绕过 5 秒周期，下一个 tick 立刻比对。 */
    private static volatile boolean forceCheck;

    private CatalogSync() {
    }

    // ------------------------------------------------------------------ 路径

    /** 记录「主配置」文件名的小文件（只存一个文件名，避免和模板内容耦合）。 */
    private static final String PRIMARY_FILE = "primary.json";
    /** 主配置文件名缓存（null = 未指定，走默认镜像文件）。 */
    private static volatile String primaryName;
    private static volatile boolean primaryLoaded;

    /** 当前指定的主配置文件名；未指定时返回 {@code null}。 */
    public static String primary() {
        if (!primaryLoaded) {
            synchronized (CatalogSync.class) {
                if (!primaryLoaded) {
                    primaryName = readPrimary();
                    primaryLoaded = true;
                }
            }
        }
        return primaryName;
    }

    /**
     * 指定「主配置」文件（只保留一个）。传 {@code null} 或空串表示取消。
     *
     * <p>指定后所有目录改动会镜像写入该文件（而不是默认的 {@code catalog_sync.mshop}），
     * 同时该文件成为新世界/换存档时的首选恢复来源——即整合包作者打星的那份配置。
     */
    public static void setPrimary(@Nullable String fileName) {
        String cleaned = fileName == null ? "" : fileName.trim();
        synchronized (CatalogSync.class) {
            primaryName = cleaned.isEmpty() ? null : cleaned;
            primaryLoaded = true;
            writePrimary(primaryName);
            lastShopHash = 0L;
            lastBuybackHash = 0L;
            lastMallHash = 0L;
            lastExchangeHash = 0L;
            forceCheck = true;
        }
    }

    private static Path primaryPath() {
        Path configDir = configDirOrNull();
        return configDir == null ? null : ShopTemplateStore.dir(configDir).resolve(PRIMARY_FILE);
    }

    @Nullable
    private static String readPrimary() {
        Path file = primaryPath();
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            String raw = Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
            var parsed = com.google.gson.JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) {
                return null;
            }
            String name = parsed.getAsJsonObject().has("file")
                    ? parsed.getAsJsonObject().get("file").getAsString() : "";
            return name == null || name.isBlank() ? null : name.trim();
        } catch (Throwable error) {
            return null;
        }
    }

    private static void writePrimary(@Nullable String name) {
        Path file = primaryPath();
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            var root = new com.google.gson.JsonObject();
            if (name == null) {
                root.addProperty("file", "");
            } else {
                root.addProperty("file", name);
            }
            Files.writeString(file, root.toString(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable error) {
            // 写失败只影响下次启动的恢复来源，不影响当前存档，记日志即可。
            org.slf4j.LoggerFactory.getLogger("module_shop")
                    .warn("[module_shop] 主配置标记写入失败：{}", error.toString());
        }
    }

    /** 镜像文件路径；指定了主配置时指向它，否则用默认镜像文件。拿不到配置目录时返回 {@code null}。 */
    public static Path mirrorPath() {
        Path configDir = configDirOrNull();
        if (configDir == null) {
            return null;
        }
        String primary = primary();
        String name = primary != null ? primary : FILE_NAME;
        return ShopTemplateStore.dir(configDir).resolve(name);
    }

    private static Path configDirOrNull() {
        try {
            return FMLPaths.CONFIGDIR.get();
        } catch (Throwable error) {
            return null;
        }
    }

    /** 全局镜像是否存在。 */
    public static boolean hasMirror() {
        Path file = mirrorPath();
        return file != null && Files.isRegularFile(file);
    }

    /** 镜像最后修改时间（毫秒，0 = 不存在），给界面显示「上次同步于…」。 */
    public static long mirrorModifiedAt() {
        try {
            Path file = mirrorPath();
            return file != null && Files.isRegularFile(file) ? Files.getLastModifiedTime(file).toMillis() : 0L;
        } catch (Throwable error) {
            return 0L;
        }
    }

    private static boolean enabled() {
        try {
            return Config.INSTANCE.crossWorldCatalogSync.get();
        } catch (Throwable error) {
            // 配置还没加载完（例如极早期调用）：按开启处理，宁可不丢配置。
            return true;
        }
    }

    // ------------------------------------------------------------------ 写镜像

    /**
     * 每个服务端 tick 调用一次：每 5 秒比一次商品域指纹，变了才写盘。
     *
     * <p>指纹对比而不是挂钩的好处：1.20.1 分支里商品池的修改点有十余处
     * （单件上架 / 批量导入 / 删除 / 改价 / 整包导入 / 删模组 / 模板导入 / reload），
     * 挂钩漏一处就会「改了没同步」，而指纹对比天然全覆盖。
     */
    /**
     * 商品池有改动（由 {@code CatalogEvents} 通知）：让下一个 tick 立刻比对一次，不等 5 秒周期。
     *
     * <p>1.20.1 仍以内容指纹为准，这里只是把「检查时机」提前，避免管理员改完要等几秒才落盘。
     */
    public static void markDirty() {
        forceCheck = true;
    }

    public static void tick(MinecraftServer server) {
        if (server == null || !enabled()) {
            return;
        }
        boolean due = forceCheck || ++tickCounter % CHECK_INTERVAL_TICKS == 0;
        if (!due) {
            return;
        }
        forceCheck = false;
        try {
            ShopSavedData data = ShopManager.data(server);
            if (data == null) {
                return;
            }
            long shop = hashOffers(data.shopPool);
            long buyback = hashOffers(data.buybackPool);
            long mall = hashMall(data.mallPool);
            long exchange = hashExchange(data.exchangePool);
            boolean shopChanged = shop != lastShopHash;
            boolean buybackChanged = buyback != lastBuybackHash;
            boolean mallChanged = mall != lastMallHash;
            boolean exchangeChanged = exchange != lastExchangeHash;
            if (!shopChanged && !buybackChanged && !mallChanged && !exchangeChanged) {
                return;
            }
            writeMirror(server);
            // 目录事件：按池分别判断谁变了（内容指纹覆盖单件上架 / 批量导入 / 删除 / 改价 / 模板导入 / reload
            // 等所有路径，不必在十几处埋点）。用 RELOADED 表达「整池可能有变化」，监听者按整池失效即可。
            // 直接走 ApiEvents，避免再触发 CatalogEvents.markDirty 造成自我循环。
            if (shopChanged) {
                publishReloaded(ShopScope.DAILY_SHOP);
            }
            if (buybackChanged) {
                publishReloaded(ShopScope.DAILY_BUYBACK);
            }
            if (mallChanged) {
                publishReloaded(ShopScope.MALL);
            }
        } catch (Throwable error) {
            LOG.warn("[module-shop] 跨存档商品配置检查异常：{}", error.toString(), error);
        }
    }

    /** 发布「整池变化」目录事件（不经 {@link CatalogEvents}，避免 markDirty 自我循环）。 */
    private static void publishReloaded(ShopScope scope) {
        try {
            cn.autoforged.module_shop.api.event.ApiEvents.post(
                    new cn.autoforged.module_shop.api.event.ShopCatalogChangedEvent(
                            scope, cn.autoforged.module_shop.api.event.ShopCatalogChangedEvent.Kind.RELOADED,
                            java.util.List.of()));
        } catch (Throwable error) {
            LOG.warn("[module-shop] 发布目录变化事件失败（{}）：{}", scope, error.toString());
        }
    }

    /** 立刻写一次镜像（管理员改完当前这次改动就落盘）。 */
    public static boolean writeMirror(MinecraftServer server) {
        if (server == null) {
            return false;
        }
        try {
            ShopSavedData data = ShopManager.data(server);
            if (data == null) {
                return false;
            }
            Path file = mirrorPath();
            if (file == null) {
                return false;
            }
            EnumSet<ShopTemplate.ExportSection> sections = ShopTemplate.ExportSection.coreCommerceOnly();
            ShopTemplate template = TemplateService.extract(server, data, "跨存档商品配置", sections);
            String error = ShopTemplateStore.write(file, template, sections);
            if (error != null && !error.isEmpty()) {
                LOG.warn("[module-shop] 跨存档商品配置写入失败（{}）：{}", error, file);
                return false;
            }
            rememberHashes(data);
            LOG.debug("[module-shop] 已同步商品配置到 {}", file);
            return true;
        } catch (Throwable error) {
            LOG.warn("[module-shop] 跨存档商品配置写入异常：{}", error.toString(), error);
            return false;
        }
    }

    /** 把三个池的当前指纹记下来（写盘/恢复后调用，避免自己触发自己）。 */
    private static void rememberHashes(ShopSavedData data) {
        lastShopHash = hashOffers(data.shopPool);
        lastBuybackHash = hashOffers(data.buybackPool);
        lastMallHash = hashMall(data.mallPool);
        lastExchangeHash = hashExchange(data.exchangePool);
    }

    /**
     * 商品池内容指纹。**刻意不含库存**（stock / stockMax）：
     * 玩家每次购买都会改库存，含进去就会每 5 秒写一次盘；库存本来就该跟存档走。
     */
    private static long hashOffers(java.util.List<ConfiguredOffer> pool) {
        long h = 1125899906842597L;
        h = 31L * h + pool.size();
        for (ConfiguredOffer offer : pool) {
            if (offer == null) {
                continue;
            }
            h = 31L * h + System.identityHashCode(offer.stack);
            h = 31L * h + offer.stack.getCount();
            h = 31L * h + offer.price;
            h = 31L * h + (offer.priceSpec == null ? 0 : offer.priceSpec.hashCode());
            h = 31L * h + offer.amount;
            h = 31L * h + (offer.rarity == null ? 0 : offer.rarity.ordinal());
        }
        return h == 0L ? 1L : h;
    }

    private static long hashMall(java.util.List<MallItem> pool) {
        long h = 1125899906842597L;
        h = 31L * h + pool.size();
        for (MallItem item : pool) {
            if (item == null) {
                continue;
            }
            h = 31L * h + System.identityHashCode(item.stack);
            h = 31L * h + item.stack.getCount();
            h = 31L * h + item.price;
            h = 31L * h + (item.priceSpec == null ? 0 : item.priceSpec.hashCode());
            h = 31L * h + item.sort;
            h = 31L * h + (item.rarity == null ? 0 : item.rarity.ordinal());
            h = 31L * h + (item.permanentLimit ? 1L : 0L);
        }
        return h == 0L ? 1L : h;
    }

    private static long hashExchange(java.util.List<ExchangeEntry> pool) {
        long h = 1125899906842597L;
        h = 31L * h + pool.size();
        for (ExchangeEntry entry : pool) {
            if (entry == null) {
                continue;
            }
            h = 31L * h + System.identityHashCode(entry.stack);
            h = 31L * h + entry.stack.getCount();
            h = 31L * h + entry.value;
            h = 31L * h + entry.dailyDepositLimit;
            h = 31L * h + entry.dailyWithdrawLimit;
        }
        return h == 0L ? 1L : h;
    }

    // ------------------------------------------------------------------ 读镜像

    /**
     * 新世界自动恢复：仅当**没有** {@code shop_config.*} 默认模板、且商品池仍是模组自带种子默认时，
     * 才套用全局镜像。返回是否真的恢复了。
     *
     * <p>默认模板优先：整合包作者显式分发的配置比「本机上一次的配置」更权威。
     */
    public static boolean restoreIfNeeded(MinecraftServer server) {
        if (server == null || !enabled()) {
            return false;
        }
        Path configDir = configDirOrNull();
        if (configDir == null) {
            return false;
        }
        if (ShopTemplateStore.resolveExistingDefaultFile(configDir) != null) {
            return false;
        }
        ShopSavedData data = ShopManager.data(server);
        if (data == null || !data.isSeedDefaultPools()) {
            return false;
        }
        return applyMirror(server, data, "新存档自动恢复");
    }

    /** 管理员一键导入：不看当前池是否为空，直接覆盖商品域。 */
    public static boolean importNow(MinecraftServer server) {
        if (server == null) {
            return false;
        }
        ShopSavedData data = ShopManager.data(server);
        if (data == null) {
            return false;
        }
        return applyMirror(server, data, "管理员一键导入");
    }

    /**
     * 是否该给管理员提示「检测到新存档，可一键导入上次配置」：
     * 有镜像、但当前商品池还是种子默认（说明这次没自动恢复，比如同步被关掉或有默认模板占了位）。
     */
    public static boolean needsImportPrompt(MinecraftServer server) {
        if (server == null || !hasMirror()) {
            return false;
        }
        ShopSavedData data = ShopManager.data(server);
        return data != null && data.isSeedDefaultPools();
    }

    private static boolean applyMirror(MinecraftServer server, ShopSavedData data, String reason) {
        try {
            Path file = mirrorPath();
            if (file == null || !Files.isRegularFile(file)) {
                LOG.info("[module-shop] 没有跨存档商品配置镜像，跳过（{}）", reason);
                return false;
            }
            ShopTemplateStore.ReadDetailedResult read = ShopTemplateStore.readDetailed(file);
            if (!read.ok() || read.template() == null) {
                LOG.warn("[module-shop] 跨存档商品配置读取失败（{}: {}），保留当前商品池",
                        read.errorCode(), read.errorDetail());
                return false;
            }
            EnumSet<ShopTemplate.ExportSection> sections = ShopTemplate.ExportSection.coreCommerceOnly();
            TemplateService.ApplyDetailedResult applied = TemplateService.applyDetailed(
                    read.template(), data, TemplateService.Mode.REPLACE, server.registryAccess(), sections);
            data.setDirty();
            rememberHashes(data);
            LOG.info("[module-shop] 已{}商品配置：{}", reason, applied.result().summary());
            // 在线玩家手里的货架数据已经过期，合并成一次静默重推。
            ShopManager.broadcastSnapshots(server);
            ShopManager.flushBroadcastSnapshots(server);
            return true;
        } catch (Throwable error) {
            LOG.warn("[module-shop] 跨存档商品配置恢复异常：{}", error.toString(), error);
            return false;
        }
    }
}

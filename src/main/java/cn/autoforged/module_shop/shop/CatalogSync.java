package cn.autoforged.module_shop.shop;

import cn.autoforged.module_shop.Config;
import cn.autoforged.module_shop.config.ShopTemplate;
import cn.autoforged.module_shop.config.ShopTemplateStore;
import cn.autoforged.module_shop.data.ShopSavedData;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 商品配置的「跨存档同步」。
 *
 * <h2>为什么需要</h2>
 * 商品池（每日商店 / 每日收购 / 购物城 / 货币兑换）原本只存在**世界存档**里
 * （{@code world/data/module_shop_data.dat}），而刷新价格、补货、手续费、出货箱规则等存在
 * **全局配置** {@code config/module_shop-common.toml} 里。结果是：服主在同一页配置完，
 * 换个存档商品就「不见了」，但刷新价格还在 —— 看起来像保存失败，其实是两个存储域。
 *
 * <h2>做法</h2>
 * 管理员每次改动商品池，就把当前池**镜像**到一个全局文件
 * {@code config/moduleshop/catalog_sync.mshop}；换到新存档（商品仍是模组自带的种子默认）
 * 时自动套用，管理员也可以用「一键导入」强制覆盖。
 *
 * <h2>边界（有意为之）</h2>
 * <ul>
 *   <li>只镜像**商品域**（{@code SHOP / BUYBACK / MALL / EXCHANGE}），绝不涉及玩家余额、拍卖、
 *       邮件、兑换码等运行数据；</li>
 *   <li>不碰 {@code shop_config.*} 默认模板：那是整合包作者显式分发的配置，优先级高于本镜像；</li>
 *   <li>镜像文件名不叫 {@code shop_config.*}，避免和默认模板互相覆盖；</li>
 *   <li>关掉 {@code crossWorldCatalogSync} 即回到旧行为（商品池只跟存档走）。</li>
 * </ul>
 *
 * <p>只在服务端主线程读写。
 */
public final class CatalogSync {
    private static final Logger LOG = LoggerFactory.getLogger("module_shop/catalog_sync");

    /** 镜像文件名：放在 {@code config/moduleshop/} 下，但不占用 {@code shop_config.*} 这个名字。 */
    public static final String FILE_NAME = "catalog_sync.mshop";

    /** 有改动待写盘的标记（商品池被增删改后置位，由 tick 合并成一次写盘）。 */
    private static volatile boolean dirty;
    /** 本次会话是否真的从镜像恢复过（成功后广播快照）。 */
    private static boolean restoredThisSession;

    private CatalogSync() {
    }

    // ------------------------------------------------------------------ 路径

    /**
     * 镜像文件路径；指定了主配置时指向它，否则用默认镜像文件。
     *
     * <p>主配置（配置管理里的打星）记在 {@code config/moduleshop/primary.json}，
     * 全局唯一：打星后所有目录改动都镜像写入那一份，新世界/换存档也以它为恢复来源。
     */
    public static Path mirrorPath() {
        Path configDir = configDirOrNull();
        if (configDir == null) {
            return null;
        }
        String primary = primary();
        return ShopTemplateStore.dir(configDir).resolve(primary != null ? primary : FILE_NAME);
    }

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
     * 指定「主配置」文件（全局唯一）。传 {@code null} 或空串表示取消。
     *
     * <p>语义：整合包以这份配置为主——所有目录改动镜像写入它，新世界/换存档也以它为恢复来源。
     */
    public static void setPrimary(String fileName) {
        String cleaned = fileName == null ? "" : fileName.trim();
        synchronized (CatalogSync.class) {
            primaryName = cleaned.isEmpty() ? null : cleaned;
            primaryLoaded = true;
            writePrimary(primaryName);
            // 立刻重写一次镜像：切主配置后，目标文件应当马上就是当前状态。
            dirty = true;
        }
    }

    private static Path primaryPath() {
        Path configDir = configDirOrNull();
        return configDir == null ? null : ShopTemplateStore.dir(configDir).resolve(PRIMARY_FILE);
    }

    private static String readPrimary() {
        Path file = primaryPath();
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            String raw = Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
            var parsed = com.google.gson.JsonParser.parseString(raw);
            if (!parsed.isJsonObject() || !parsed.getAsJsonObject().has("file")) {
                return null;
            }
            String name = parsed.getAsJsonObject().get("file").getAsString();
            return name == null || name.isBlank() ? null : name.trim();
        } catch (Throwable error) {
            return null;
        }
    }

    private static void writePrimary(String name) {
        Path file = primaryPath();
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            var root = new com.google.gson.JsonObject();
            root.addProperty("file", name == null ? "" : name);
            Files.writeString(file, root.toString(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable error) {
            // 写失败只影响下次启动的恢复来源，不影响当前存档，记日志即可。
            LOG.warn("[module_shop] 主配置标记写入失败：{}", error.toString());
        }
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

    /** 商品池有任何改动就打个标记，真正写盘交给下一个 tick（批量导入上千件也只写一次）。 */
    public static void markDirty() {
        dirty = true;
    }

    /** 每个服务端 tick 调用一次：把标记合并成一次镜像写盘。 */
    public static void tick(MinecraftServer server) {
        if (!dirty || server == null) {
            return;
        }
        dirty = false;
        if (!enabled()) {
            return;
        }
        writeMirror(server);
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
            LOG.debug("[module-shop] 已同步商品配置到 {}", file);
            return true;
        } catch (Throwable error) {
            LOG.warn("[module-shop] 跨存档商品配置写入异常：{}", error.toString(), error);
            return false;
        }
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
            restoredThisSession = true;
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

    /** 本次会话是否已经从镜像恢复过（给管理员一次性的成功提示用）。 */
    public static boolean restoredThisSession() {
        return restoredThisSession;
    }
}

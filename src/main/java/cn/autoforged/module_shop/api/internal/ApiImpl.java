package cn.autoforged.module_shop.api.internal;

import cn.autoforged.module_shop.Config;
import net.minecraft.nbt.CompoundTag;
import cn.autoforged.module_shop.api.AdminAuthApi;
import org.jetbrains.annotations.Nullable;
import cn.autoforged.module_shop.api.ApiErrorCode;
import cn.autoforged.module_shop.api.ApiResult;
import cn.autoforged.module_shop.api.DailyApi;
import cn.autoforged.module_shop.api.EconomyApi;
import cn.autoforged.module_shop.api.HistoryApi;
import cn.autoforged.module_shop.api.ItemDeliveryApi;
import cn.autoforged.module_shop.api.MailApi;
import cn.autoforged.module_shop.api.RewardApi;
import cn.autoforged.module_shop.api.ShopApi;
import cn.autoforged.module_shop.api.catalog.CatalogEntryView;
import cn.autoforged.module_shop.api.catalog.ShopCatalogApi;
import cn.autoforged.module_shop.api.catalog.ShopScope;
import cn.autoforged.module_shop.api.ModuleShopApi;
import cn.autoforged.module_shop.api.view.BalanceView;
import cn.autoforged.module_shop.api.view.CurrencyTierView;
import cn.autoforged.module_shop.api.view.CurrencyUnit;
import cn.autoforged.module_shop.api.view.MailInfo;
import cn.autoforged.module_shop.api.view.ShopItemView;
import cn.autoforged.module_shop.api.view.SignInView;
import cn.autoforged.module_shop.api.view.TransactionInfo;
import cn.autoforged.module_shop.data.ConfiguredOffer;
import cn.autoforged.module_shop.data.DailyBuybackEntry;
import cn.autoforged.module_shop.data.DailyShopEntry;
import cn.autoforged.module_shop.data.MailEntry;
import cn.autoforged.module_shop.data.MallItem;
import cn.autoforged.module_shop.data.PlayerAccount;
import cn.autoforged.module_shop.data.ShopSavedData;
import cn.autoforged.module_shop.data.SignInData;
import cn.autoforged.module_shop.data.TransactionEntry;
import cn.autoforged.module_shop.shop.currency.CurrencySettlement;
import cn.autoforged.module_shop.shop.currency.PhysicalCurrencyConfig;
import cn.autoforged.module_shop.shop.currency.PhysicalCurrencyConfig.CurrencyTier;
import cn.autoforged.module_shop.shop.currency.PhysicalCurrencyConfig.ResolvedTier;
import cn.autoforged.module_shop.shop.currency.PhysicalCurrencyEngine;
import cn.autoforged.module_shop.shop.mail.MailTemplates;
import cn.autoforged.module_shop.shop.ShopManager;
import cn.autoforged.module_shop.shop.auth.AdminAuthService;
import cn.autoforged.module_shop.shop.TransactionLog;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * API 的内部实现：**只组合既有业务能力**（credit / addItemOrMail / addMailDraft / TransactionLog），
 * 不复制任何经济规则；所有写操作都做「主线程断言 + 参数校验 + setDirty」。
 *
 * <p>这个类**不是**公共 API，外部不要直接引用。
 */
public final class ApiImpl {
    /** 外部系统调用记账时使用的来源标记。 */
    public static final String SOURCE_API = "api";
    private static final Logger LOG = LoggerFactory.getLogger("module_shop_api");

    private ApiImpl() {
    }

    // ---------------------------------------------------------------- 公共工具

    private static MinecraftServer serverOrNull() {
        return ModuleShopApi.server();
    }

    private static ApiResult<Void> checkThread(MinecraftServer server) {
        if (server == null) {
            return ApiResult.fail(ApiErrorCode.INTERNAL_ERROR, "服务端尚未启动");
        }
        if (!server.isSameThread()) {
            return ApiResult.fail(ApiErrorCode.WRONG_THREAD, "必须在服务端主线程调用");
        }
        return null;
    }

    private static ShopSavedData data(MinecraftServer server) {
        return ShopManager.data(server);
    }

    /** 找一个已存在的账户（离线也可以）；不存在返回 null。 */
    private static PlayerAccount account(MinecraftServer server, UUID uuid) {
        if (uuid == null) {
            return null;
        }
        return data(server).accounts().get(uuid);
    }

    /**
     * 取账户，并补上 {@code uuidForEvents}。
     *
     * <p>读档重建的账户不会自动带这个字段（只有 {@code ShopSavedData.account(uuid)} 才会顺手赋上），
     * 而 {@code ShopManager.credit/debit} 靠它决定要不要发布 {@code BalanceChangedEvent}。
     * 这里统一补齐，否则通过公共 API 改钱时附属模组收不到余额变更通知。
     */
    private static PlayerAccount accountForEvents(MinecraftServer server, UUID uuid) {
        PlayerAccount account = account(server, uuid);
        if (account != null) {
            account.uuidForEvents = uuid;   // 不写存档，只用于事件/日志反查
        }
        return account;
    }

    private static void notifyOnline(MinecraftServer server, UUID uuid, Component message) {
        ServerPlayer online = server.getPlayerList().getPlayer(uuid);
        if (online != null && message != null) {
            online.sendSystemMessage(message);
        }
    }

    // ---------------------------------------------------------------- 经济

    public static final class Economy implements EconomyApi {
        @Override
        public long balance(UUID target) {
            MinecraftServer server = serverOrNull();
            if (server == null) {
                return 0L;
            }
            PlayerAccount account = account(server, target);
            return account == null ? 0L : account.balance;
        }

        @Override
        public BalanceView balanceView(UUID target) {
            MinecraftServer server = serverOrNull();
            if (server == null) {
                return null;
            }
            PlayerAccount account = account(server, target);
            if (account == null) {
                return null;
            }
            long max = Config.maxBalanceLimit();
            return new BalanceView(account.balance, max == Long.MAX_VALUE ? 0L : max,
                    ShopManager.currencyName(server));
        }

        @Override
        public long maxBalance() {
            long max = Config.maxBalanceLimit();
            return max == Long.MAX_VALUE ? 0L : max;
        }

        @Override
        public ApiResult<Long> add(UUID target, long amount, String reason) {
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return ApiResult.fail(guard.code(), guard.message());
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            if (amount <= 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "amount 必须 > 0（支出请用 take）");
            }
            PlayerAccount account = accountForEvents(server, target);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            long limit = Config.maxBalanceLimit();
            if (account.balance >= limit) {
                return ApiResult.fail(ApiErrorCode.LIMIT_EXCEEDED, "余额已达上限");
            }
            long credited = ShopManager.credit(account, amount, limit);
            if (credited <= 0L) {
                return ApiResult.fail(ApiErrorCode.LIMIT_EXCEEDED, "余额已达上限");
            }
            long rest = amount - credited;
            if (rest > 0L) {
                // 装不下的部分转金钱邮件，绝不丢弃
                ShopManager.addMoneyMail(server, target, rest, ItemStack.EMPTY, SOURCE_API, "系统", null);
            }
            TransactionLog.record(server, target, TransactionLog.EXTERNAL, "API",
                    amount, account.balance, safeReason(reason));
            data(server).setDirty();
            notifyOnline(server, target, Component.translatable("msg.module_shop.received_money", credited));
            // 在线玩家立即重推快照，否则顶栏余额会停在旧值，直到下次有人触发快照才“突然”变化。
            ShopManager.refreshOnline(server, target);
            return ApiResult.ok(credited);
        }

        @Override
        public ApiResult<Long> take(UUID target, long amount, String reason) {
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return ApiResult.fail(guard.code(), guard.message());
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            if (amount <= 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "amount 必须 > 0（收入请用 add）");
            }
            PlayerAccount account = accountForEvents(server, target);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            if (account.balance < amount) {
                // 语义：余额不足整笔失败，绝不扣到 0
                return ApiResult.fail(ApiErrorCode.INSUFFICIENT_FUNDS,
                        "余额不足：需要 " + amount + "，现有 " + account.balance);
            }
            long beforeBalance = account.balance;
            // 走统一扣款入口：与商店 / 拍卖 / 交易同一条路径（余额终审 + BalanceChangedEvent），
            // 不再自己 `account.balance -= amount`，避免这里成为第二条“直接改钱”的写路径。
            if (ShopManager.debit(account, amount, safeReason(reason)) < 0L) {
                return ApiResult.fail(ApiErrorCode.INSUFFICIENT_FUNDS,
                        "余额不足：需要 " + amount + "，现有 " + beforeBalance);
            }
            TransactionLog.record(server, target, TransactionLog.EXTERNAL, "API",
                    -amount, account.balance, safeReason(reason));
            data(server).setDirty();
            // 扣钱同样要立刻同步界面，否则玩家会看到旧余额，过一阵才“莫名其妙”变少。
            ShopManager.refreshOnline(server, target);
            return ApiResult.ok(amount);
        }

        @Override
        public String currencyName() {
            MinecraftServer server = serverOrNull();
            if (server == null) {
                return "星币";
            }
            String name = ShopManager.currencyName(server);
            return (name == null || name.isBlank()) ? "星币" : name;
        }

        @Override
        public boolean isPhysicalCurrencyEnabled() {
            return PhysicalCurrencyConfig.get().isActive();
        }

        @Override
        public List<CurrencyTierView> physicalTiers(UUID target) {
            MinecraftServer server = serverOrNull();
            PhysicalCurrencyConfig cfg = PhysicalCurrencyConfig.get();
            if (server == null || !cfg.isActive()) {
                return List.of();
            }
            List<ResolvedTier> tiers = cfg.resolveTiers(server.registryAccess());
            if (tiers.isEmpty()) {
                return List.of();
            }
            ServerPlayer online = target == null ? null : server.getPlayerList().getPlayer(target);
            int[] owned = online != null
                    ? PhysicalCurrencyEngine.countInventory(online.getInventory(), tiers)
                    : new int[tiers.size()];
            List<CurrencyTierView> out = new ArrayList<>(tiers.size());
            for (int i = 0; i < tiers.size(); i++) {
                ResolvedTier rt = tiers.get(i);
                out.add(new CurrencyTierView(
                        rt.spec.tierKey(),
                        tierDisplayName(rt),
                        rt.spec.itemId,
                        rt.spec.value,
                        Math.max(1, rt.spec.stepRatio),
                        rt.template,
                        owned[i]));
            }
            return List.copyOf(out);
        }

        @Override
        public CurrencyUnit activeCurrency() {
            PhysicalCurrencyConfig cfg = PhysicalCurrencyConfig.get();
            if (cfg.isActive() && cfg.addonDefaultTierKey != null && !cfg.addonDefaultTierKey.isBlank()) {
                MinecraftServer server = serverOrNull();
                if (server != null) {
                    ResolvedTier resolved = cfg.findResolvedTier(cfg.addonDefaultTierKey, server.registryAccess());
                    if (resolved != null && !resolved.template.isEmpty()) {
                        return toCurrencyUnit(resolved);
                    }
                } else {
                    CurrencyTier tier = cfg.findTier(cfg.addonDefaultTierKey);
                    if (tier != null) {
                        return CurrencyUnit.physical(tier.tierKey(), tierLabelFallback(tier), tier.value, ItemStack.EMPTY);
                    }
                }
            }
            return CurrencyUnit.star(currencyName());
        }

        /** 纯逻辑解析结果（与 {@link #resolveCurrency} 共享唯一真相源，供无 MC Bootstrap 单测直接校验）。 */
        public record ResolvedCurrencyMeta(boolean physical, String tierKey, String displayName, long unitValue) {
        }

        public ResolvedCurrencyMeta resolveCurrencyMeta(String tierKeyOrEmpty) {
            if (tierKeyOrEmpty == null || tierKeyOrEmpty.isBlank()
                    || "star".equalsIgnoreCase(tierKeyOrEmpty.trim())) {
                return new ResolvedCurrencyMeta(false, "", currencyName(), 1L);
            }
            String key = tierKeyOrEmpty.trim();
            PhysicalCurrencyConfig cfg = PhysicalCurrencyConfig.get();
            MinecraftServer server = serverOrNull();
            if (server != null) {
                ResolvedTier resolved = cfg.findResolvedTier(key, server.registryAccess());
                if (resolved != null && !resolved.template.isEmpty()) {
                    return new ResolvedCurrencyMeta(true, resolved.spec.tierKey(),
                            tierDisplayName(resolved), resolved.spec.value);
                }
            }
            CurrencyTier tier = cfg.findTier(key);
            if (tier != null) {
                return new ResolvedCurrencyMeta(true, tier.tierKey(), tierLabelFallback(tier), tier.value);
            }
            return new ResolvedCurrencyMeta(true, key, key, 1L);
        }

        @Override
        public CurrencyUnit resolveCurrency(String tierKeyOrEmpty) {
            ResolvedCurrencyMeta meta = resolveCurrencyMeta(tierKeyOrEmpty);
            if (!meta.physical()) {
                return CurrencyUnit.star(meta.displayName());
            }
            ItemStack icon = ItemStack.EMPTY;
            MinecraftServer server = serverOrNull();
            if (server != null) {
                ResolvedTier resolved = PhysicalCurrencyConfig.get()
                        .findResolvedTier(meta.tierKey(), server.registryAccess());
                if (resolved != null && !resolved.template.isEmpty()) {
                    icon = resolved.template;
                }
            }
            return CurrencyUnit.physical(meta.tierKey(), meta.displayName(), meta.unitValue(), icon);
        }

        @Override
        public long balance(UUID target, CurrencyUnit unit) {
            if (unit == null || !unit.physical()) {
                return balance(target);
            }
            MinecraftServer server = serverOrNull();
            if (server == null || target == null) {
                return 0L;
            }
            ServerPlayer online = server.getPlayerList().getPlayer(target);
            if (online == null) {
                return 0L;
            }
            PhysicalCurrencyConfig cfg = PhysicalCurrencyConfig.get();
            if (!cfg.isActive()) {
                return 0L;
            }
            List<ResolvedTier> tiers = cfg.resolveTiers(server.registryAccess());
            if (tiers.isEmpty()) {
                return 0L;
            }
            String canonical = cfg.canonicalTierKey(unit.tierKey());
            int idx = -1;
            for (int i = 0; i < tiers.size(); i++) {
                String tk = tiers.get(i).spec.tierKey();
                if (tk.equals(canonical) || tk.equals(unit.tierKey())) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) {
                return 0L;
            }
            long[] values = new long[tiers.size()];
            for (int i = 0; i < tiers.size(); i++) {
                values[i] = tiers.get(i).spec.value;
            }
            int[] owned = PhysicalCurrencyEngine.countInventory(online.getInventory(), tiers);
            return PhysicalCurrencyEngine.maxPayableTierCount(idx, values, owned);
        }

        @Override
        public ApiResult<Long> add(UUID target, CurrencyUnit unit, long amount, String reason) {
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return ApiResult.fail(guard.code(), guard.message());
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            if (amount <= 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "amount 必须 > 0（支出请用 take）");
            }
            if (unit == null || !unit.physical()) {
                PlayerAccount account = accountForEvents(server, target);
                if (account == null) {
                    return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
                }
                long limit = Config.maxBalanceLimit();
                long credited = account.balance >= limit ? 0L : ShopManager.credit(account, amount, limit);
                long rest = amount - credited;
                if (rest > 0L) {
                    ShopManager.addMoneyMail(server, target, rest, ItemStack.EMPTY, SOURCE_API, "系统", null);
                }
                TransactionLog.record(server, target, TransactionLog.EXTERNAL, "API",
                        amount, account.balance, safeReason(reason));
                data(server).setDirty();
                ServerPlayer online = server.getPlayerList().getPlayer(target);
                if (online != null) {
                    if (credited > 0L) {
                        online.sendSystemMessage(Component.translatable("msg.module_shop.received_money", credited));
                    }
                    ShopManager.sendSnapshot(online, null, true);
                }
                return ApiResult.ok(amount);
            }
            if (unit.tierKey() == null || unit.tierKey().isBlank()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "实体货币档位不能为空");
            }
            if (PhysicalCurrencyEngine.buildPhysicalTierStacks(server.registryAccess(), unit.tierKey(), amount).isEmpty()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "无法解析实体货币档位：" + unit.tierKey());
            }
            CurrencySettlement.payoutPhysTier(server, target, unit.tierKey(), amount, SOURCE_API);
            PlayerAccount acc = account(server, target);
            long bal = acc != null ? acc.balance : 0L;
            String note = safeReason(reason) + " (" + amount + " " + unit.displayName() + ")";
            TransactionLog.record(server, target, TransactionLog.EXTERNAL, "API", amount, bal, note);
            data(server).setDirty();
            ServerPlayer online = server.getPlayerList().getPlayer(target);
            if (online != null) {
                online.sendSystemMessage(Component.translatableWithFallback(
                        "msg.module_shop.received_phys", "已到账 %s %s", amount, unit.displayName()));
                ShopManager.sendSnapshot(online, null, true);
            }
            return ApiResult.ok(amount);
        }

        @Override
        public ApiResult<Long> take(UUID target, CurrencyUnit unit, long amount, String reason) {
            if (unit == null || !unit.physical()) {
                // 星币账本：take(UUID, long, String) 内部已经负责余额扣减、流水、事件与在线快照刷新。
                return take(target, amount, reason);
            }
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return ApiResult.fail(guard.code(), guard.message());
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            if (amount <= 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "amount 必须 > 0（收入请用 add）");
            }
            if (unit.tierKey() == null || unit.tierKey().isBlank()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "实体货币档位不能为空");
            }
            ServerPlayer online = server.getPlayerList().getPlayer(target);
            if (online == null) {
                return ApiResult.fail(ApiErrorCode.PLAYER_OFFLINE, "玩家不在线，无法扣除背包实体货币");
            }
            CurrencySettlement.PayResult pay = CurrencySettlement.payPhysTier(
                    online, unit.tierKey(), amount, SOURCE_API);
            if (!pay.ok()) {
                return ApiResult.fail(ApiErrorCode.INSUFFICIENT_FUNDS, pay.failFallback());
            }
            PlayerAccount acc = account(server, target);
            long bal = acc != null ? acc.balance : 0L;
            String note = safeReason(reason) + " (" + amount + " " + unit.displayName() + ")";
            TransactionLog.record(server, target, TransactionLog.EXTERNAL, "API", -amount, bal, note);
            data(server).setDirty();
            ShopManager.sendSnapshot(online, null, true);
            return ApiResult.ok(amount);
        }

        private static String tierDisplayName(ResolvedTier rt) {
            if (rt.spec.label != null && !rt.spec.label.isBlank()) {
                return rt.spec.label;
            }
            if (rt.template != null && !rt.template.isEmpty()) {
                return rt.template.getHoverName().getString();
            }
            return rt.spec.itemId == null ? "" : rt.spec.itemId;
        }

        private static String tierLabelFallback(CurrencyTier tier) {
            if (tier.label != null && !tier.label.isBlank()) {
                return tier.label;
            }
            return tier.itemId == null ? "" : tier.itemId;
        }

        private static CurrencyUnit toCurrencyUnit(ResolvedTier rt) {
            return CurrencyUnit.physical(rt.spec.tierKey(), tierDisplayName(rt), rt.spec.value, rt.template);
        }
    }

    // ---------------------------------------------------------------- 物品投递

    public static final class Items implements ItemDeliveryApi {
        @Override
        public ApiResult<Void> give(UUID target, ItemStack stack) {
            List<ItemStack> one = new ArrayList<>();
            if (stack != null && !stack.isEmpty()) {
                one.add(stack);
            }
            return giveAll(target, one);
        }

        @Override
        public ApiResult<Void> giveAll(UUID target, List<ItemStack> stacks) {
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return guard;
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            List<ItemStack> clean = new ArrayList<>();
            if (stacks != null) {
                for (ItemStack stack : stacks) {
                    if (stack != null && !stack.isEmpty() && stack.getCount() > 0) {
                        clean.add(stack.copy());
                    }
                }
            }
            if (clean.isEmpty()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "没有可发放的物品");
            }
            if (account(server, target) == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            ServerPlayer online = server.getPlayerList().getPlayer(target);
            if (online != null) {
                // 在线：逐件走既有兜底（背包 → 满则邮箱）
                for (ItemStack stack : clean) {
                    ShopManager.addItemOrMail(online, stack, SOURCE_API);
                }
                return ApiResult.ok();
            }
            // 离线：一封多附件邮件
            MailTemplates.DraftMail draft = MailTemplates.build(
                    MailTemplates.Template.API_MAIL, MailTemplates.map(
                            "player", ShopManager.nameOf(server, target)))
                    .title("奖励发放")
                    .content("您有一条来自系统的物品奖励，已附在附件中，请查收。")
                    .source(SOURCE_API);
            for (ItemStack stack : clean) {
                draft.addItem(stack);
            }
            ShopManager.addMailDraft(server, target, draft);
            return ApiResult.ok();
        }
    }

    // ---------------------------------------------------------------- 邮箱

    public static final class Mail implements MailApi {
        @Override
        public ApiResult<String> sendItemMail(UUID target, String title, String body, List<ItemStack> items) {
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return ApiResult.fail(guard.code(), guard.message());
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            if (account(server, target) == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            MailTemplates.DraftMail draft = MailTemplates.build(
                    MailTemplates.Template.API_MAIL, MailTemplates.map(
                            "player", ShopManager.nameOf(server, target)))
                    .title(title == null || title.isBlank() ? "系统邮件" : title)
                    .content(body == null ? "" : body)
                    .source(SOURCE_API);
            if (items != null) {
                for (ItemStack stack : items) {
                    if (stack != null && !stack.isEmpty()) {
                        draft.addItem(stack.copy());
                    }
                }
            }
            ShopManager.addMailDraft(server, target, draft);
            return ApiResult.ok("api-" + System.nanoTime());
        }

        @Override
        public ApiResult<String> sendMoneyMail(UUID target, long amount, String title, String body) {
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return ApiResult.fail(guard.code(), guard.message());
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            if (amount <= 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "amount 必须 > 0");
            }
            if (account(server, target) == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            MailTemplates.DraftMail draft = MailTemplates.build(
                    MailTemplates.Template.API_MAIL, MailTemplates.map(
                            "player", ShopManager.nameOf(server, target)))
                    .title(title == null || title.isBlank() ? "金额邮件" : title)
                    .content(body == null ? "" : body)
                    .money(amount)
                    .source(SOURCE_API);
            ShopManager.addMailDraft(server, target, draft);
            return ApiResult.ok("api-" + System.nanoTime());
        }

        @Override
        public List<MailInfo> mailbox(UUID target) {
            List<MailInfo> out = new ArrayList<>();
            MinecraftServer server = serverOrNull();
            if (server == null || target == null) {
                return out;
            }
            PlayerAccount account = account(server, target);
            if (account == null) {
                return out;
            }
            List<MailEntry> mails = new ArrayList<>(account.mailbox);
            mails.sort((a, b) -> Long.compare(b.sentAt, a.sentAt));
            for (MailEntry entry : mails) {
                List<ItemStack> items = new ArrayList<>();
                if (entry.stack != null && !entry.stack.isEmpty()) {
                    items.add(entry.stack.copy());
                }
                for (ItemStack extra : entry.stacks) {
                    if (extra != null && !extra.isEmpty()) {
                        items.add(extra.copy());
                    }
                }
                out.add(new MailInfo(entry.mailId, entry.title, entry.sender, entry.currencyAmount,
                        items, entry.isClaimed, entry.isViewed, entry.sentAt, entry.expireAt));
            }
            return out;
        }

        @Override
        public int unclaimed(UUID target) {
            int count = 0;
            MinecraftServer server = serverOrNull();
            if (server == null || target == null) {
                return 0;
            }
            PlayerAccount account = account(server, target);
            if (account == null) {
                return 0;
            }
            for (MailEntry entry : account.mailbox) {
                if (!entry.isClaimed && (entry.currencyAmount > 0L
                        || (entry.stack != null && !entry.stack.isEmpty())
                        || !entry.stacks.isEmpty())) {
                    count++;
                }
            }
            return count;
        }
    }

    // ---------------------------------------------------------------- 流水

    public static final class History implements HistoryApi {
        @Override
        public List<TransactionInfo> history(UUID target, int limit) {
            List<TransactionInfo> out = new ArrayList<>();
            MinecraftServer server = serverOrNull();
            if (server == null || target == null) {
                return out;
            }
            PlayerAccount account = account(server, target);
            if (account == null) {
                return out;
            }
            int max = limit <= 0 ? 50 : Math.min(limit, 200);
            List<TransactionEntry> list = account.transactions;
            for (int i = list.size() - 1; i >= 0 && out.size() < max; i--) {
                TransactionEntry entry = list.get(i);
                out.add(new TransactionInfo(entry.time, entry.type, entry.counterParty, entry.amount,
                        entry.balanceAfter, entry.note));
            }
            return out;
        }

        @Override
        public ApiResult<Void> record(UUID target, String type, String counterParty, long amount, String note) {
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return guard;
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            if (amount == 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "amount 不能为 0");
            }
            PlayerAccount account = account(server, target);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            TransactionLog.record(server, target,
                    type == null || type.isBlank() ? TransactionLog.EXTERNAL : type,
                    counterParty == null ? "" : counterParty, amount, account.balance, note);
            data(server).setDirty();
            return ApiResult.ok();
        }
    }

    // ---------------------------------------------------------------- 签到（只读）

    public static final class Daily implements DailyApi {
        @Override
        public SignInView signIn(UUID target) {
            MinecraftServer server = serverOrNull();
            if (server == null || target == null) {
                return null;
            }
            if (account(server, target) == null) {
                return null;
            }
            ShopSavedData data = data(server);
            SignInData signIn = data.signIns.get(target);
            if (signIn == null) {
                return new SignInView(false, 0, 0, 0L, data.signInBaseDaily);
            }
            long today = ShopManager.realDay();
            return new SignInView(signIn.signedOn(today), signIn.streak, signIn.bestStreak,
                    signIn.lastSignDay, data.signInBaseDaily);
        }

        @Override
        public boolean canSignToday(UUID target) {
            MinecraftServer server = serverOrNull();
            if (server == null || target == null) {
                return false;
            }
            ShopSavedData data = data(server);
            if (!data.signInEnabled) {
                return false;
            }
            SignInData signIn = data.signIns.get(target);
            return signIn == null || !signIn.signedOn(ShopManager.realDay());
        }

        @Override
        public List<cn.autoforged.module_shop.api.view.ActivityView> activities() {
            List<cn.autoforged.module_shop.api.view.ActivityView> out = new ArrayList<>();
            MinecraftServer server = serverOrNull();
            if (server == null) {
                return out;
            }
            ShopSavedData data = data(server);
            List<cn.autoforged.module_shop.data.ActivityDay> list =
                    new ArrayList<>(data.activityDays.values());
            list.sort((a, b) -> Long.compare(a.day, b.day));
            for (cn.autoforged.module_shop.data.ActivityDay act : list) {
                if (act == null) {
                    continue;
                }
                int rewardCount = act.rewards == null ? 0 : act.rewards.size();
                if (act.stack != null && !act.stack.isEmpty()) {
                    rewardCount++;
                }
                if (act.gift != null && !act.gift.isEmpty()) {
                    rewardCount++;
                }
                out.add(new cn.autoforged.module_shop.api.view.ActivityView(
                        act.day, act.title, act.note, act.money, rewardCount, act.hour));
            }
            return out;
        }
    }

    // ---------------------------------------------------------------- 商店（只读）

    public static final class Shop implements cn.autoforged.module_shop.api.ShopApi {
        @Override
        public List<ShopItemView> dailyShop(UUID playerId) {
            List<ShopItemView> out = new ArrayList<>();
            MinecraftServer server = serverOrNull();
            if (server == null || playerId == null) {
                return out;
            }
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return out;
            }
            int index = 0;
            for (DailyShopEntry entry : account.dailyShop) {
                if (entry == null || entry.stack == null || entry.stack.isEmpty()) {
                    index++;
                    continue;
                }
                out.add(view("daily-" + index, entry.sourceOfferId, entry.stack, entry.price,
                        entry.remaining(), entry.limit <= 0));
                index++;
            }
            return out;
        }

        @Override
        public List<ShopItemView> mall() {
            List<ShopItemView> out = new ArrayList<>();
            MinecraftServer server = serverOrNull();
            if (server == null) {
                return out;
            }
            List<MallItem> pool = new ArrayList<>(data(server).mallPool);
            int index = 0;
            for (MallItem item : pool) {
                if (item == null || item.stack == null || item.stack.isEmpty()) {
                    index++;
                    continue;
                }
                out.add(view("mall-" + index, item.entryId, item.stack, item.price, item.available(),
                        item.unlimited()));
                index++;
            }
            return out;
        }

        @Override
        public List<ShopItemView> buyback(UUID playerId) {
            List<ShopItemView> out = new ArrayList<>();
            MinecraftServer server = serverOrNull();
            if (server == null || playerId == null) {
                return out;
            }
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return out;
            }
            int index = 0;
            for (DailyBuybackEntry entry : account.dailyBuyback) {
                if (entry == null || entry.stack == null || entry.stack.isEmpty()) {
                    index++;
                    continue;
                }
                out.add(view("buyback-" + index, entry.sourceOfferId, entry.stack, entry.price,
                        entry.remaining(), false));
                index++;
            }
            return out;
        }

        private static ShopItemView view(String id, String entryId, ItemStack stack, long price, int stock,
                boolean unlimited) {
            return new ShopItemView(id, entryId, stack.copy(), price, stock, unlimited);
        }

        // ------------------------------------------------------------ 执行类（带校验）

        @Override
        public ApiResult<Void> buyDaily(UUID playerId, int index, int count, long expectedPrice) {
            ApiResult<Void> guard = checkThread(serverOrNull());
            if (guard != null) {
                return guard;
            }
            MinecraftServer server = serverOrNull();
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            List<DailyShopEntry> offers = account.dailyShop;
            if (index < 0 || index >= offers.size()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "商品下标越界：" + index);
            }
            DailyShopEntry offer = offers.get(index);
            if (offer == null || offer.stack == null || offer.stack.isEmpty()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "该商品不存在");
            }
            ApiResult<Void> countGuard = checkCount(count);
            if (countGuard != null) {
                return countGuard;
            }
            if (offer.remaining() <= 0) {
                return ApiResult.fail(ApiErrorCode.SOLD_OUT, "该商品今天已买满");
            }
            int buyCount = Math.min(count, offer.remaining());
            cn.autoforged.module_shop.data.PriceSpec unitSpec = offer.resolvePriceSpec();
            cn.autoforged.module_shop.data.PriceSpec totalSpec = unitSpec.scale(buyCount);
            if (!totalSpec.isValid()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "价格非法");
            }
            if (unitSpec.supportsStar()) {
                ApiResult<Void> priceGuard = checkPrice(expectedPrice, offer.price);
                if (priceGuard != null) {
                    return priceGuard;
                }
            }
            ServerPlayer online = onlineOf(server, playerId);
            if (online == null) {
                return ApiResult.fail(ApiErrorCode.PLAYER_OFFLINE, "购买需要玩家在线");
            }
            var plan = cn.autoforged.module_shop.shop.currency.CurrencySettlement.planSpec(
                    online, account, unitSpec, buyCount, null);
            if (!plan.ok()) {
                return ApiResult.fail(ApiErrorCode.INSUFFICIENT_FUNDS, plan.failFallback());
            }
            long balBefore = Math.max(0L, account.balance);
            int beforeBought = offer.bought;
            String itemId = "daily-" + index;
            ItemStack bought = offer.stack.copy();
            ShopManager.buyShop(online, index, count);
            int deltaBought = Math.max(0, offer.bought - beforeBought);
            if (deltaBought <= 0) {
                // 内部方法没有成交（可能刚被买满 / 价格变动 / 防套利保护）
                return ApiResult.fail(ApiErrorCode.SOLD_OUT, "未成交（可能刚被买满）");
            }
            long paid = Math.max(0L, balBefore - Math.max(0L, account.balance));
            if (paid <= 0L && unitSpec.mode == cn.autoforged.module_shop.data.PriceSpec.CurrencyMode.STAR_ONLY) {
                paid = offer.price * (long) deltaBought;
            }
            cn.autoforged.module_shop.api.event.ApiEvents.post(
                    new cn.autoforged.module_shop.api.event.PurchaseCompletedEvent(
                            playerId, "daily", itemId, bought, deltaBought, paid));
            return ApiResult.ok();
        }

        @Override
        public ApiResult<Void> buyMall(UUID playerId, int index, int count, long expectedPrice) {
            ApiResult<Void> guard = checkThread(serverOrNull());
            if (guard != null) {
                return guard;
            }
            MinecraftServer server = serverOrNull();
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            List<MallItem> pool = data(server).mallPool;
            if (index < 0 || index >= pool.size()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "商品下标越界：" + index);
            }
            MallItem item = pool.get(index);
            if (item == null || item.stack == null || item.stack.isEmpty()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "该商品不存在");
            }
            ApiResult<Void> countGuard = checkCount(count);
            if (countGuard != null) {
                return countGuard;
            }
            if (!item.unlimited() && item.available() <= 0) {
                return ApiResult.fail(ApiErrorCode.SOLD_OUT, "该商品已售罄");
            }
            int buyCount = item.unlimited() ? count : Math.min(count, item.available());
            cn.autoforged.module_shop.data.PriceSpec unitSpec = item.resolvePriceSpec();
            cn.autoforged.module_shop.data.PriceSpec totalSpec = unitSpec.scale(buyCount);
            if (!totalSpec.isValid()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "价格非法");
            }
            if (unitSpec.supportsStar()) {
                ApiResult<Void> priceGuard = checkPrice(expectedPrice, item.price);
                if (priceGuard != null) {
                    return priceGuard;
                }
            }
            ServerPlayer online = onlineOf(server, playerId);
            if (online == null) {
                return ApiResult.fail(ApiErrorCode.PLAYER_OFFLINE, "购买需要玩家在线");
            }
            var plan = cn.autoforged.module_shop.shop.currency.CurrencySettlement.planSpec(
                    online, account, totalSpec, 1, null);
            if (!plan.ok()) {
                return ApiResult.fail(ApiErrorCode.INSUFFICIENT_FUNDS, plan.failFallback());
            }
            long balBefore = Math.max(0L, account.balance);
            int stockBefore = Config.mallStockPersonal() && !item.unlimited()
                    ? item.remainingFor(playerId) : item.available();
            long lastMallRecentTs = data(server).mallRecent.isEmpty()
                    ? 0L : data(server).mallRecent.get(data(server).mallRecent.size() - 1).time;
            int mallRecentCountBefore = data(server).mallRecent.size();
            String itemId = "mall-" + index;
            ItemStack bought = item.stack.copy();
            ShopManager.buyMall(online, index, count);
            int stockAfter = Config.mallStockPersonal() && !item.unlimited()
                    ? item.remainingFor(playerId) : item.available();
            boolean boughtAny = (!item.unlimited() && stockAfter < stockBefore)
                    || (!data(server).mallRecent.isEmpty()
                    && (data(server).mallRecent.size() > mallRecentCountBefore
                    || data(server).mallRecent.get(data(server).mallRecent.size() - 1).time != lastMallRecentTs));
            if (!boughtAny) {
                return ApiResult.fail(ApiErrorCode.SOLD_OUT, "未成交（可能刚被买空）");
            }
            long paid = Math.max(0L, balBefore - Math.max(0L, account.balance));
            if (paid <= 0L && totalSpec.mode == cn.autoforged.module_shop.data.PriceSpec.CurrencyMode.STAR_ONLY) {
                paid = totalSpec.starPrice;
            }
            cn.autoforged.module_shop.api.event.ApiEvents.post(
                    new cn.autoforged.module_shop.api.event.PurchaseCompletedEvent(
                            playerId, "mall", itemId, bought, buyCount, paid));
            return ApiResult.ok();
        }

        @Override
        public ApiResult<Void> sellBuyback(UUID playerId, int index, int count) {
            ApiResult<Void> guard = checkThread(serverOrNull());
            if (guard != null) {
                return guard;
            }
            MinecraftServer server = serverOrNull();
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            List<DailyBuybackEntry> offers = account.dailyBuyback;
            if (index < 0 || index >= offers.size()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "收购项下标越界：" + index);
            }
            DailyBuybackEntry offer = offers.get(index);
            if (offer == null || offer.stack == null || offer.stack.isEmpty()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "该收购项不存在");
            }
            ApiResult<Void> countGuard = checkCount(count);
            if (countGuard != null) {
                return countGuard;
            }
            if (offer.remaining() <= 0) {
                return ApiResult.fail(ApiErrorCode.SOLD_OUT, "今天的收购份额已满");
            }
            ServerPlayer online = onlineOf(server, playerId);
            if (online == null) {
                return ApiResult.fail(ApiErrorCode.PLAYER_OFFLINE, "出售需要玩家在线");
            }
            long balBefore = Math.max(0L, account.balance);
            int soldBefore = offer.sold;
            String itemId = "buyback-" + index;
            ItemStack sold = offer.stack.copy();
            ShopManager.sellBuyback(online, index, count);
            int deltaSold = Math.max(0, offer.sold - soldBefore);
            if (deltaSold <= 0) {
                return ApiResult.fail(ApiErrorCode.SOLD_OUT, "未成交（可能背包里没有该物品）");
            }
            long earned = Math.max(0L, Math.max(0L, account.balance) - balBefore);
            if (earned <= 0L && offer.resolvePriceSpec().mode == cn.autoforged.module_shop.data.PriceSpec.CurrencyMode.STAR_ONLY) {
                earned = offer.price * (long) deltaSold;
            }
            cn.autoforged.module_shop.api.event.ApiEvents.post(
                    new cn.autoforged.module_shop.api.event.SellCompletedEvent(
                            playerId, "buyback", itemId, sold, deltaSold, earned));
            return ApiResult.ok();
        }

        /** 在线玩家；不存在返回 null。 */
        private static ServerPlayer onlineOf(MinecraftServer server, UUID id) {
            if (server == null || id == null) {
                return null;
            }
            return server.getPlayerList().getPlayer(id);
        }

        /** 数量校验：1..64。 */
        private static ApiResult<Void> checkCount(int count) {
            if (count < 1 || count > 64) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "count 必须在 1..64 之间");
            }
            return null;
        }

        /** 价格校验：expectedPrice <= 0 表示不校验。 */
        private static ApiResult<Void> checkPrice(long expectedPrice, long actualPrice) {
            if (expectedPrice > 0L && expectedPrice != actualPrice) {
                return ApiResult.fail(ApiErrorCode.PRICE_CHANGED,
                        "价格已变化：你看到 " + expectedPrice + "，当前 " + actualPrice);
            }
            return null;
        }

        // ------------------------------------------------------------ 拍卖 / 求购 / 摊位（第五批）

        @Override
        public List<cn.autoforged.module_shop.api.view.AuctionView> auctions() {
            List<cn.autoforged.module_shop.api.view.AuctionView> out = new ArrayList<>();
            MinecraftServer server = serverOrNull();
            if (server == null) {
                return out;
            }
            long now = System.currentTimeMillis();
            for (cn.autoforged.module_shop.data.AuctionEntry auction
                    : new ArrayList<>(data(server).auctions)) {
                if (auction == null || auction.stack == null || auction.stack.isEmpty()) {
                    continue;
                }
                out.add(new cn.autoforged.module_shop.api.view.AuctionView(
                        auction.id, auction.seller, auction.sellerName, auction.stack.copy(),
                        auction.startPrice, auction.currentBid, auction.topBidder, auction.endTime,
                        now >= auction.endTime));
            }
            return out;
        }

        @Override
        public ApiResult<Void> bid(UUID playerId, long auctionId, long amount) {
            ApiResult<Void> guard = checkThread(serverOrNull());
            if (guard != null) {
                return guard;
            }
            MinecraftServer server = serverOrNull();
            if (playerId == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "playerId 不能为空");
            }
            if (amount <= 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "出价必须 > 0");
            }
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            cn.autoforged.module_shop.data.AuctionEntry target = null;
            for (cn.autoforged.module_shop.data.AuctionEntry entry : data(server).auctions) {
                if (entry.id == auctionId) {
                    target = entry;
                    break;
                }
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "拍卖不存在：" + auctionId);
            }
            if (System.currentTimeMillis() >= target.endTime) {
                return ApiResult.fail(ApiErrorCode.SOLD_OUT, "拍卖已结束");
            }
            if (playerId.equals(target.seller)) {
                return ApiResult.fail(ApiErrorCode.NO_PERMISSION, "不能给自己的拍卖出价");
            }
            long floor = Math.max(target.startPrice, target.currentBid + 1L);
            if (amount < floor) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT,
                        "出价过低：至少要 " + floor + "，当前 " + target.currentBid);
            }
            ServerPlayer online = onlineOf(server, playerId);
            if (online == null) {
                return ApiResult.fail(ApiErrorCode.PLAYER_OFFLINE, "出价需要玩家在线");
            }
            long needAmount = playerId.equals(target.topBidder)
                    ? Math.max(0L, amount - target.currentBid) : amount;
            if (target.isPhysical()) {
                var physPlan = cn.autoforged.module_shop.shop.currency.CurrencySettlement.planSpec(
                        online, account, target.specOf(needAmount), 1, "phys");
                if (!physPlan.ok()) {
                    return ApiResult.fail(ApiErrorCode.INSUFFICIENT_FUNDS, physPlan.failFallback());
                }
            } else if (account.balance < needAmount) {
                return ApiResult.fail(ApiErrorCode.INSUFFICIENT_FUNDS,
                        "余额不足：需要 " + needAmount + "，现有 " + account.balance);
            }
            CompoundTag tag = new CompoundTag();
            tag.putLong("id", auctionId);
            tag.putString("amount", Long.toString(amount));
            ShopManager.placeBid(online, tag);
            if (!playerId.equals(target.topBidder) || target.currentBid < amount) {
                return ApiResult.fail(ApiErrorCode.INTERNAL_ERROR, "出价未成交（服务端拒绝）");
            }
            cn.autoforged.module_shop.api.event.ApiEvents.post(
                    new cn.autoforged.module_shop.api.event.AuctionBidPlacedEvent(
                            playerId, auctionId, amount));
            return ApiResult.ok();
        }

        @Override
        public ApiResult<String> createDemand(UUID playerId, List<ItemStack> wanted, long rewardMoney) {
            ApiResult<Void> guard = checkThread(serverOrNull());
            if (guard != null) {
                return ApiResult.fail(guard.code(), guard.message());
            }
            MinecraftServer server = serverOrNull();
            if (!Config.demandEnabled()) {
                return ApiResult.fail(ApiErrorCode.DISABLED, "求购功能未启用");
            }
            if (playerId == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "playerId 不能为空");
            }
            if (rewardMoney < 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "悬赏不能为负");
            }
            List<ItemStack> clean = new ArrayList<>();
            if (wanted != null) {
                for (ItemStack stack : wanted) {
                    if (stack != null && !stack.isEmpty() && stack.getCount() > 0) {
                        clean.add(stack.copy());
                    }
                }
            }
            if (clean.isEmpty()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "想要清单不能为空");
            }
            if (clean.size() > 12) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "最多 12 种想要物品");
            }
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            ServerPlayer online = onlineOf(server, playerId);
            if (online == null) {
                return ApiResult.fail(ApiErrorCode.PLAYER_OFFLINE, "发布求购需要玩家在线");
            }
            int countBefore = data(server).demands.size();
            long moneyBefore = Math.max(0L, account.balance);
            CompoundTag tag = new CompoundTag();
            tag.putString("action", "demand_create");
            net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
            for (ItemStack stack : clean) {
                CompoundTag line = new CompoundTag();
                line.put("item", stack.saveOptional(server.registryAccess()));
                line.putInt("count", Math.min(64, Math.max(1, stack.getCount())));
                list.add(line);
            }
            tag.put("wants", list);
            tag.putString("reward_money", Long.toString(rewardMoney));
            ShopManager.demandCreate(online, tag);
            int countAfter = data(server).demands.size();
            if (countAfter <= countBefore) {
                // 内部校验失败（余额不够 / 超上限 / 配置关闭…）：无副作用
                return ApiResult.fail(ApiErrorCode.INTERNAL_ERROR,
                        "求购未创建（检查余额 / 每人条数上限 / 功能开关）");
            }
            String newId = "";
            for (cn.autoforged.module_shop.data.DemandEntry entry : data(server).demands) {
                if (playerId.equals(entry.requester)) {
                    newId = entry.id;
                }
            }
            long moneyAfter = Math.max(0L, account.balance);
            cn.autoforged.module_shop.api.event.ApiEvents.post(
                    new cn.autoforged.module_shop.api.event.DemandCreatedEvent(
                            playerId, newId, Math.max(0L, moneyBefore - moneyAfter), clean.size()));
            return ApiResult.ok(newId);
        }

        @Override
        public ApiResult<Void> cancelDemand(UUID playerId, String demandId) {
            ApiResult<Void> guard = checkThread(serverOrNull());
            if (guard != null) {
                return guard;
            }
            MinecraftServer server = serverOrNull();
            if (playerId == null || demandId == null || demandId.isBlank()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "参数不能为空");
            }
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            boolean exists = false;
            for (cn.autoforged.module_shop.data.DemandEntry entry : data(server).demands) {
                if (demandId.equals(entry.id)) {
                    exists = playerId.equals(entry.requester);
                    if (!exists) {
                        return ApiResult.fail(ApiErrorCode.NO_PERMISSION, "只能撤销自己的求购");
                    }
                    break;
                }
            }
            if (!exists) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "求购不存在：" + demandId);
            }
            ServerPlayer online = onlineOf(server, playerId);
            if (online == null) {
                return ApiResult.fail(ApiErrorCode.PLAYER_OFFLINE, "撤销求购需要玩家在线");
            }
            CompoundTag tag = new CompoundTag();
            tag.putString("id", demandId);
            ShopManager.demandCancel(online, tag);
            for (cn.autoforged.module_shop.data.DemandEntry entry : data(server).demands) {
                if (demandId.equals(entry.id)) {
                    return ApiResult.fail(ApiErrorCode.INTERNAL_ERROR, "撤销未生效（服务端拒绝）");
                }
            }
            return ApiResult.ok();
        }

        @Override
        public ApiResult<Void> stallList(UUID playerId, int stallIndex, int slot, int count, long price) {
            ApiResult<Void> guard = checkThread(serverOrNull());
            if (guard != null) {
                return guard;
            }
            MinecraftServer server = serverOrNull();
            if (playerId == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "playerId 不能为空");
            }
            if (stallIndex < 0 || slot < 0 || (slot >= 36 && slot != 40)) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "stallIndex/slot 越界（仅支持主背包 0..35 与副手 40）");
            }
            ApiResult<Void> countGuard = checkCount(count);
            if (countGuard != null) {
                return countGuard;
            }
            if (price <= 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "价格必须 > 0");
            }
            PlayerAccount account = account(server, playerId);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            ServerPlayer online = onlineOf(server, playerId);
            if (online == null) {
                return ApiResult.fail(ApiErrorCode.PLAYER_OFFLINE, "上架需要玩家在线");
            }
            ItemStack inSlot = online.getInventory().getItem(slot);
            if (inSlot.isEmpty() || inSlot.getCount() < count) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT,
                        "背包第 " + slot + " 槽没有足够的物品");
            }
            boolean listedOk = cn.autoforged.module_shop.shop.stall.StallService.listFromApi(online, slot, count, price);
            if (!listedOk) {
                return ApiResult.fail(ApiErrorCode.INTERNAL_ERROR, "上架未生效（服务端拒绝：库存上限/价格/手续费或摊位已满）");
            }
            return ApiResult.ok();
        }

        /** 溢出安全乘法（与内部实现一致）。 */
        private static long priceTimes(long price, int count) {
            if (price <= 0L || count <= 0) {
                return 0L;
            }
            long result;
            try {
                result = Math.multiplyExact(price, (long) count);
            } catch (ArithmeticException ex) {
                return 0L;
            }
            return result <= 0L ? 0L : result;
        }
    }

    // ---------------------------------------------------------------- 奖励（幂等）

    public static final class Reward implements RewardApi {
        @Override
        public ApiResult<Void> grantOnce(UUID target, String requestId, List<ItemStack> items, long money,
                String reason) {
            return grantOnce(target, requestId, items, null, money, reason);
        }

        @Override
        public ApiResult<Void> grantOnce(UUID target, String requestId, List<ItemStack> items,
                CurrencyUnit unit, long money, String reason) {
            MinecraftServer server = serverOrNull();
            ApiResult<Void> guard = checkThread(server);
            if (guard != null) {
                return guard;
            }
            if (target == null) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "target 不能为空");
            }
            if (requestId == null || requestId.isBlank()) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "requestId 不能为空（幂等键）");
            }
            if (money < 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "money 不能为负");
            }
            boolean isPhys = unit != null && unit.physical();
            if (isPhys && money > 0L) {
                if (unit.tierKey() == null || unit.tierKey().isBlank()) {
                    return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "实体货币档位不能为空");
                }
                if (PhysicalCurrencyEngine.buildPhysicalTierStacks(server.registryAccess(), unit.tierKey(), money).isEmpty()) {
                    return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "无法解析实体货币档位：" + unit.tierKey());
                }
            }
            List<ItemStack> clean = new ArrayList<>();
            if (items != null) {
                for (ItemStack stack : items) {
                    if (stack != null && !stack.isEmpty() && stack.getCount() > 0) {
                        clean.add(stack.copy());
                    }
                }
            }
            if (clean.isEmpty() && money <= 0L) {
                return ApiResult.fail(ApiErrorCode.INVALID_ARGUMENT, "奖励内容为空");
            }
            PlayerAccount account = account(server, target);
            if (account == null) {
                return ApiResult.fail(ApiErrorCode.UNKNOWN_PLAYER, "找不到该玩家的账户");
            }
            String key = target + "|" + requestId.trim();
            ShopSavedData data = data(server);
            if (data.apiRequests.contains(key)) {
                return ApiResult.fail(ApiErrorCode.DUPLICATE_REQUEST, "该奖励已经发放过：" + requestId);
            }
            // 先记幂等键再发放：同主线程内不会并发，避免"发放成功但键没记上"导致的重复。
            data.apiRequests.add(key);
            data.trimApiRequests();

            // 货币发放（虚拟主货币受上限溢出转邮件；实体货币走背包/高阶压箱/满包或离线邮件）
            if (money > 0L) {
                if (isPhys) {
                    CurrencySettlement.payoutPhysTier(server, target, unit.tierKey(), money, SOURCE_API);
                    String note = safeReason(reason) + " (" + money + " " + unit.displayName() + ")";
                    TransactionLog.record(server, target, TransactionLog.EXTERNAL, "奖励",
                            money, account.balance, note);
                } else {
                    long limit = Config.maxBalanceLimit();
                    long credited = ShopManager.credit(account, money, limit);
                    long rest = money - credited;
                    if (rest > 0L) {
                        ShopManager.addMoneyMail(server, target, rest, ItemStack.EMPTY, SOURCE_API, "系统", null);
                    }
                    TransactionLog.record(server, target, TransactionLog.EXTERNAL, "奖励",
                            money, account.balance, safeReason(reason));
                }
            }
            // 物品（在线背包 / 离线邮件）
            ServerPlayer online = server.getPlayerList().getPlayer(target);
            if (!clean.isEmpty()) {
                if (online != null) {
                    for (ItemStack stack : clean) {
                        ShopManager.addItemOrMail(online, stack, SOURCE_API);
                    }
                } else {
                    MailTemplates.DraftMail draft = MailTemplates.build(
                            MailTemplates.Template.API_MAIL, MailTemplates.map(
                                    "player", ShopManager.nameOf(server, target)))
                            .title("奖励发放")
                            .content(safeReason(reason))
                            .source(SOURCE_API);
                    for (ItemStack stack : clean) {
                        draft.addItem(stack);
                    }
                    ShopManager.addMailDraft(server, target, draft);
                }
            }
            data.setDirty();
            // 事件：奖励已发放（成功后发布）
            cn.autoforged.module_shop.api.event.ApiEvents.post(
                    new cn.autoforged.module_shop.api.event.RewardGrantedEvent(
                            target, requestId, Math.max(0L, money), clean.size(),
                            safeReason(reason)));
            if (isPhys && money > 0L) {
                notifyOnline(server, target, Component.translatableWithFallback(
                        "msg.module_shop.api_reward_phys", "已发放奖励：%s（%s %s）",
                        safeReason(reason), money, unit.displayName()));
            } else {
                notifyOnline(server, target, Component.translatable("msg.module_shop.api_reward",
                        safeReason(reason), money));
            }
            if (online != null) {
                ShopManager.sendSnapshot(online, null, true);
            }
            return ApiResult.ok();
        }
    }

    // ------------------------------------------------------------------ 商品目录（API 1.6）

    /**
     * 商品目录只读实现：直接读三池的**配置**定义（玩家每天抽到的实例不在这里），返回管理视角全量。
     *
     * <p>{@code entryId} 为空时（极旧运行中数据还没被 {@code ensureEntryIds} 补齐）照实返回空串，
     * 附属应按「无稳定 ID」处理，**不要**回退成列表下标——下标会随增删移位，绑错商品。
     */
    /** 管理员权限查询：直接复用商店自身的判定与提示流程，不再维护第二套规则。 */
    public static final class AdminAuth implements AdminAuthApi {
        @Override
        public boolean canEditAdmin(@Nullable ServerPlayer player) {
            return AdminAuthService.canEditAdmin(player);
        }

        @Override
        public boolean requireUnlockedAdmin(@Nullable ServerPlayer player) {
            return ShopManager.requireUnlockedAdmin(player);
        }
    }

    public static final class Catalog implements ShopCatalogApi {        @Override
        public List<CatalogEntryView> entries(ShopScope scope) {
            List<CatalogEntryView> out = new ArrayList<>();
            MinecraftServer server = ModuleShopApi.server();
            if (server == null || scope == null) {
                return out;
            }
            ShopSavedData data = data(server);
            switch (scope) {
                case MALL -> {
                    for (MallItem item : data.mallPool) {
                        if (item == null || item.stack == null || item.stack.isEmpty()) {
                            continue;
                        }
                        out.add(new CatalogEntryView(ShopScope.MALL, item.entryId, item.stack,
                                item.price, item.stock, item.unlimited()));
                    }
                }
                case DAILY_SHOP -> {
                    for (ConfiguredOffer offer : data.shopPool) {
                        if (offer == null || offer.stack == null || offer.stack.isEmpty()) {
                            continue;
                        }
                        // 配置池的 amount 就是「每日可购买上限」，0 表示未配置（按场景默认值，视为不限量）。
                        out.add(new CatalogEntryView(ShopScope.DAILY_SHOP, offer.entryId, offer.stack,
                                offer.price, offer.amount, offer.amount <= 0));
                    }
                }
                case DAILY_BUYBACK -> {
                    for (ConfiguredOffer offer : data.buybackPool) {
                        if (offer == null || offer.stack == null || offer.stack.isEmpty()) {
                            continue;
                        }
                        // 收购侧 amount 是「每日可收购次数上限」，0 表示未配置（视为不限量）。
                        out.add(new CatalogEntryView(ShopScope.DAILY_BUYBACK, offer.entryId, offer.stack,
                                offer.price, offer.amount, offer.amount <= 0));
                    }
                }
            }
            return out;
        }

        @Override
        public Optional<CatalogEntryView> find(ShopScope scope, String entryId) {
            if (scope == null || entryId == null || entryId.isBlank()) {
                return Optional.empty();
            }
            for (CatalogEntryView view : entries(scope)) {
                if (entryId.equals(view.entryId())) {
                    return Optional.of(view);
                }
            }
            return Optional.empty();
        }

        @Override
        public void invalidatePlayerView(UUID playerId) {
            ShopManager.invalidateMallViews(playerId);
        }

        @Override
        public void invalidateAllViews() {
            ShopManager.invalidateAllMallViews();
        }
    }

    /** 兜底：reason 为空时给一个通用说明（流水/邮件的可读性）。 */
    private static String safeReason(String reason) {
        return reason == null || reason.isBlank() ? "系统奖励" : reason.trim();
    }

    /** 统一日志入口（内部排错用）。 */
    public static void logError(String message, Throwable error) {
        LOG.error(message, error);
    }
}
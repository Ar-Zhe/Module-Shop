package cn.autoforged.module_shop.client.screen.shop;

import cn.autoforged.module_shop.client.ClientShopData;
import cn.autoforged.module_shop.client.ModNames;
import cn.autoforged.module_shop.client.screen.IOStyle;
import cn.autoforged.module_shop.client.ui.AtomUi;
import cn.autoforged.module_shop.client.ui.render.Draw;
import cn.autoforged.module_shop.client.ui.render.Text;
import com.atom.lib.design.atomchat.SkiaDraw;
import io.github.humbleui.skija.Canvas;
import java.util.Locale;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** 各页面共用的小工具：卡片、物品槽、空状态、底部渐隐、物品纯名称、剩余时间文字。 */
public final class PageKit {
    private PageKit() {
    }

    /** 普通卡片：卡片底色 + 暗边框。 */
    public static void card(Canvas canvas, float x, float y, float w, float h) {
        Draw.fill(canvas, x, y, w, h, 3.0F, IOStyle.CARD);
        Draw.stroke(canvas, x, y, w, h, 3.0F, 1.0F, IOStyle.BORDER_DIM);
    }

    /** 可交互卡片：悬停时底色与边框变亮（hover 为 0..1 的动画值）。 */
    public static void hoverCard(Canvas canvas, float x, float y, float w, float h, float hover) {
        Draw.fill(canvas, x, y, w, h, 3.0F, Draw.lerp(IOStyle.CARD, IOStyle.ROW_HOVER, hover));
        Draw.stroke(canvas, x, y, w, h, 3.0F, 1.0F, Draw.lerp(IOStyle.BORDER_DIM, IOStyle.BORDER_HOVER, hover));
    }

    /** 18×18 物品槽，并把物品登记到物品层（物品画在槽内 1px 处）。 */
    public static void slot(Canvas canvas, ShopHost host, ItemStack stack, float x, float y) {
        Draw.fill(canvas, x, y, 18.0F, 18.0F, 2.0F, IOStyle.SLOT_INNER);
        Draw.stroke(canvas, x, y, 18.0F, 18.0F, 2.0F, 1.0F, IOStyle.SLOT_BORDER);
        if (stack != null && !stack.isEmpty()) {
            host.items().add(stack, x + 1.0F, y + 1.0F);
        }
    }

    /** 空状态 / 说明文字：居中、次要色。 */
    public static void emptyText(Canvas canvas, String text, float x, float centerY, float w) {
        Text.drawLine(canvas, text, AtomUi.REGULAR, Text.BODY, IOStyle.TEXT_2, x, centerY, w, Text.Align.CENTER);
    }

    /** 列表底部的“下面还有”渐隐（bg 为列表所在区域的底色）。 */
    public static void fadeBottom(Canvas canvas, float x, float bottom, float w, int bg) {
        SkiaDraw.drawVerticalGradient(canvas, x, bottom - 10.0F, w, 10.0F, 0.0F, Draw.alpha(bg, 0.0F), bg);
    }

    /** 物品名（只要名字本身）：去掉 § 格式符与私用区字符（资源包常把它们映射成图标）。 */
    public static String plainName(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        String raw = stack.getHoverName().getString();
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '§') {
                i++;
                continue;
            }
            if ((c >= '' && c <= '') || Character.isISOControl(c)) {
                continue;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    /** 倒计时文字：h:mm:ss 或 m:ss。 */
    public static String duration(long millis) {
        long total = Math.max(0L, millis) / 1000L;
        long h = total / 3600L;
        long m = (total % 3600L) / 60L;
        long s = total % 60L;
        return h > 0L ? String.format("%d:%02d:%02d", h, m, s) : String.format("%d:%02d", m, s);
    }

    /**
     * 限时上架的剩余时间文字（摊位 / 求购共用；与旧界面同一算法）。
     * 游戏时间用客户端同步的世界时间，现实时间用本机时钟；只是显示，真正的下架判定在服务端。
     *
     * @return 永久上架或缺少时间戳时返回 null
     */
    public static String remainText(String mode, int amount, long createdGame, long createdReal) {
        if ("permanent".equals(mode) || amount <= 0) {
            return null;
        }
        boolean game = "game".equals(mode);
        long limit;
        long age;
        if (game) {
            if (createdGame <= 0L) {
                return null;
            }
            var level = Minecraft.getInstance().level;
            long now = level != null ? level.getGameTime() : createdGame;
            limit = amount * 24_000L;
            age = now - createdGame;
        } else {
            if (createdReal <= 0L) {
                return null;
            }
            limit = amount * 3_600_000L;
            age = System.currentTimeMillis() - createdReal;
        }
        long left = Math.max(0L, limit - age);
        if (left <= 0L) {
            return Component.translatable("gui.module_shop.stall.remain_soon").getString();
        }
        if (game) {
            return left >= 24_000L
                    ? Component.translatable("gui.module_shop.stall.remain_days", left / 24_000L).getString()
                    : Component.translatable("gui.module_shop.stall.remain_hours", Math.max(1L, left / 1_000L))
                            .getString();
        }
        return left >= 3_600_000L
                ? Component.translatable("gui.module_shop.stall.remain_hours", left / 3_600_000L).getString()
                : Component.translatable("gui.module_shop.stall.remain_minutes", Math.max(1L, left / 60_000L))
                        .getString();
    }

    /** 金额文字（带当前货币名）。 */
    public static String money(long amount) {
        return ClientShopData.money(amount);
    }

    // ------------------------------------------------------------------ 访问锁定

    /** 锁定标记文字（表格「操作」列与卡片按钮共用）。 */
    public static String lockedLabel() {
        return Component.translatable("gui.module_shop.v2.locked").getString();
    }

    /** 服务端下发的锁定原因（Component JSON）；解析失败时退回通用提示。 */
    public static Component lockReason(String json) {
        if (json == null || json.isBlank()) {
            return Component.translatable("msg.module_shop.access_locked");
        }
        var level = Minecraft.getInstance().level;
        return cn.autoforged.module_shop.shop.AccessFilters.parseLockReason(json,
                level == null ? null : level.registryAccess());
    }

    /** 鼠标停在锁定行/卡片上时显示原因提示（只显示，不改变任何交互状态）。 */
    public static void lockTooltip(ShopHost host, boolean hovering, String json) {
        if (hovering) {
            host.textTooltip(lockReason(json));
        }
    }
    // ------------------------------------------------------------------ 自适应排版

    /**
     * 把 {@code total} 宽度分给一组并排控件，保证总宽不超过 {@code total}（内容区放不下时不再越界）。
     *
     * <p>规则：每项先按自己的「理想宽度」申请；
     * <ul>
     *     <li>够用 → 各取所需，不主动撑大；剩余空间由调用方分给输入框等弹性控件；</li>
     *     <li>不够 → 先压到「最小可读宽度」，还不够就按最小宽度等比缩，绝不会出现负宽度或叠在一起。</li>
     * </ul>
     * 最小宽度取 {@code min(理想宽度, floor)}，所以文字短的按钮不会被无谓撑大。
     *
     * @param total   可用总宽（已扣掉间隙）
     * @param ideal   每项理想宽度（≤0 表示该项不该占位，结果也是 0）
     * @param floors  每项的最小可读宽度（与 ideal 等长；缺省按 0 处理）
     */
    public static float[] distribute(float total, float[] ideal, float[] floors) {
        int n = ideal.length;
        float[] out = new float[n];
        float usable = Math.max(0.0F, total);
        float idealSum = 0.0F;
        float minSum = 0.0F;
        float[] mins = new float[n];
        for (int i = 0; i < n; i++) {
            float want = Math.max(0.0F, ideal[i]);
            float floor = floors != null && i < floors.length ? Math.max(0.0F, floors[i]) : 0.0F;
            mins[i] = Math.min(want, floor);
            idealSum += want;
            minSum += mins[i];
        }
        if (idealSum <= 0.0F) {
            return out;
        }
        if (usable >= idealSum) {
            // 够用：保持理想宽度；弹性控件由调用方显式吃掉余量，避免普通按钮被拉得过大
            for (int i = 0; i < n; i++) {
                out[i] = Math.max(0.0F, ideal[i]);
            }
            return out;
        }
        if (usable >= minSum) {
            // 压到最小宽度仍然放得下：在「最小」和「理想」之间插值
            float t = minSum <= 0.0F ? 0.0F : (usable - minSum) / Math.max(1.0E-6F, idealSum - minSum);
            for (int i = 0; i < n; i++) {
                float want = Math.max(0.0F, ideal[i]);
                out[i] = mins[i] + (want - mins[i]) * t;
            }
            return out;
        }
        // 连最小宽度都放不下：按最小宽度等比缩，宁可小也不越界
        float k = minSum <= 0.0F ? 0.0F : usable / minSum;
        for (int i = 0; i < n; i++) {
            out[i] = mins[i] * k;
        }
        return out;
    }

    /** {@link #distribute} 的无最小宽度版本。 */
    public static float[] distribute(float total, float[] ideal) {
        return distribute(total, ideal, null);
    }

    // ------------------------------------------------------------------ 搜索匹配

    /**
     * 多词空白分词 AND 匹配任意文本字段（大小写不敏感）。空查询返回 {@code true}。
     */
    public static boolean matchesQuery(@Nullable String query, @Nullable String... fields) {
        if (query == null || query.isBlank()) {
            return true;
        }
        if (fields == null || fields.length == 0) {
            return false;
        }
        String[] lowerFields = new String[fields.length];
        int count = 0;
        for (String f : fields) {
            if (f != null && !f.isEmpty()) {
                lowerFields[count++] = f.toLowerCase(Locale.ROOT);
            }
        }
        if (count == 0) {
            return false;
        }
        for (String word : query.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (word.isEmpty()) {
                continue;
            }
            boolean hit = false;
            for (int i = 0; i < count; i++) {
                if (lowerFields[i].contains(word)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                return false;
            }
        }
        return true;
    }

    /**
     * 物品全维度检索：多词空白分词 AND 匹配去格式码译名、完整注册名 {@code modid:path}、
     * 下划线转空格路径以及模组显示名/原名/命名空间（{@link ModNames#matchesQuery}）。
     */
    public static boolean matchesItemQuery(@Nullable ItemStack stack, @Nullable String query) {
        if (query == null || query.isBlank()) {
            return true;
        }
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String name = plainName(stack).toLowerCase(Locale.ROOT);
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        String fullId = id == null ? "" : id.toString().toLowerCase(Locale.ROOT);
        String pathWords = id == null ? "" : id.getPath().replace('_', ' ').toLowerCase(Locale.ROOT);
        String ns = id == null ? "" : id.getNamespace();
        for (String word : query.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (word.isEmpty()) {
                continue;
            }
            boolean hit = (!name.isEmpty() && name.contains(word))
                    || (!fullId.isEmpty() && fullId.contains(word))
                    || (!pathWords.isEmpty() && pathWords.contains(word))
                    || (!ns.isEmpty() && ModNames.matchesQuery(ns, word));
            if (!hit) {
                return false;
            }
        }
        return true;
    }
}

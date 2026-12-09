package cn.autoforged.module_shop.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.autoforged.module_shop.config.ShopTemplate;
import cn.autoforged.module_shop.config.ShopTemplateStore;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 稳定商品 ID 的兼容性（需求 2.8 / 2.9）：旧存档、旧模板都能读，新字段只在需要时写出。
 *
 * <p>注意：本测试刻意不构造 {@code ItemStack} / {@code ConfiguredOffer}。纯 JUnit 环境下
 * {@code Bootstrap.bootStrap()} 会因 NeoForge 的 {@code LoadingModList} 未初始化而失败
 * （{@code FeatureFlagLoader.loadModdedFlags} 抛 NPE），因此这里只验证不依赖注册表的部分：
 * ID 生成、模板 JSON 往返，以及存档入口的结构性约束。真实存档往返由游戏内测试覆盖。
 */
class LegacyEntryIdCompatTest {
    @Test
    void entryIdsArePrefixedUniqueAndBlankIsRecognized() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String id = EntryIds.newId();
            assertTrue(id.startsWith("e-"), "ID 必须以 e- 开头：" + id);
            assertEquals(34, id.length(), "e- + 32 位十六进制：" + id);
            assertTrue(id.substring(2).matches("[0-9a-f]{32}"), "必须是去掉连字符的小写 UUID：" + id);
            assertTrue(seen.add(id), "ID 不能重复：" + id);
        }
        assertTrue(EntryIds.isBlank(null));
        assertTrue(EntryIds.isBlank(""));
        assertTrue(EntryIds.isBlank("   "));
        assertFalse(EntryIds.isBlank("e-keepme"));
    }

    @Test
    void savedDataExposesEnsureEntryIdsForAllThreePools() throws Exception {
        // 旧存档载入后必须能补齐 ID；补齐入口挂在存档类上，且三个池都有 entryId 字段。
        Method ensure = ShopSavedData.class.getMethod("ensureEntryIds");
        assertNotNull(ensure);
        assertEquals(void.class, ensure.getReturnType());

        for (Class<?> type : new Class<?>[] {ConfiguredOffer.class, MallItem.class}) {
            Field field = type.getField("entryId");
            assertEquals(String.class, field.getType(), type.getSimpleName() + ".entryId 必须是 String");
        }
    }

    @Test
    void templateRoundTripKeepsEntryId() throws Exception {
        ShopTemplate tpl = new ShopTemplate();
        ShopTemplate.MallEntry mall = new ShopTemplate.MallEntry();
        mall.item = "minecraft:diamond";
        mall.count = 1;
        mall.price = 100L;
        mall.entryId = "e-mall0001";
        tpl.mallItems.add(mall);

        ShopTemplate.Offer offer = new ShopTemplate.Offer();
        offer.item = "minecraft:stone";
        offer.count = 1;
        offer.price = 10L;
        offer.entryId = "e-shop0002";
        tpl.shopOffers.add(offer);

        byte[] bytes = ShopTemplateStore.writeToBytes(tpl, ShopTemplateStore.TemplateFormat.JSON,
                EnumSet.allOf(ShopTemplate.ExportSection.class));
        String json = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(json.contains("e-mall0001"), "购物城条目应写出 entry_id");
        assertTrue(json.contains("e-shop0002"), "每日商店条目应写出 entry_id");
        assertEquals(3, ShopTemplate.FORMAT_VERSION, "新增可选字段不应提升 format_version");

        ShopTemplate back = ShopTemplateStore.readBytesDetailed(bytes, "t.json").template();
        assertEquals("e-mall0001", back.mallItems.get(0).entryId);
        assertEquals("e-shop0002", back.shopOffers.get(0).entryId);
    }

    @Test
    void legacyTemplateWithoutEntryIdLoadsAsEmpty() throws Exception {
        ShopTemplate tpl = new ShopTemplate();
        ShopTemplate.MallEntry mall = new ShopTemplate.MallEntry();
        mall.item = "minecraft:diamond";
        mall.count = 1;
        mall.entryId = "e-mall0001";
        tpl.mallItems.add(mall);

        byte[] bytes = ShopTemplateStore.writeToBytes(tpl, ShopTemplateStore.TemplateFormat.JSON,
                EnumSet.allOf(ShopTemplate.ExportSection.class));
        String legacy = new String(bytes, StandardCharsets.UTF_8)
                .replaceAll(",\\s*\"entry_id\"\\s*:\\s*\"[^\"]*\"", "");
        assertFalse(legacy.contains("entry_id"), "构造出的旧模板不应含 entry_id");

        ShopTemplate back = ShopTemplateStore.readBytesDetailed(legacy.getBytes(StandardCharsets.UTF_8), "t.json").template();
        assertEquals(1, back.mallItems.size());
        assertEquals("", back.mallItems.get(0).entryId, "旧模板没有 entry_id 时应读成空串");
    }
}

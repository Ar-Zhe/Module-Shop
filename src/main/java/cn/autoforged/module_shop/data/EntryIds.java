package cn.autoforged.module_shop.data;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 商品稳定 ID（需求 2.1）的生成与判空工具。
 *
 * <p>购物城、每日商店池、每日收购池的条目以前只靠列表下标寻址，删掉或插入一件商品后下标就会错位。
 * 稳定 ID 随存档与模板保存，跨重启与配置变更保持不变，附属可以用它引用商品。
 * 内部工具，不属于公共 API。
 */
public final class EntryIds {
    private static final String PREFIX = "e-";

    private EntryIds() {
    }

    /** 生成一个新 ID：{@code "e-"} + 去掉连字符的随机 UUID（32 位小写十六进制）。 */
    public static String newId() {
        return PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    /** {@code null}、空串或只含空白字符时返回 {@code true}，表示条目还没有 ID。 */
    public static boolean isBlank(@Nullable String id) {
        return id == null || id.isBlank();
    }

    /**
     * 找出需要重新分配的下标：空白 ID，或与**前面**某条重复的 ID（第一次出现者保留）。
     *
     * <p>纯字符串逻辑，便于在不启动游戏注册表的情况下单测；调用方负责按下标写回新 ID，
     * 并在写回后再次调用本方法，直到没有冲突（新 ID 理论上可能与后面的条目撞车）。</p>
     */
    public static int[] collisionIndexes(List<String> ids) {
        Set<String> seen = new HashSet<>();
        List<Integer> bad = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            if (isBlank(id) || !seen.add(id)) {
                bad.add(i);
            }
        }
        int[] out = new int[bad.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = bad.get(i);
        }
        return out;
    }
}

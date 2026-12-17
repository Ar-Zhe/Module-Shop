package cn.autoforged.module_shop.client.ui.render;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.slf4j.Logger;

/**
 * 与 ImmediatelyFast（以及其它重写全局 {@code MultiBufferSource} / {@code VertexBuffer} 上传路径的渲染模组）
 * 的零依赖运行时兼容层（兼容 MC 1.20.1 与 1.21.1）。
 *
 * <p>解决两类已知冲突：
 * <ol>
 *     <li><b>共享即时 VBO 的 {@code glBufferSubData} 覆写竞态</b>：ImmediatelyFast 默认开启
 *     {@code fast_buffer_upload}，把 {@code VertexBuffer} 上传由 {@code glBufferData}（驱动自动 VBO orphaning）
 *     改为原地 {@code glBufferSubData}。在 Skija 提交后再连续画几十个 3D 物品与玩家模型时，
 *     部分显卡/驱动会出现物品与人物随机闪烁。本类仅在物品、容器和提示框绘制期间临时关闭
 *     {@code runtimeConfig.fast_buffer_upload}，结束后在 {@code finally} 中立即恢复，不影响游戏其余帧性能；
 *     同时 {@code MixinVertexBuffer} 在关闭分支仍会同步维护缓冲尺寸，无越界风险。</li>
 *     <li><b>未提交合批缓冲泄漏</b>：在进入 Skija 前与离开物品/人物层后，额外提交可能活跃的
 *     ImmediatelyFast HUD 批处理缓冲与全局 {@code renderBuffers().bufferSource()}，防止跨层错乱或延迟提交。</li>
 * </ol>
 *
 * <p>可通过 JVM 参数 {@code -Dmodule_shop.compat.immediatelyfast=false} 关闭此兼容层用于对照排查。
 */
final class ImmediatelyFastCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("module_shop.compat.immediatelyfast", "true"));

    private static boolean initialized;
    private static Field runtimeConfigField;
    private static Field fastBufferUploadField;
    private static Method isHudBatchingMethod;
    private static Method forceDrawHudMethod;

    private ImmediatelyFastCompat() {
    }

    private static void ensureInit() {
        if (initialized) {
            return;
        }
        initialized = true;
        if (!ENABLED) {
            return;
        }
        try {
            Class<?> ifClass = Class.forName("net.raphimc.immediatelyfast.ImmediatelyFast");
            Field rcField = ifClass.getField("runtimeConfig");
            Field fbuField = rcField.getType().getField("fast_buffer_upload");
            rcField.trySetAccessible();
            fbuField.trySetAccessible();
            runtimeConfigField = rcField;
            fastBufferUploadField = fbuField;
            LOGGER.info("[module_shop] 已检测到 ImmediatelyFast，启用 Skija 叠层渲染兼容保护");
        } catch (Throwable ignored) {
            runtimeConfigField = null;
            fastBufferUploadField = null;
        }
        try {
            Class<?> buffersClass = Class.forName("net.raphimc.immediatelyfast.feature.batching.BatchingBuffers");
            Method isBatching = buffersClass.getMethod("isHudBatching");
            Method forceDraw = null;
            try {
                // 1.21.x：tryForceDrawHudBuffers()
                forceDraw = buffersClass.getMethod("tryForceDrawHudBuffers");
            } catch (NoSuchMethodException ignored) {
                // 1.20.x：forceDrawBuffers()
                try {
                    forceDraw = buffersClass.getMethod("forceDrawBuffers");
                } catch (NoSuchMethodException ignored2) {
                    forceDraw = null;
                }
            }
            if (forceDraw != null) {
                isHudBatchingMethod = isBatching;
                forceDrawHudMethod = forceDraw;
            }
        } catch (Throwable ignored) {
            isHudBatchingMethod = null;
            forceDrawHudMethod = null;
        }
    }

    /** 进入 Skija 帧前把当前 GuiGraphics、全局 BufferSource 以及可能活跃的 ImmediatelyFast 合批缓冲全部刷出。 */
    static void flushBeforeSkija(GuiGraphics graphics) {
        if (graphics != null) {
            graphics.flush();
        }
        flushActiveHudBatch();
        flushSharedBufferSource();
    }

    /** 离开原版物品/人物叠层后冲刷全部缓冲，防止绘制残留在全局批处理缓冲里到帧尾才晚画。 */
    static void flushAfterVanillaOverlay(GuiGraphics graphics) {
        if (graphics != null) {
            graphics.flush();
        }
        flushActiveHudBatch();
        flushSharedBufferSource();
    }

    /** 仅在 {@code action} 执行期间临时关闭 ImmediatelyFast 的 {@code fast_buffer_upload}，退出必恢复。 */
    static void runWithoutFastBufferUpload(Runnable action) {
        if (action == null) {
            return;
        }
        ensureInit();
        Field rcField = runtimeConfigField;
        Field fbuField = fastBufferUploadField;
        if (rcField == null || fbuField == null) {
            action.run();
            return;
        }
        Object runtimeConfig;
        try {
            runtimeConfig = rcField.get(null);
        } catch (Throwable ignored) {
            action.run();
            return;
        }
        runWithFlagDisabled(runtimeConfig, fbuField, action);
    }

    /** 包内单测可见：验证异常与正常退出下均严格恢复原值。 */
    static void runWithFlagDisabled(Object target, Field boolField, Runnable action) {
        if (target == null || boolField == null) {
            action.run();
            return;
        }
        boolean previous;
        try {
            previous = boolField.getBoolean(target);
        } catch (Throwable ignored) {
            action.run();
            return;
        }
        if (!previous) {
            action.run();
            return;
        }
        try {
            boolField.setBoolean(target, false);
        } catch (Throwable ignored) {
            action.run();
            return;
        }
        try {
            action.run();
        } finally {
            try {
                boolField.setBoolean(target, true);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void flushActiveHudBatch() {
        ensureInit();
        Method check = isHudBatchingMethod;
        Method flush = forceDrawHudMethod;
        if (check == null || flush == null) {
            return;
        }
        try {
            if (Boolean.TRUE.equals(check.invoke(null))) {
                flush.invoke(null);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void flushSharedBufferSource() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.renderBuffers() != null) {
                mc.renderBuffers().bufferSource().endBatch();
            }
        } catch (Throwable ignored) {
        }
    }
}

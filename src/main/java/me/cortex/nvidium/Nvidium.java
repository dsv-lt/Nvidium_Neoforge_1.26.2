package me.cortex.nvidium;

import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import me.cortex.nvidium.config.NvidiumConfig;
import me.cortex.nvidium.mixin.minecraft.GpuDeviceAccessor;
import net.minecraft.util.Util;
import net.neoforged.fml.loading.FMLLoader;
import org.lwjgl.opengl.GL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Nvidium {
    public static final String MOD_VERSION;
    public static final Logger LOGGER = LoggerFactory.getLogger("Nvidium");
    public static boolean IS_COMPATIBLE = false;
    public static boolean IS_ENABLED = false;
    public static boolean IS_DEBUG = System.getProperty("nvidium.isDebug", "false").equals("TRUE");
    public static boolean SUPPORTS_PERSISTENT_SPARSE_ADDRESSABLE_BUFFER = true;
    public static boolean FORCE_DISABLE = false;

    public static NvidiumConfig config = NvidiumConfig.loadOrCreate();
    static boolean warnedNonGlDevice = false;

    static {
        MOD_VERSION = resolveModVersion();
    }

    private static String resolveModVersion() {
        try {
            var loader = FMLLoader.getCurrent();
            if (loader == null || loader.getLoadingModList() == null) {
                return "unknown";
            }
            var modFile = loader.getLoadingModList().getModFileById("nvidium");
            if (modFile == null) {
                return "unknown";
            }
            var modInfo = modFile.getMods().stream()
                    .filter(m -> m.getModId().equals("nvidium"))
                    .findFirst()
                    .orElse(null);
            if (modInfo == null) {
                return "unknown";
            }
            var version = modInfo.getVersion().toString();
            var commit = String.valueOf(modInfo.getModProperties().getOrDefault("commit", "unknown"));
            return version + "-" + commit;
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public static boolean shouldEnable(boolean forceDisable, boolean isCompatible, boolean glBackendActive, boolean irisAllows) {
        return (!forceDisable) && isCompatible && glBackendActive && irisAllows;
    }

    public static boolean isGlDevice(Object device) {
        try {
            if (device instanceof GpuDeviceAccessor accessor
                    && accessor.nvidium$getGpuDeviceBackend() instanceof GlDevice) {
                return true;
            }
        } catch (Throwable t) {
            if (IS_COMPATIBLE && !warnedNonGlDevice) {
                warnedNonGlDevice = true;
                LOGGER.warn("Failed to inspect active Blaze3D GpuDevice ({}). Nvidium disabled.",
                        device != null ? device.getClass().getName() : "null", t);
            }
            return false;
        }
        if (IS_COMPATIBLE && !warnedNonGlDevice) {
            warnedNonGlDevice = true;
            LOGGER.warn(
                    "Active Blaze3D GpuDevice is not an unwrapped GlDevice ({}). Nvidium disabled (check Graphics API = OpenGL and disable NeoForge enableB3DValidationLayer).",
                    device != null ? device.getClass().getName() : "null"
            );
        }
        return false;
    }

    public static boolean isGlBackendActive() {
        try {
            return isGlDevice(RenderSystem.getDevice());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void checkSystemIsCapable() {
        var cap = GL.getCapabilities();
        boolean supported = cap.GL_NV_mesh_shader &&
                cap.GL_NV_uniform_buffer_unified_memory &&
                cap.GL_NV_vertex_buffer_unified_memory &&
                cap.GL_NV_representative_fragment_test &&
                cap.GL_ARB_sparse_buffer &&
                cap.GL_NV_bindless_multi_draw_indirect;
        IS_COMPATIBLE = supported;
        if (IS_COMPATIBLE) {
            LOGGER.info("All capabilities met");
        } else {
            LOGGER.warn("Not all requirements met, disabling nvidium");
        }
        if (IS_COMPATIBLE && Util.getPlatform() == Util.OS.LINUX) {
            LOGGER.warn("Linux currently uses fallback terrain buffer due to driver inconsistencies, expect increase vram usage");
            SUPPORTS_PERSISTENT_SPARSE_ADDRESSABLE_BUFFER = false;
        }

        if (IS_COMPATIBLE) {
            LOGGER.info("Enabling Nvidium");
        }
        IS_ENABLED = IS_COMPATIBLE;
    }
}

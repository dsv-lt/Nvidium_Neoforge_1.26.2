package me.cortex.nvidium;

import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.systems.GpuDeviceBackend;
import me.cortex.nvidium.config.NvidiumConfig;
import me.cortex.nvidium.config.StatisticsLoggingLevel;
import me.cortex.nvidium.config.TranslucencySortingLevel;
import me.cortex.nvidium.mixin.minecraft.GpuDeviceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeGuardsAndConfigTest {

    @AfterEach
    void resetNvidiumState() {
        Nvidium.IS_COMPATIBLE = false;
        Nvidium.IS_ENABLED = false;
        Nvidium.FORCE_DISABLE = false;
        Nvidium.warnedNonGlDevice = false;
        System.clearProperty("nvidium.configDir");
    }

    @Test
    void shouldEnableTruthTableCoversAllSixteenCombinations() {
        for (int mask = 0; mask < 16; mask++) {
            boolean forceDisable = (mask & 1) != 0;
            boolean isCompatible = (mask & 2) != 0;
            boolean glActive = (mask & 4) != 0;
            boolean irisAllows = (mask & 8) != 0;
            boolean expected = !forceDisable && isCompatible && glActive && irisAllows;
            assertEquals(expected, Nvidium.shouldEnable(forceDisable, isCompatible, glActive, irisAllows),
                    "Unexpected shouldEnable for mask=" + mask);
        }
    }

    @Test
    void nvidiumConfigRoundTripDefaultsAndEdgeCases(@TempDir Path tempDir) throws IOException {
        Path cfgFile = tempDir.resolve("nested/nvidium-config.json");

        // Missing file -> defaults
        NvidiumConfig defaults = NvidiumConfig.loadOrCreate(cfgFile);
        assertTrue(defaults.enable_temporal_coherence);
        assertEquals(2048, defaults.max_geometry_memory);
        assertTrue(defaults.automatic_memory);
        assertEquals(32, defaults.region_keep_distance);
        assertTrue(defaults.render_fog);
        assertFalse(defaults.use_sodium_vertex_format);
        assertTrue(defaults.cull_degenerate_triangles);
        assertTrue(defaults.use_nv_fragment_shader_barycentric);
        assertEquals(TranslucencySortingLevel.SODIUM, defaults.translucency_sorting_level);
        assertEquals(StatisticsLoggingLevel.NONE, defaults.statistics_level);

        // Save creates missing parent directories and round-trips values
        defaults.enable_temporal_coherence = false;
        defaults.max_geometry_memory = 4096;
        defaults.region_keep_distance = 64;
        defaults.use_sodium_vertex_format = true;
        defaults.translucency_sorting_level = TranslucencySortingLevel.QUADS;
        defaults.statistics_level = StatisticsLoggingLevel.CULL;
        defaults.save(cfgFile);
        assertTrue(Files.exists(cfgFile));

        NvidiumConfig reloaded = NvidiumConfig.loadOrCreate(cfgFile);
        assertFalse(reloaded.enable_temporal_coherence);
        assertEquals(4096, reloaded.max_geometry_memory);
        assertEquals(64, reloaded.region_keep_distance);
        assertTrue(reloaded.use_sodium_vertex_format);
        assertEquals(TranslucencySortingLevel.QUADS, reloaded.translucency_sorting_level);
        assertEquals(StatisticsLoggingLevel.CULL, reloaded.statistics_level);

        // System property override path resolution
        System.setProperty("nvidium.configDir", tempDir.resolve("prop-cfg").toString());
        reloaded.save();
        assertEquals(4096, NvidiumConfig.loadOrCreate().max_geometry_memory);

        // Blank override falls back cleanly without throwing
        System.setProperty("nvidium.configDir", "   ");
        assertNotNull(NvidiumConfig.loadOrCreate());

        // Partial JSON preserves remaining default fields
        Path partial = tempDir.resolve("partial.json");
        Files.writeString(partial, "{\"max_geometry_memory\": 8192}");
        NvidiumConfig fromPartial = NvidiumConfig.loadOrCreate(partial);
        assertEquals(8192, fromPartial.max_geometry_memory);
        assertEquals(32, fromPartial.region_keep_distance);
        assertTrue(fromPartial.enable_temporal_coherence);
        assertEquals(TranslucencySortingLevel.SODIUM, fromPartial.translucency_sorting_level);

        // Wrong-typed JSON field falls back gracefully to defaults
        Path wrongType = tempDir.resolve("wrong-type.json");
        Files.writeString(wrongType, "{\"max_geometry_memory\": \"not-an-int\"}");
        NvidiumConfig fromWrongType = NvidiumConfig.loadOrCreate(wrongType);
        assertEquals(2048, fromWrongType.max_geometry_memory);

        // Corrupt JSON falls back gracefully to defaults
        Path corrupt = tempDir.resolve("corrupt.json");
        Files.writeString(corrupt, "{not valid json!!!");
        NvidiumConfig fromCorrupt = NvidiumConfig.loadOrCreate(corrupt);
        assertEquals(2048, fromCorrupt.max_geometry_memory);
        assertEquals(TranslucencySortingLevel.SODIUM, fromCorrupt.translucency_sorting_level);

        // Empty file falls back gracefully to defaults (fromJson returns null)
        Path empty = tempDir.resolve("empty.json");
        Files.writeString(empty, "");
        assertEquals(2048, NvidiumConfig.loadOrCreate(empty).max_geometry_memory);
    }

    @Test
    void irisCheckWorksSafelyWhenIrisClassesAreAbsent() throws Exception {
        Path jarPath = JarArtifactIntegrityTest.builtJarPath();
        ClassLoader parent = getClass().getClassLoader();
        ClassLoader blockingParent = new ClassLoader(parent) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("net.irisshaders.")) {
                    throw new ClassNotFoundException("Blocked Iris class for test: " + name);
                }
                return super.loadClass(name, resolve);
            }
        };

        try (URLClassLoader isolated = new URLClassLoader(new URL[]{jarPath.toUri().toURL()}, blockingParent) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if ("me.cortex.nvidium.sodiumCompat.IrisCheck".equals(name)) {
                    Class<?> found = findLoadedClass(name);
                    if (found == null) {
                        found = findClass(name);
                    }
                    if (resolve) {
                        resolveClass(found);
                    }
                    return found;
                }
                return super.loadClass(name, resolve);
            }
        }) {
            Class<?> irisCheck = Class.forName("me.cortex.nvidium.sodiumCompat.IrisCheck", true, isolated);
            Field loadedField = irisCheck.getField("IRIS_LOADED");
            assertFalse(loadedField.getBoolean(null), "IRIS_LOADED must be false outside FML when Iris is absent");

            Method shouldDisable = irisCheck.getMethod("checkIrisShouldDisable");
            assertTrue((boolean) shouldDisable.invoke(null),
                    "checkIrisShouldDisable() must return true (do not disable Nvidium) without loading IrisApi");
        }
    }

    @Test
    void isGlDeviceGuardsOpenGlVulkanValidationThrowingAccessorAndWarningState() throws Exception {
        GpuDeviceBackend fakeVulkanBackend = (GpuDeviceBackend) Proxy.newProxyInstance(
                GpuDeviceBackend.class.getClassLoader(),
                new Class<?>[]{GpuDeviceBackend.class},
                (proxy, method, args) -> null
        );
        GpuDeviceAccessor vkWrapper = () -> fakeVulkanBackend;

        // When IS_COMPATIBLE is false, warning flag must stay false
        Nvidium.IS_COMPATIBLE = false;
        Nvidium.warnedNonGlDevice = false;
        assertFalse(Nvidium.isGlDevice(vkWrapper));
        assertFalse(Nvidium.warnedNonGlDevice, "Should not warn when GPU is already incompatible");

        // When IS_COMPATIBLE is true, valid unwrapped GlDevice returns true with no warning
        GlDevice fakeGlDevice = allocateWithoutConstructor(GlDevice.class);
        GpuDeviceAccessor glWrapper = () -> fakeGlDevice;
        Nvidium.IS_COMPATIBLE = true;
        assertTrue(Nvidium.isGlDevice(glWrapper), "Unwrapped GlDevice backend must be accepted");
        assertFalse(Nvidium.warnedNonGlDevice, "No warning expected for valid GlDevice");

        // Repeated calls with non-GL backend return false and keep warning flag set once
        assertFalse(Nvidium.isGlDevice(vkWrapper), "Vulkan/non-GlDevice backend must be rejected");
        assertTrue(Nvidium.warnedNonGlDevice, "Warning flag should be set after rejecting non-GlDevice when compatible");
        assertFalse(Nvidium.isGlDevice(vkWrapper), "Second non-GL check must still return false");
        assertTrue(Nvidium.warnedNonGlDevice);

        // Throwing accessor must fail closed without propagating exception
        Nvidium.warnedNonGlDevice = false;
        GpuDeviceAccessor throwingAccessor = () -> {
            throw new RuntimeException("Simulated Blaze3D backend access error");
        };
        assertFalse(Nvidium.isGlDevice(throwingAccessor));
        assertTrue(Nvidium.warnedNonGlDevice);

        // Wrapper not implementing GpuDeviceAccessor (simulating ValidationGpuDevice) -> false, no ClassCastException
        assertFalse(Nvidium.isGlDevice(new Object()));

        // Null device -> false, no NullPointerException
        assertFalse(Nvidium.isGlDevice(null));

        // RenderSystem.getDevice() uninitialized outside MC client -> false, no exception
        assertFalse(Nvidium.isGlBackendActive());
        assertNotNull(Nvidium.MOD_VERSION);
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocateWithoutConstructor(Class<T> type) throws Exception {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Unsafe unsafe = (Unsafe) theUnsafe.get(null);
        return (T) unsafe.allocateInstance(type);
    }
}

package me.cortex.nvidium;

import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import me.cortex.nvidium.config.StatisticsLoggingLevel;
import me.cortex.nvidium.config.TranslucencySortingLevel;
import me.cortex.nvidium.sodiumCompat.NvidiumCompactChunkVertex;
import net.minecraft.client.renderer.ShaderDefines;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShaderPackAndPreprocessorTest {

    @Test
    void allReferencedShadersExistPreprocessCleanlyAndKeepVersionOnLineOne() throws IOException {
        try (JarFile jar = new JarFile(JarArtifactIntegrityTest.builtJarPath().toFile())) {
            Set<String> shaderPaths = extractReferencedShaderPaths(jar);
            assertEquals(15, shaderPaths.size(),
                    "Expected exactly 15 unique referenced shader entrypoints, found: " + shaderPaths);

            for (String relPath : shaderPaths) {
                assertNotNull(jar.getJarEntry("assets/nvidium/shaders/" + relPath),
                        "Referenced shader missing from JAR: assets/nvidium/shaders/" + relPath);
            }

            List<ShaderDefines> permutations = List.of(
                    buildDefines(false, TranslucencySortingLevel.NONE, StatisticsLoggingLevel.NONE, false, false, false, false, false),
                    buildDefines(true, TranslucencySortingLevel.SECTIONS, StatisticsLoggingLevel.FRUSTUM, true, true, true, true, true),
                    buildDefines(false, TranslucencySortingLevel.QUADS, StatisticsLoggingLevel.QUADS, true, false, true, false, true),
                    buildDefines(true, TranslucencySortingLevel.SODIUM, StatisticsLoggingLevel.CULL, true, true, true, true, false)
            );

            Set<String> reachableNvidiumShaders = new TreeSet<>(shaderPaths);
            Set<String> crossModImports = new TreeSet<>();

            for (String relPath : shaderPaths) {
                String rawSource = readShader(jar, relPath);
                for (int idx = 0; idx < permutations.size(); idx++) {
                    ShaderDefines defines = permutations.get(idx);
                    GlslPreprocessor preprocessor = new GlslPreprocessor() {
                        @Override
                        public @Nullable String applyImport(boolean isRelative, @NonNull String importId) {
                            assertFalse(isRelative, "Unexpected relative #moj_import '" + importId + "' in " + relPath);
                            int colon = importId.indexOf(':');
                            String namespace = colon >= 0 ? importId.substring(0, colon) : "nvidium";
                            String path = colon >= 0 ? importId.substring(colon + 1) : importId;
                            try {
                                if ("nvidium".equals(namespace)) {
                                    reachableNvidiumShaders.add(path);
                                    return readShader(jar, path);
                                }
                                crossModImports.add(importId);
                                String cpPath = "assets/" + namespace + "/shaders/" + path;
                                try (InputStream is = ShaderPackAndPreprocessorTest.class.getClassLoader().getResourceAsStream(cpPath)) {
                                    if (is == null) {
                                        throw new IOException("Missing cross-mod shader resource on classpath: " + cpPath);
                                    }
                                    return new String(is.readAllBytes(), StandardCharsets.UTF_8);
                                }
                            } catch (IOException e) {
                                throw new AssertionError("Failed reading #moj_import " + importId + " from " + relPath, e);
                            }
                        }
                    };
                    String processed = String.join("", preprocessor.process(rawSource));
                    processed = GlslPreprocessor.injectDefines(processed, defines);
                    assertFalse(processed.isBlank(), "Preprocessed shader is empty: " + relPath + " (perm " + idx + ")");
                    assertFalse(processed.contains("#error shader didn't load"),
                            "Shader error marker found in " + relPath + " (perm " + idx + ")");
                    assertFalse(processed.contains("#moj_import"),
                            "Unresolved #moj_import directive left in " + relPath + " (perm " + idx + ")");

                    String firstLine = processed.lines().findFirst().orElse("");
                    assertTrue(firstLine.startsWith("#version "),
                            "GLSL #version must remain on line 1 after injectDefines in " + relPath
                                    + " (perm " + idx + "), got: '" + firstLine + "'");
                }
            }

            // Verify cross-mod Sodium fog include was actually resolved and traced
            assertTrue(crossModImports.contains("sodium:include/fog.glsl"),
                    "Expected cross-mod import sodium:include/fog.glsl to be verified, got: " + crossModImports);

            // Check that every bundled shader except known unused upstream helper is reachable
            Set<String> allBundled = new HashSet<>();
            Enumeration<JarEntry> en = jar.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (n.startsWith("assets/nvidium/shaders/") && !n.endsWith("/")) {
                    allBundled.add(n.substring("assets/nvidium/shaders/".length()));
                }
            }
            Set<String> unreachable = new TreeSet<>(allBundled);
            unreachable.removeAll(reachableNvidiumShaders);
            assertEquals(Set.of("terrain/task_common.glsl"), unreachable,
                    "Unexpected unreachable shaders in JAR: " + unreachable);
        }
    }

    private static Set<String> extractReferencedShaderPaths(JarFile jar) throws IOException {
        Set<String> paths = new TreeSet<>();
        Enumeration<JarEntry> en = jar.entries();
        while (en.hasMoreElements()) {
            JarEntry entry = en.nextElement();
            if (!entry.getName().endsWith(".class") || !entry.getName().startsWith("me/cortex/nvidium/")) {
                continue;
            }
            byte[] bytes;
            try (InputStream is = jar.getInputStream(entry)) {
                bytes = is.readAllBytes();
            }
            ClassNode cn = new ClassNode();
            new ClassReader(bytes).accept(cn, 0);
            for (MethodNode mn : cn.methods) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode mi
                            && "fromNamespaceAndPath".equals(mi.name)
                            && "net/minecraft/resources/Identifier".equals(mi.owner)) {
                        AbstractInsnNode prev1 = previousRealInsn(mi);
                        AbstractInsnNode prev2 = prev1 != null ? previousRealInsn(prev1) : null;
                        if (prev2 instanceof LdcInsnNode nsLdc
                                && prev1 instanceof LdcInsnNode pathLdc
                                && "nvidium".equals(nsLdc.cst)
                                && pathLdc.cst instanceof String path
                                && (path.endsWith(".glsl") || path.endsWith(".frag") || path.endsWith(".comp"))) {
                            paths.add(path);
                        }
                    }
                }
            }
        }
        return paths;
    }

    private static AbstractInsnNode previousRealInsn(AbstractInsnNode node) {
        AbstractInsnNode cur = node.getPrevious();
        while (cur != null && cur.getOpcode() == -1) {
            cur = cur.getPrevious();
        }
        return cur;
    }

    private static String readShader(JarFile jar, String relPath) throws IOException {
        String entryName = "assets/nvidium/shaders/" + relPath;
        JarEntry entry = jar.getJarEntry(entryName);
        if (entry == null) {
            throw new IOException("Missing shader resource in JAR: " + entryName);
        }
        try (InputStream is = jar.getInputStream(entry)) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static ShaderDefines buildDefines(
            boolean debug,
            TranslucencySortingLevel sorting,
            StatisticsLoggingLevel stats,
            boolean fog,
            boolean sodiumVertexFormat,
            boolean cullDegenerate,
            boolean barycentric,
            boolean translucentPass
    ) {
        ShaderDefines.Builder b = ShaderDefines.builder();
        if (debug) {
            b.define("DEBUG");
        }
        for (int i = 1; i <= stats.ordinal(); i++) {
            b.define("STATISTICS_" + StatisticsLoggingLevel.values()[i].name());
        }
        if (sorting.ordinal() >= TranslucencySortingLevel.SECTIONS.ordinal()) {
            b.define("TRANSLUCENCY_SORTING_SECTIONS");
        }
        if (sorting == TranslucencySortingLevel.QUADS) {
            b.define("TRANSLUCENCY_SORTING_QUADS");
        }
        if (sorting == TranslucencySortingLevel.SODIUM) {
            b.define("TRANSLUCENCY_SORTING_SODIUM");
        }
        if (fog) {
            b.define("RENDER_FOG");
        }
        if (sodiumVertexFormat) {
            b.define("USE_SODIUM_VERTEX_FORMAT");
        }
        if (cullDegenerate) {
            b.define("CULL_DEGENERATE_TRIANGLES");
        }
        if (barycentric) {
            b.define("USE_NV_FRAGMENT_SHADER_BARYCENTRIC");
        }
        if (translucentPass) {
            b.define("TRANSLUCENT_PASS");
        }
        b.define("TEXTURE_MAX_SCALE", String.valueOf(NvidiumCompactChunkVertex.TEXTURE_MAX_VALUE));
        return b.build();
    }
}

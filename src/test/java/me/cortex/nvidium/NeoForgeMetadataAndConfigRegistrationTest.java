package me.cortex.nvidium;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NeoForgeMetadataAndConfigRegistrationTest {

    private static final Pattern HEX_COMMIT = Pattern.compile("^[0-9a-f]{7,40}$");
    private static final String CONFIG_ENTRY_POINT_ANNOTATION = "Lnet/caffeinemc/mods/sodium/api/config/ConfigEntryPointForge;";
    private static final String CONFIG_ENTRY_POINT_PROPERTY = "sodium:config_api_user";

    private static Config parseModsToml(JarFile jar) throws IOException {
        JarEntry entry = jar.getJarEntry("META-INF/neoforge.mods.toml");
        assertNotNull(entry, "META-INF/neoforge.mods.toml missing in JAR");
        try (InputStream is = jar.getInputStream(entry);
             InputStreamReader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
            return new TomlParser().parse(reader);
        }
    }

    @Test
    void neoforgeModsTomlMatchesBuildMetadataSodiumConstraintsAndDependencies() throws IOException, InvalidVersionSpecificationException {
        String expectedVersion = System.getProperty("nvidium.expectedVersion");
        assertNotNull(expectedVersion, "System property nvidium.expectedVersion must be set by Gradle test task");

        try (JarFile jar = new JarFile(JarArtifactIntegrityTest.builtJarPath().toFile());
             JarFile sodiumJar = new JarFile(JarArtifactIntegrityTest.sodiumModJarPath().toFile())) {

            JarEntry entry = jar.getJarEntry("META-INF/neoforge.mods.toml");
            assertNotNull(entry);
            String raw;
            try (InputStream is = jar.getInputStream(entry)) {
                raw = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            assertFalse(raw.contains("${"), "Unexpanded placeholder found in META-INF/neoforge.mods.toml:\n" + raw);

            Config toml = parseModsToml(jar);
            assertEquals("javafml", toml.get("modLoader"));
            assertEquals("[4,)", toml.get("loaderVersion"));
            assertEquals("LGPL-3.0-only", toml.get("license"));

            List<Config> mods = toml.get("mods");
            assertNotNull(mods);
            assertEquals(1, mods.size());
            Config mod = mods.getFirst();
            assertEquals("nvidium", mod.get("modId"));
            assertEquals("Nvidium", mod.get("displayName"));
            assertEquals(expectedVersion, mod.get("version"), "TOML version must exactly match Gradle project.version");

            String logoFile = mod.get("logoFile");
            assertNotNull(logoFile);
            assertNotNull(jar.getJarEntry(logoFile), "logoFile does not exist inside JAR: " + logoFile);

            Config modProps = toml.get("modproperties.nvidium");
            assertNotNull(modProps, "[modproperties.nvidium] section missing");
            assertFalse(modProps.contains(CONFIG_ENTRY_POINT_PROPERTY),
                    "[modproperties.nvidium] must not duplicate sodium:config_api_user");

            String commit = modProps.get("commit");
            assertNotNull(commit);
            assertTrue(HEX_COMMIT.matcher(commit).matches(),
                    "Expected git short/full hex hash in modproperties.nvidium.commit, got: " + commit);
            String buildtime = modProps.get("buildtime");
            assertNotNull(buildtime);
            long ts = Long.parseLong(buildtime);
            assertTrue(ts > 1_700_000_000L, "Expected realistic unix epoch buildtime, got: " + ts);

            // Mixin registration
            List<Config> mixins = toml.get("mixins");
            assertNotNull(mixins);
            assertEquals(1, mixins.size());
            assertEquals("nvidium.mixins.json", mixins.getFirst().get("config"));

            // Parse Sodium's own incompatible iris range to guarantee alignment
            Config sodiumToml = parseModsToml(sodiumJar);
            List<Config> sodiumDeps = sodiumToml.get("dependencies.sodium");
            String sodiumIncompatibleIrisSpec = sodiumDeps.stream()
                    .filter(d -> "iris".equals(d.get("modId")) && "incompatible".equals(d.get("type")))
                    .map(d -> (String) d.get("versionRange"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected incompatible iris entry in Sodium's neoforge.mods.toml"));
            VersionRange sodiumIncompatibleIris = VersionRange.createFromVersionSpec(sodiumIncompatibleIrisSpec);

            // Dependency ranges, types, ordering, and side
            List<Config> deps = toml.get("dependencies.nvidium");
            assertNotNull(deps);
            Map<String, String> expectedMatches = Map.of(
                    "neoforge", "26.2.0.95",
                    "minecraft", "26.2",
                    "sodium", "0.9.4+mc26.2",
                    "iris", "1.11.5+26.2-neoforge"
            );
            Map<String, String> expectedTypes = Map.of(
                    "neoforge", "required",
                    "minecraft", "required",
                    "sodium", "required",
                    "iris", "optional"
            );
            Map<String, String> expectedOrdering = Map.of(
                    "neoforge", "NONE",
                    "minecraft", "NONE",
                    "sodium", "AFTER",
                    "iris", "AFTER"
            );
            assertEquals(expectedMatches.size(), deps.size(), "Unexpected dependency count: " + deps.size());

            VersionRange nvidiumIrisRange = null;
            for (Config dep : deps) {
                String id = dep.get("modId");
                String rangeSpec = dep.get("versionRange");
                String type = dep.get("type");
                String ordering = dep.get("ordering");
                String side = dep.get("side");

                assertEquals("CLIENT", side, "Dependency " + id + " must be CLIENT side");
                assertEquals(expectedTypes.get(id), type, "Unexpected dependency type for " + id);
                assertEquals(expectedOrdering.get(id), ordering, "Unexpected dependency ordering for " + id);

                VersionRange range = VersionRange.createFromVersionSpec(rangeSpec);
                String sample = expectedMatches.get(id);
                assertNotNull(sample, "Unexpected dependency modId: " + id);
                assertTrue(range.containsVersion(new DefaultArtifactVersion(sample)),
                        "Version range " + rangeSpec + " for " + id + " must accept " + sample);

                if ("iris".equals(id)) {
                    nvidiumIrisRange = range;
                }
            }

            assertNotNull(nvidiumIrisRange);
            DefaultArtifactVersion iris1114 = new DefaultArtifactVersion("1.11.4+26.2-neoforge");
            assertTrue(sodiumIncompatibleIris.containsVersion(iris1114),
                    "Sodium's incompatible iris range should still match 1.11.4+26.2-neoforge");
            assertFalse(nvidiumIrisRange.containsVersion(iris1114),
                    "Nvidium's optional iris range must reject 1.11.4+26.2-neoforge (incompatible with Sodium 0.9.4)");
        }
    }

    @Test
    void sodiumConfigEntryPointIsRegisteredStrictlyOnceMatchingConfigLoaderForge() throws Exception {
        List<String> registrations = new ArrayList<>();

        try (JarFile jar = new JarFile(JarArtifactIntegrityTest.builtJarPath().toFile())) {
            Config toml = parseModsToml(jar);

            // Pass 1: [modproperties.nvidium] -> "sodium:config_api_user"
            Config modProps = toml.get("modproperties.nvidium");
            if (modProps != null && modProps.contains(CONFIG_ENTRY_POINT_PROPERTY)) {
                registrations.add("property:" + modProps.get(CONFIG_ENTRY_POINT_PROPERTY));
            }

            // Pass 2: Annotation scan for @ConfigEntryPointForge
            Enumeration<JarEntry> en = jar.entries();
            while (en.hasMoreElements()) {
                JarEntry entry = en.nextElement();
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                byte[] bytes;
                try (InputStream is = jar.getInputStream(entry)) {
                    bytes = is.readAllBytes();
                }
                ClassNode cn = new ClassNode();
                new ClassReader(bytes).accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
                if (cn.visibleAnnotations == null) {
                    continue;
                }
                for (AnnotationNode ann : cn.visibleAnnotations) {
                    if (CONFIG_ENTRY_POINT_ANNOTATION.equals(ann.desc)) {
                        String ownerModId = null;
                        if (ann.values != null) {
                            for (int i = 0; i < ann.values.size() - 1; i += 2) {
                                if ("value".equals(ann.values.get(i))) {
                                    ownerModId = String.valueOf(ann.values.get(i + 1));
                                }
                            }
                        }
                        assertEquals("nvidium", ownerModId,
                                "@ConfigEntryPointForge on " + cn.name + " must specify modId 'nvidium'");
                        registrations.add("annotation:" + cn.name.replace('/', '.'));
                    }
                }
            }
        }

        assertEquals(List.of("annotation:me.cortex.nvidium.config.ConfigGuiBuilder"), registrations,
                "ConfigGuiBuilder must be registered strictly once via @ConfigEntryPointForge(\"nvidium\")");

        Class<?> cls = Class.forName("me.cortex.nvidium.config.ConfigGuiBuilder", false, getClass().getClassLoader());
        assertTrue(ConfigEntryPoint.class.isAssignableFrom(cls),
                "ConfigGuiBuilder must implement Sodium ConfigEntryPoint");
        Constructor<?> ctor = cls.getDeclaredConstructor();
        assertTrue(Modifier.isPublic(ctor.getModifiers()),
                "ConfigGuiBuilder must have a public no-arg constructor");
    }
}

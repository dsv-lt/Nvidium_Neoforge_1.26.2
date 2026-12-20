package me.cortex.nvidium;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JarArtifactIntegrityTest {

    private static final int JAVA_25_MAJOR = 69;

    static Path builtJarPath() {
        String raw = System.getProperty("nvidium.builtJarPath");
        assertNotNull(raw, "System property nvidium.builtJarPath must be set by Gradle test task");
        Path path = Path.of(raw);
        assertTrue(Files.isRegularFile(path), "Built release JAR does not exist: " + path);
        return path;
    }

    static Path sodiumModJarPath() {
        URL loc = net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation();
        assertNotNull(loc, "Could not locate sodium-neoforge-mod JAR on test classpath");
        try {
            return Path.of(loc.toURI());
        } catch (Exception e) {
            throw new AssertionError("Invalid URI for sodium-neoforge-mod JAR: " + loc, e);
        }
    }

    @Test
    void releaseJarContainsRequiredNeoForgeAssetsManifestAndNoFabricMetadata() throws IOException {
        Set<String> entries = new HashSet<>();
        try (JarFile jar = new JarFile(builtJarPath().toFile())) {
            Enumeration<JarEntry> en = jar.entries();
            while (en.hasMoreElements()) {
                entries.add(en.nextElement().getName());
            }

            // Valid MANIFEST.MF with Manifest-Version
            Manifest mf = jar.getManifest();
            assertNotNull(mf, "META-INF/MANIFEST.MF must be present and parseable");
            assertNotNull(mf.getMainAttributes().getValue("Manifest-Version"),
                    "MANIFEST.MF must declare Manifest-Version");

            // Check mixins compatibilityLevel matches Java 25 classfiles
            try (InputStream is = jar.getInputStream(jar.getJarEntry("nvidium.mixins.json"));
                 InputStreamReader r = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                JsonObject mixinsJson = JsonParser.parseReader(r).getAsJsonObject();
                assertEquals("JAVA_25", mixinsJson.get("compatibilityLevel").getAsString(),
                        "nvidium.mixins.json compatibilityLevel must match compiled Java 25 bytecode");
            }
        }

        // Fabric leftovers must be gone
        assertFalse(entries.contains("fabric.mod.json"), "fabric.mod.json must not be present in NeoForge JAR");
        assertFalse(entries.contains("nvidium.accesswidener"), "nvidium.accesswidener must not be present in NeoForge JAR");

        // Required NeoForge metadata, licensing, mixins, icon, lang
        List<String> required = List.of(
                "LICENSE.txt",
                "META-INF/MANIFEST.MF",
                "META-INF/neoforge.mods.toml",
                "META-INF/accesstransformer.cfg",
                "nvidium.mixins.json",
                "assets/nvidium/nvidium.png",
                "assets/nvidium/lang/en_us.json",
                "me/cortex/nvidium/neoforge/NvidiumNeoForge.class"
        );
        for (String req : required) {
            assertTrue(entries.contains(req), "Missing required JAR entry: " + req);
        }

        // All 22 GLSL shader files under assets/nvidium/shaders/ must be bundled
        long shaderCount = entries.stream()
                .filter(e -> e.startsWith("assets/nvidium/shaders/") && !e.endsWith("/"))
                .count();
        assertEquals(22, shaderCount, "Expected exactly 22 shader files in JAR, found " + shaderCount);

        // No test classes or test-only libraries leaked into release JAR
        List<String> leaked = entries.stream()
                .filter(e -> e.startsWith("org/junit/")
                        || e.startsWith("org/opentest4j/")
                        || e.startsWith("org/ow2/asm/")
                        || e.endsWith("Test.class")
                        || e.endsWith("Tests.class"))
                .sorted()
                .toList();
        assertTrue(leaked.isEmpty(), "Test classes or test dependencies leaked into release JAR: " + leaked);
    }

    @Test
    void noClassOrTextResourceInReleaseJarReferencesFabricAndClassesAreJava25() throws IOException {
        List<String> violations = new ArrayList<>();
        List<String> versionMismatches = new ArrayList<>();
        int classCount = 0;

        try (JarFile jar = new JarFile(builtJarPath().toFile())) {
            Enumeration<JarEntry> en = jar.entries();
            while (en.hasMoreElements()) {
                JarEntry entry = en.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) {
                    continue;
                }
                byte[] bytes;
                try (InputStream is = jar.getInputStream(entry)) {
                    bytes = is.readAllBytes();
                }

                if (name.endsWith(".class")) {
                    classCount++;
                    int major = ((bytes[6] & 0xFF) << 8) | (bytes[7] & 0xFF);
                    if (major != JAVA_25_MAJOR) {
                        versionMismatches.add(name + " (major=" + major + ")");
                    }

                    // Scan every CONSTANT_Utf8_info entry directly in the JVM constant pool
                    for (String utf8 : readConstantPoolUtf8s(bytes)) {
                        if (containsFabric(utf8)) {
                            violations.add(name + " [cp]: " + utf8);
                        }
                    }

                    ClassNode cn = new ClassNode();
                    new ClassReader(bytes).accept(cn, 0);
                    checkString(violations, name, "className", cn.name);
                    checkString(violations, name, "superName", cn.superName);
                    if (cn.interfaces != null) {
                        cn.interfaces.forEach(i -> checkString(violations, name, "interface", i));
                    }
                    checkAnnotations(violations, name, cn.visibleAnnotations);
                    checkAnnotations(violations, name, cn.invisibleAnnotations);

                    for (FieldNode fn : cn.fields) {
                        checkString(violations, name, "field.desc:" + fn.name, fn.desc);
                        checkString(violations, name, "field.sig:" + fn.name, fn.signature);
                        if (fn.value instanceof String s) {
                            checkString(violations, name, "field.value:" + fn.name, s);
                        }
                        checkAnnotations(violations, name, fn.visibleAnnotations);
                        checkAnnotations(violations, name, fn.invisibleAnnotations);
                    }

                    for (MethodNode mn : cn.methods) {
                        checkString(violations, name, "method.desc:" + mn.name, mn.desc);
                        checkString(violations, name, "method.sig:" + mn.name, mn.signature);
                        checkAnnotations(violations, name, mn.visibleAnnotations);
                        checkAnnotations(violations, name, mn.invisibleAnnotations);
                        for (TryCatchBlockNode tcb : mn.tryCatchBlocks) {
                            checkString(violations, name, "tryCatch:" + mn.name, tcb.type);
                        }
                        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                            if (insn instanceof TypeInsnNode t) {
                                checkString(violations, name, "typeInsn:" + mn.name, t.desc);
                            } else if (insn instanceof FieldInsnNode f) {
                                checkString(violations, name, "fieldInsn.owner:" + mn.name, f.owner);
                                checkString(violations, name, "fieldInsn.desc:" + mn.name, f.desc);
                            } else if (insn instanceof MethodInsnNode m) {
                                checkString(violations, name, "methodInsn.owner:" + mn.name, m.owner);
                                checkString(violations, name, "methodInsn.desc:" + mn.name, m.desc);
                            } else if (insn instanceof MultiANewArrayInsnNode a) {
                                checkString(violations, name, "multiArray:" + mn.name, a.desc);
                            } else if (insn instanceof InvokeDynamicInsnNode id) {
                                checkString(violations, name, "indy.desc:" + mn.name, id.desc);
                                checkHandle(violations, name, mn.name, id.bsm);
                                for (Object arg : id.bsmArgs) {
                                    if (arg instanceof Handle h) {
                                        checkHandle(violations, name, mn.name, h);
                                    } else if (arg instanceof Type t) {
                                        checkString(violations, name, "indy.type:" + mn.name, t.getDescriptor());
                                    } else if (arg instanceof String s) {
                                        checkString(violations, name, "indy.str:" + mn.name, s);
                                    }
                                }
                            } else if (insn instanceof LdcInsnNode ldc) {
                                if (ldc.cst instanceof String s) {
                                    checkString(violations, name, "ldc.str:" + mn.name, s);
                                } else if (ldc.cst instanceof Type t) {
                                    checkString(violations, name, "ldc.type:" + mn.name, t.getDescriptor());
                                }
                            }
                        }
                    }
                } else if (isTextResource(name)) {
                    String content = new String(bytes, StandardCharsets.UTF_8);
                    if (containsFabric(content)) {
                        violations.add(name + " [resource]: contains fabricmc reference");
                    }
                }
            }
        }

        assertTrue(classCount >= 65, "Expected at least 65 compiled classes in JAR, found " + classCount);
        assertEquals(List.of(), versionMismatches, "Classes not compiled for Java 25 (major 69): " + versionMismatches);
        assertEquals(List.of(), violations, "Found Fabric references in release JAR: " + violations);
    }

    @Test
    void noJpmsSplitPackageOverlapWithSodiumModJar() throws IOException {
        Set<String> nvidiumPkgs = collectPackages(builtJarPath());
        Set<String> sodiumPkgs = collectPackages(sodiumModJarPath());

        Set<String> overlap = new TreeSet<>(nvidiumPkgs);
        overlap.retainAll(sodiumPkgs);
        assertEquals(Set.of(), overlap,
                "JPMS split-package overlap detected between Nvidium and sodium-neoforge-mod: " + overlap);
        assertTrue(nvidiumPkgs.stream().allMatch(p -> p.startsWith("me/cortex/nvidium")),
                "All Nvidium classes must reside under me/cortex/nvidium, got: " + nvidiumPkgs);
    }

    @Test
    void modClassHasNeoForgeModAnnotationWithClientDist() throws IOException {
        try (JarFile jar = new JarFile(builtJarPath().toFile())) {
            JarEntry entry = jar.getJarEntry("me/cortex/nvidium/neoforge/NvidiumNeoForge.class");
            assertNotNull(entry, "NvidiumNeoForge.class missing");
            byte[] bytes;
            try (InputStream is = jar.getInputStream(entry)) {
                bytes = is.readAllBytes();
            }
            ClassNode cn = new ClassNode();
            new ClassReader(bytes).accept(cn, 0);

            AnnotationNode modAnn = findAnnotation(cn.visibleAnnotations, "Lnet/neoforged/fml/common/Mod;");
            assertNotNull(modAnn, "NvidiumNeoForge must be annotated with @Mod");

            String value = getAnnotationValue(modAnn, "value");
            assertEquals("nvidium", value, "@Mod value must be 'nvidium'");

            Object distObj = getAnnotationValue(modAnn, "dist");
            assertNotNull(distObj, "@Mod dist must be set to Dist.CLIENT");
            if (distObj instanceof List<?> list) {
                assertEquals(1, list.size(), "@Mod dist should contain exactly Dist.CLIENT");
                String[] enumRef = (String[]) list.getFirst();
                assertEquals("Lnet/neoforged/api/distmarker/Dist;", enumRef[0]);
                assertEquals("CLIENT", enumRef[1]);
            } else {
                throw new AssertionError("Unexpected @Mod dist representation: " + distObj.getClass());
            }

            boolean hasNoArgCtor = cn.methods.stream()
                    .anyMatch(m -> "<init>".equals(m.name)
                            && "()V".equals(m.desc)
                            && (m.access & Opcodes.ACC_PUBLIC) != 0);
            assertTrue(hasNoArgCtor, "NvidiumNeoForge must have a public no-arg constructor");
        }
    }

    @Test
    void licensePreservesLgplV3Attribution() throws IOException {
        try (JarFile jar = new JarFile(builtJarPath().toFile())) {
            JarEntry entry = jar.getJarEntry("LICENSE.txt");
            assertNotNull(entry, "LICENSE.txt must be included in release JAR for LGPL-3.0-only compliance");
            String text;
            try (InputStream is = jar.getInputStream(entry)) {
                text = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            assertTrue(text.contains("GNU LESSER GENERAL PUBLIC LICENSE"), "LICENSE.txt must contain LGPL header");
            assertTrue(text.contains("Version 3"), "LICENSE.txt must be LGPL Version 3");
        }
    }

    private static Set<String> collectPackages(Path jarPath) throws IOException {
        Set<String> pkgs = new TreeSet<>();
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Enumeration<JarEntry> en = jar.entries();
            while (en.hasMoreElements()) {
                String name = en.nextElement().getName();
                if (name.endsWith(".class") && name.contains("/")) {
                    pkgs.add(name.substring(0, name.lastIndexOf('/')));
                }
            }
        }
        return pkgs;
    }

    private static boolean isTextResource(String name) {
        return name.endsWith(".toml")
                || name.endsWith(".json")
                || name.endsWith(".cfg")
                || name.endsWith(".glsl")
                || name.endsWith(".frag")
                || name.endsWith(".comp")
                || name.endsWith(".MF");
    }

    private static List<String> readConstantPoolUtf8s(byte[] bytes) throws IOException {
        List<String> out = new ArrayList<>();
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int magic = dis.readInt();
            if (magic != 0xCAFEBABE) {
                throw new IOException("Invalid class magic: 0x" + Integer.toHexString(magic));
            }
            dis.readUnsignedShort(); // minor
            dis.readUnsignedShort(); // major
            int cpCount = dis.readUnsignedShort();
            for (int i = 1; i < cpCount; i++) {
                int tag = dis.readUnsignedByte();
                switch (tag) {
                    case 1 -> out.add(dis.readUTF());
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> dis.skipBytes(4);
                    case 5, 6 -> {
                        dis.skipBytes(8);
                        i++;
                    }
                    case 7, 8, 16, 19, 20 -> dis.skipBytes(2);
                    case 15 -> dis.skipBytes(3);
                    default -> throw new IOException("Unknown constant pool tag: " + tag);
                }
            }
        }
        return out;
    }

    private static boolean containsFabric(String s) {
        String lower = s.toLowerCase(Locale.ROOT);
        return lower.contains("net/fabricmc") || lower.contains("fabricmc");
    }

    private static void checkString(List<String> violations, String cls, String loc, String val) {
        if (val != null && containsFabric(val)) {
            violations.add(cls + " [" + loc + "]: " + val);
        }
    }

    private static void checkHandle(List<String> violations, String cls, String loc, Handle h) {
        if (h != null) {
            checkString(violations, cls, loc + ".handle.owner", h.getOwner());
            checkString(violations, cls, loc + ".handle.desc", h.getDesc());
        }
    }

    private static void checkAnnotations(List<String> violations, String cls, List<AnnotationNode> anns) {
        if (anns == null) {
            return;
        }
        for (AnnotationNode an : anns) {
            checkString(violations, cls, "ann.desc", an.desc);
            if (an.values != null) {
                for (Object v : an.values) {
                    if (v instanceof String s) {
                        checkString(violations, cls, "ann.val", s);
                    } else if (v instanceof Type t) {
                        checkString(violations, cls, "ann.type", t.getDescriptor());
                    }
                }
            }
        }
    }

    private static AnnotationNode findAnnotation(List<AnnotationNode> anns, String desc) {
        if (anns == null) {
            return null;
        }
        for (AnnotationNode an : anns) {
            if (desc.equals(an.desc)) {
                return an;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T> T getAnnotationValue(AnnotationNode an, String key) {
        if (an.values == null) {
            return null;
        }
        for (int i = 0; i < an.values.size() - 1; i += 2) {
            if (key.equals(an.values.get(i))) {
                return (T) an.values.get(i + 1);
            }
        }
        return null;
    }
}

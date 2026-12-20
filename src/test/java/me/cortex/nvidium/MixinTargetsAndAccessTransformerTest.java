package me.cortex.nvidium;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MixinTargetsAndAccessTransformerTest {

    private static final Pattern FULL_TARGET_PATTERN = Pattern.compile("^L([^;]+);([^(]+)(\\(.*\\).*)$");
    private static final String CALLBACK_INFO_DESC = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";
    private static final String CALLBACK_INFO_RET_DESC = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;";

    @Test
    void accessTransformerMakesGlDevicePublic() throws ClassNotFoundException {
        Class<?> glDevice = Class.forName("com.mojang.blaze3d.opengl.GlDevice", false, getClass().getClassLoader());
        assertTrue(Modifier.isPublic(glDevice.getModifiers()),
                "accesstransformer.cfg must make com.mojang.blaze3d.opengl.GlDevice public");
    }

    @Test
    void accessTransformerFileContainsValidGlDeviceRule() throws IOException {
        try (JarFile jar = new JarFile(JarArtifactIntegrityTest.builtJarPath().toFile())) {
            JarEntry entry = jar.getJarEntry("META-INF/accesstransformer.cfg");
            assertNotNull(entry);
            String cfg;
            try (InputStream is = jar.getInputStream(entry)) {
                cfg = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            List<String> rules = cfg.lines()
                    .map(String::trim)
                    .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                    .toList();
            assertEquals(List.of("public com.mojang.blaze3d.opengl.GlDevice"), rules);
        }
    }

    @Test
    void mixinOptionFlagAppendsValidNonNullEnumConstantAtClinitTail() throws IOException {
        try (JarFile jar = new JarFile(JarArtifactIntegrityTest.builtJarPath().toFile())) {
            ClassNode cn = readClassFromJar(jar, "me/cortex/nvidium/mixin/sodium/MixinOptionFlag.class");

            // Must NOT have a synthetic <clinit> that runs ArrayUtils.addAll before optionFlagCreator
            MethodNode clinit = findMethodExact(cn, "<clinit>", "()V");
            assertTrue(clinit == null,
                    "MixinOptionFlag must not have a static initializer corrupting OptionFlag.$VALUES with null");

            MethodNode tailInjector = cn.methods.stream()
                    .filter(m -> hasAnyAnn(m.visibleAnnotations, m.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/injection/Inject;"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("MixinOptionFlag must inject into OptionFlag.<clinit>"));

            AnnotationNode inj = findAnn(combinedAnns(tailInjector.visibleAnnotations, tailInjector.invisibleAnnotations),
                    "Lorg/spongepowered/asm/mixin/injection/Inject;");
            assertEquals(List.of("<clinit>"), getStringList(inj, "method"));
            List<AnnotationNode> ats = extractAtNodes(inj);
            assertEquals(1, ats.size());
            assertEquals("TAIL", getAnnVal(ats.getFirst(), "value"));

            int creatorIdx = -1;
            int assignFlagIdx = -1;
            int arrayAddIdx = -1;
            int assignValuesIdx = -1;
            int idx = 0;
            for (AbstractInsnNode insn = tailInjector.instructions.getFirst(); insn != null; insn = insn.getNext(), idx++) {
                if (insn instanceof MethodInsnNode mi) {
                    if ("optionFlagCreator".equals(mi.name)) {
                        creatorIdx = idx;
                    } else if ("org/apache/commons/lang3/ArrayUtils".equals(mi.owner) && "add".equals(mi.name)) {
                        arrayAddIdx = idx;
                    }
                } else if (insn instanceof FieldInsnNode fi && fi.getOpcode() == Opcodes.PUTSTATIC) {
                    if ("REQUIRES_SHADER_RELOAD".equals(fi.name)) {
                        assignFlagIdx = idx;
                    } else if ("$VALUES".equals(fi.name)) {
                        assignValuesIdx = idx;
                    }
                }
            }
            assertTrue(creatorIdx >= 0, "Must invoke optionFlagCreator");
            assertTrue(assignFlagIdx > creatorIdx, "Must assign REQUIRES_SHADER_RELOAD after creating it");
            assertTrue(arrayAddIdx > creatorIdx, "Must call ArrayUtils.add after creating non-null flag");
            assertTrue(assignValuesIdx > arrayAddIdx, "Must store expanded array back to $VALUES");
        }
    }

    @Test
    void allSixteenMixinsMatchJsonTargetsAndHandlerSignatures() throws IOException {
        try (JarFile jar = new JarFile(JarArtifactIntegrityTest.builtJarPath().toFile())) {
            JarEntry jsonEntry = jar.getJarEntry("nvidium.mixins.json");
            assertNotNull(jsonEntry, "nvidium.mixins.json missing from JAR");
            JsonObject mixinsJson;
            try (InputStream is = jar.getInputStream(jsonEntry);
                 InputStreamReader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                mixinsJson = JsonParser.parseReader(reader).getAsJsonObject();
            }

            assertTrue(mixinsJson.get("required").getAsBoolean());
            String pkg = mixinsJson.get("package").getAsString();
            String pkgPath = pkg.replace('.', '/') + "/";
            JsonArray clientArray = mixinsJson.getAsJsonArray("client");
            assertNotNull(clientArray);
            assertEquals(16, clientArray.size(), "Expected exactly 16 client mixins (7 minecraft + 9 sodium)");

            Set<String> declaredClasses = new HashSet<>();
            for (JsonElement el : clientArray) {
                declaredClasses.add(pkgPath + el.getAsString().replace('.', '/') + ".class");
            }
            assertEquals(16, declaredClasses.size(), "Duplicate entries detected in nvidium.mixins.json");

            Set<String> actualClasses = new HashSet<>();
            Enumeration<JarEntry> en = jar.entries();
            while (en.hasMoreElements()) {
                String name = en.nextElement().getName();
                if (name.startsWith(pkgPath) && name.endsWith(".class") && !name.contains("$")) {
                    actualClasses.add(name);
                }
            }
            assertEquals(declaredClasses, actualClasses,
                    "Mismatch between nvidium.mixins.json declarations and compiled mixin classes");

            Map<String, ClassNode> targetCache = new HashMap<>();
            List<String> failures = new ArrayList<>();
            int verifiedShadows = 0;
            int verifiedAccessors = 0;
            int verifiedInvokers = 0;
            int verifiedInjectors = 0;
            int verifiedModifyArgs = 0;
            int verifiedModifyVars = 0;
            int verifiedRedirects = 0;
            int verifiedModifyExprs = 0;

            for (String mixinEntry : declaredClasses.stream().sorted().toList()) {
                ClassNode mixinNode = readClassFromJar(jar, mixinEntry);
                AnnotationNode mixinAnn = findAnn(combinedAnns(mixinNode.visibleAnnotations, mixinNode.invisibleAnnotations),
                        "Lorg/spongepowered/asm/mixin/Mixin;");
                assertNotNull(mixinAnn, mixinEntry + " is missing @Mixin annotation");
                if (Boolean.TRUE.equals(getAnnVal(mixinAnn, "remap"))) {
                    failures.add(mixinEntry + ": @Mixin must NOT set remap=true on unobfuscated NeoForge 26.2");
                }

                List<String> targetInternalNames = extractMixinTargets(mixinAnn);
                assertFalse(targetInternalNames.isEmpty(), mixinEntry + " has no @Mixin target");

                for (String targetName : targetInternalNames) {
                    ClassNode targetNode = targetCache.computeIfAbsent(targetName, MixinTargetsAndAccessTransformerTest::loadClassNode);
                    if (targetNode == null) {
                        failures.add(mixinEntry + ": target class not found on classpath: " + targetName);
                        continue;
                    }

                    // 1. Verify @Shadow fields
                    for (FieldNode fn : mixinNode.fields) {
                        if (hasAnyAnn(fn.visibleAnnotations, fn.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Shadow;")) {
                            FieldNode tf = findField(targetNode, fn.name, fn.desc);
                            if (tf == null) {
                                failures.add(mixinEntry + ": @Shadow field not found: " + targetName + "." + fn.name + " " + fn.desc);
                            } else {
                                verifiedShadows++;
                            }
                        }
                    }

                    // 2. Verify @Accessor, @Invoker, and injector handler signatures
                    for (MethodNode mn : mixinNode.methods) {
                        List<AnnotationNode> allAnns = combinedAnns(mn.visibleAnnotations, mn.invisibleAnnotations);
                        Type handlerType = Type.getMethodType(mn.desc);
                        Type[] handlerArgs = handlerType.getArgumentTypes();
                        Type handlerRet = handlerType.getReturnType();

                        for (AnnotationNode ann : allAnns) {
                            switch (ann.desc) {
                                case "Lorg/spongepowered/asm/mixin/gen/Accessor;" -> {
                                    String fieldName = getAnnVal(ann, "value");
                                    String expectedDesc = handlerArgs.length == 0
                                            ? handlerRet.getDescriptor()
                                            : handlerArgs[0].getDescriptor();
                                    FieldNode tf = findField(targetNode, fieldName, expectedDesc);
                                    if (tf == null) {
                                        failures.add(mixinEntry + ": @Accessor field mismatch: "
                                                + targetName + "." + fieldName + " expected " + expectedDesc);
                                    } else {
                                        verifiedAccessors++;
                                    }
                                }
                                case "Lorg/spongepowered/asm/mixin/gen/Invoker;" -> {
                                    String targetMethodName = getAnnVal(ann, "value");
                                    String lookupDesc = "<init>".equals(targetMethodName)
                                            ? Type.getMethodDescriptor(Type.VOID_TYPE, handlerArgs)
                                            : mn.desc;
                                    MethodNode tm = findMethodExact(targetNode, targetMethodName, lookupDesc);
                                    if (tm == null) {
                                        failures.add(mixinEntry + ": @Invoker target not found: "
                                                + targetName + "." + targetMethodName + lookupDesc);
                                    } else {
                                        verifiedInvokers++;
                                    }
                                }
                                case "Lorg/spongepowered/asm/mixin/injection/Inject;",
                                     "Lorg/spongepowered/asm/mixin/injection/Redirect;",
                                     "Lorg/spongepowered/asm/mixin/injection/ModifyArg;",
                                     "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;",
                                     "Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;" -> {
                                    if (Boolean.TRUE.equals(getAnnVal(ann, "remap"))) {
                                        failures.add(mixinEntry + "." + mn.name + ": injector must NOT set remap=true");
                                    }
                                    List<String> methodSpecs = getStringList(ann, "method");
                                    if (methodSpecs.isEmpty()) {
                                        failures.add(mixinEntry + "." + mn.name + ": injector missing method attribute");
                                        continue;
                                    }
                                    List<AnnotationNode> atNodes = extractAtNodes(ann);
                                    for (AnnotationNode at : atNodes) {
                                        if (Boolean.TRUE.equals(getAnnVal(at, "remap"))) {
                                            failures.add(mixinEntry + "." + mn.name + ": @At must NOT set remap=true");
                                        }
                                    }

                                    for (String spec : methodSpecs) {
                                        List<MethodNode> matched = findMethodsBySpec(targetNode, spec);
                                        if (matched.isEmpty()) {
                                            failures.add(mixinEntry + "." + mn.name + ": target method not found: "
                                                    + targetName + "." + spec);
                                            continue;
                                        }
                                        verifiedInjectors++;

                                        for (MethodNode tm : matched) {
                                            Type targetMethodType = Type.getMethodType(tm.desc);
                                            Type[] targetArgs = targetMethodType.getArgumentTypes();
                                            Type targetRet = targetMethodType.getReturnType();

                                            if ("Lorg/spongepowered/asm/mixin/injection/Inject;".equals(ann.desc)) {
                                                verifyInjectSignature(failures, mixinEntry, mn, targetName, spec,
                                                        targetArgs, targetRet, handlerArgs, handlerRet);
                                                verifyAtPoints(failures, mixinEntry, mn, targetName, spec, tm, atNodes);
                                            } else if ("Lorg/spongepowered/asm/mixin/injection/Redirect;".equals(ann.desc)) {
                                                MethodInsnNode invoke = findRequiredInvoke(failures, mixinEntry, mn, targetName, spec, tm, atNodes);
                                                if (invoke != null) {
                                                    verifyRedirectSignature(failures, mixinEntry, mn, invoke, handlerArgs, handlerRet);
                                                    verifiedRedirects++;
                                                }
                                            } else if ("Lorg/spongepowered/asm/mixin/injection/ModifyArg;".equals(ann.desc)) {
                                                MethodInsnNode invoke = findRequiredInvoke(failures, mixinEntry, mn, targetName, spec, tm, atNodes);
                                                if (invoke != null) {
                                                    Integer index = getAnnVal(ann, "index");
                                                    int idxVal = index == null ? 0 : index;
                                                    Type[] invArgs = Type.getArgumentTypes(invoke.desc);
                                                    if (idxVal < 0 || idxVal >= invArgs.length) {
                                                        failures.add(mixinEntry + "." + mn.name + ": @ModifyArg index "
                                                                + idxVal + " out of bounds for " + invArgs.length + " args");
                                                    } else if (handlerArgs.length != 1
                                                            || !handlerArgs[0].equals(invArgs[idxVal])
                                                            || !handlerRet.equals(invArgs[idxVal])) {
                                                        failures.add(mixinEntry + "." + mn.name + ": @ModifyArg signature "
                                                                + mn.desc + " does not match arg[" + idxVal + "] type "
                                                                + invArgs[idxVal]);
                                                    } else {
                                                        verifiedModifyArgs++;
                                                    }
                                                }
                                            } else if ("Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;".equals(ann.desc)) {
                                                MethodInsnNode invoke = findRequiredInvoke(failures, mixinEntry, mn, targetName, spec, tm, atNodes);
                                                if (invoke != null) {
                                                    Type invRet = Type.getReturnType(invoke.desc);
                                                    if (handlerArgs.length != 1
                                                            || !handlerArgs[0].equals(invRet)
                                                            || !handlerRet.equals(invRet)) {
                                                        failures.add(mixinEntry + "." + mn.name
                                                                + ": @ModifyExpressionValue signature " + mn.desc
                                                                + " does not match invoked return type " + invRet);
                                                    } else {
                                                        verifiedModifyExprs++;
                                                    }
                                                }
                                            } else if ("Lorg/spongepowered/asm/mixin/injection/ModifyVariable;".equals(ann.desc)) {
                                                if (handlerArgs.length != 1 || !handlerArgs[0].equals(handlerRet)) {
                                                    failures.add(mixinEntry + "." + mn.name
                                                            + ": @ModifyVariable must have signature (T)T, got " + mn.desc);
                                                } else {
                                                    verifyModifyVariableAtStore(failures, mixinEntry, mn, targetName, spec,
                                                            tm, targetArgs, handlerRet, ann, atNodes);
                                                    verifiedModifyVars++;
                                                }
                                            }
                                        }
                                    }
                                }
                                default -> {
                                }
                            }
                        }
                    }
                }
            }

            assertTrue(failures.isEmpty(), "Mixin bytecode verification failed:\n" + String.join("\n", failures));
            assertTrue(verifiedShadows >= 2, "Expected >= 2 @Shadow fields verified, got " + verifiedShadows);
            assertTrue(verifiedAccessors >= 5, "Expected >= 5 @Accessor methods verified, got " + verifiedAccessors);
            assertTrue(verifiedInvokers >= 3, "Expected >= 3 @Invoker methods verified, got " + verifiedInvokers);
            assertTrue(verifiedInjectors >= 14, "Expected >= 14 injectors verified (including MixinOptionFlag.<clinit>), got " + verifiedInjectors);
            assertTrue(verifiedModifyArgs >= 2, "Expected >= 2 @ModifyArg verified, got " + verifiedModifyArgs);
            assertTrue(verifiedModifyVars >= 1, "Expected >= 1 @ModifyVariable verified, got " + verifiedModifyVars);
            assertTrue(verifiedRedirects >= 2, "Expected >= 2 @Redirect verified, got " + verifiedRedirects);
            assertTrue(verifiedModifyExprs >= 1, "Expected >= 1 @ModifyExpressionValue verified, got " + verifiedModifyExprs);
        }
    }

    private static void verifyInjectSignature(
            List<String> failures, String mixinEntry, MethodNode mn, String targetName, String spec,
            Type[] targetArgs, Type targetRet, Type[] handlerArgs, Type handlerRet
    ) {
        if (!Type.VOID_TYPE.equals(handlerRet)) {
            failures.add(mixinEntry + "." + mn.name + ": @Inject handler must return void, got " + handlerRet);
            return;
        }
        String expectedCb = Type.VOID_TYPE.equals(targetRet) ? CALLBACK_INFO_DESC : CALLBACK_INFO_RET_DESC;
        if (handlerArgs.length == 0 || !expectedCb.equals(handlerArgs[handlerArgs.length - 1].getDescriptor())) {
            failures.add(mixinEntry + "." + mn.name + ": @Inject on " + targetName + "." + spec
                    + " must end with " + expectedCb + ", got " + Arrays.toString(handlerArgs));
            return;
        }
        // Preceding args must either be empty (simple callback descriptor) or match target args
        int prefixLen = handlerArgs.length - 1;
        if (prefixLen > 0) {
            if (prefixLen != targetArgs.length) {
                failures.add(mixinEntry + "." + mn.name + ": @Inject arg count " + prefixLen
                        + " does not match target args " + targetArgs.length + " on " + targetName + "." + spec);
                return;
            }
            for (int i = 0; i < prefixLen; i++) {
                if (!handlerArgs[i].equals(targetArgs[i])) {
                    failures.add(mixinEntry + "." + mn.name + ": @Inject arg[" + i + "] mismatch: expected "
                            + targetArgs[i] + ", got " + handlerArgs[i]);
                }
            }
        }
    }

    private static void verifyAtPoints(
            List<String> failures, String mixinEntry, MethodNode mn, String targetName, String spec,
            MethodNode tm, List<AnnotationNode> atNodes
    ) {
        for (AnnotationNode at : atNodes) {
            if ("INVOKE".equals(getAnnVal(at, "value"))) {
                String atTarget = getAnnVal(at, "target");
                if (atTarget == null || !containsInvoke(tm, atTarget)) {
                    failures.add(mixinEntry + "." + mn.name + ": @At(INVOKE) target not found in "
                            + targetName + "." + spec + " -> " + atTarget);
                }
            }
        }
    }

    private static MethodInsnNode findRequiredInvoke(
            List<String> failures, String mixinEntry, MethodNode mn, String targetName, String spec,
            MethodNode tm, List<AnnotationNode> atNodes
    ) {
        for (AnnotationNode at : atNodes) {
            if ("INVOKE".equals(getAnnVal(at, "value"))) {
                String targetSpec = getAnnVal(at, "target");
                if (targetSpec != null) {
                    MethodInsnNode found = findInvoke(tm, targetSpec);
                    if (found != null) {
                        return found;
                    }
                    failures.add(mixinEntry + "." + mn.name + ": @At(INVOKE) target not found in "
                            + targetName + "." + spec + " -> " + targetSpec);
                    return null;
                }
            }
        }
        failures.add(mixinEntry + "." + mn.name + ": expected @At(INVOKE) in " + targetName + "." + spec);
        return null;
    }

    private static void verifyRedirectSignature(
            List<String> failures, String mixinEntry, MethodNode mn, MethodInsnNode invoke,
            Type[] handlerArgs, Type handlerRet
    ) {
        Type invRet = Type.getReturnType(invoke.desc);
        if (!handlerRet.equals(invRet)) {
            failures.add(mixinEntry + "." + mn.name + ": @Redirect return type mismatch: expected "
                    + invRet + ", got " + handlerRet);
            return;
        }
        Type[] invArgs = Type.getArgumentTypes(invoke.desc);
        List<Type> expectedArgs = new ArrayList<>();
        if (invoke.getOpcode() != Opcodes.INVOKESTATIC) {
            expectedArgs.add(Type.getObjectType(invoke.owner));
        }
        expectedArgs.addAll(Arrays.asList(invArgs));
        if (!Arrays.equals(expectedArgs.toArray(new Type[0]), handlerArgs)) {
            failures.add(mixinEntry + "." + mn.name + ": @Redirect args mismatch: expected "
                    + expectedArgs + ", got " + Arrays.toString(handlerArgs));
        }
    }

    private static void verifyModifyVariableAtStore(
            List<String> failures, String mixinEntry, MethodNode mn, String targetName, String spec,
            MethodNode tm, Type[] targetArgs, Type varType, AnnotationNode ann, List<AnnotationNode> atNodes
    ) {
        int storeOpcode = varType.getOpcode(Opcodes.ISTORE);
        boolean hasStoreAt = atNodes.stream().anyMatch(at -> "STORE".equals(getAnnVal(at, "value")));
        if (!hasStoreAt) {
            return;
        }
        // Collect unique local slots of type varType: parameters + STORE instructions
        Set<Integer> paramSlots = new HashSet<>();
        int slot = (tm.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        for (Type p : targetArgs) {
            if (p.equals(varType)) {
                paramSlots.add(slot);
            }
            slot += p.getSize();
        }
        Set<Integer> storeSlots = new HashSet<>();
        int storeInsnCount = 0;
        for (AbstractInsnNode insn = tm.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof VarInsnNode vi && vi.getOpcode() == storeOpcode) {
                storeSlots.add(vi.var);
                storeInsnCount++;
            }
        }
        if (storeInsnCount == 0) {
            failures.add(mixinEntry + "." + mn.name + ": no STORE opcode matching " + varType
                    + " in " + targetName + "." + spec);
            return;
        }
        Set<Integer> combinedSlots = new HashSet<>(paramSlots);
        combinedSlots.addAll(storeSlots);
        Integer ordinal = getAnnVal(ann, "ordinal");
        int ord = ordinal == null ? 0 : ordinal;
        if (combinedSlots.size() <= ord) {
            failures.add(mixinEntry + "." + mn.name + ": @ModifyVariable ordinal=" + ord
                    + " exceeds available typed local slots (" + combinedSlots.size()
                    + ": params=" + paramSlots + ", stores=" + storeSlots + ") in " + targetName + "." + spec);
        }
    }

    private static ClassNode readClassFromJar(JarFile jar, String name) throws IOException {
        try (InputStream is = jar.getInputStream(jar.getJarEntry(name))) {
            ClassNode cn = new ClassNode();
            new ClassReader(is).accept(cn, 0);
            return cn;
        }
    }

    private static ClassNode loadClassNode(String internalName) {
        String resource = internalName + ".class";
        try (InputStream is = MixinTargetsAndAccessTransformerTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (is == null) {
                return null;
            }
            ClassNode cn = new ClassNode();
            new ClassReader(is).accept(cn, 0);
            return cn;
        } catch (IOException e) {
            throw new RuntimeException("Failed reading class " + internalName, e);
        }
    }

    private static List<String> extractMixinTargets(AnnotationNode mixinAnn) {
        List<String> targets = new ArrayList<>();
        Object vals = getAnnVal(mixinAnn, "value");
        if (vals instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Type t) {
                    targets.add(t.getInternalName());
                }
            }
        }
        Object strTargets = getAnnVal(mixinAnn, "targets");
        if (strTargets instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s) {
                    targets.add(s.replace('.', '/'));
                }
            }
        }
        return targets;
    }

    private static FieldNode findField(ClassNode cn, String name, String desc) {
        for (FieldNode fn : cn.fields) {
            if (fn.name.equals(name) && fn.desc.equals(desc)) {
                return fn;
            }
        }
        return null;
    }

    private static MethodNode findMethodExact(ClassNode cn, String name, String desc) {
        for (MethodNode mn : cn.methods) {
            if (mn.name.equals(name) && mn.desc.equals(desc)) {
                return mn;
            }
        }
        return null;
    }

    private static List<MethodNode> findMethodsBySpec(ClassNode cn, String spec) {
        List<MethodNode> out = new ArrayList<>();
        if (spec.contains("(")) {
            int paren = spec.indexOf('(');
            String name = spec.substring(0, paren);
            String desc = spec.substring(paren);
            MethodNode exact = findMethodExact(cn, name, desc);
            if (exact != null) {
                out.add(exact);
            }
        } else {
            for (MethodNode mn : cn.methods) {
                if (mn.name.equals(spec)) {
                    out.add(mn);
                }
            }
        }
        return out;
    }

    private static boolean containsInvoke(MethodNode mn, String targetSpec) {
        return findInvoke(mn, targetSpec) != null;
    }

    private static MethodInsnNode findInvoke(MethodNode mn, String targetSpec) {
        Matcher m = FULL_TARGET_PATTERN.matcher(targetSpec);
        if (!m.matches()) {
            return null;
        }
        String owner = m.group(1);
        String name = m.group(2);
        String desc = m.group(3);
        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof MethodInsnNode mi
                    && mi.owner.equals(owner)
                    && mi.name.equals(name)
                    && mi.desc.equals(desc)) {
                return mi;
            }
        }
        return null;
    }

    private static List<AnnotationNode> extractAtNodes(AnnotationNode injectorAnn) {
        List<AnnotationNode> result = new ArrayList<>();
        Object at = getAnnVal(injectorAnn, "at");
        if (at instanceof AnnotationNode an) {
            result.add(an);
        } else if (at instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof AnnotationNode an) {
                    result.add(an);
                }
            }
        }
        return result;
    }

    private static List<AnnotationNode> combinedAnns(List<AnnotationNode> a, List<AnnotationNode> b) {
        List<AnnotationNode> out = new ArrayList<>();
        if (a != null) {
            out.addAll(a);
        }
        if (b != null) {
            out.addAll(b);
        }
        return out;
    }

    private static boolean hasAnyAnn(List<AnnotationNode> a, List<AnnotationNode> b, String desc) {
        return findAnn(combinedAnns(a, b), desc) != null;
    }

    private static AnnotationNode findAnn(List<AnnotationNode> anns, String desc) {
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

    private static List<String> getStringList(AnnotationNode an, String key) {
        Object v = getAnnVal(an, key);
        if (v instanceof String s) {
            return List.of(s);
        }
        if (v instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object o : list) {
                out.add(String.valueOf(o));
            }
            return out;
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private static <T> T getAnnVal(AnnotationNode an, String key) {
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

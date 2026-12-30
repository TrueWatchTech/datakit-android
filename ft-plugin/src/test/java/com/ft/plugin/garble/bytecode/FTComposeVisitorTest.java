package com.ft.plugin.garble.bytecode;

import com.ft.plugin.garble.Constants;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class FTComposeVisitorTest {
    private static final String ICON = "androidx/compose/material3/IconKt";
    private static final String COMPOSER = "Landroidx/compose/runtime/Composer;";
    private static final String MODIFIER = "Landroidx/compose/ui/Modifier;";
    private static final String PAINTER = "Landroidx/compose/ui/graphics/painter/Painter;";
    private static final String ICON_DESC = "(" + PAINTER + "Ljava/lang/String;" + MODIFIER + "J" + COMPOSER + "II)V";

    private byte[] fixture(String owner, String name, String desc, boolean ignoreClass, boolean ignoreMethod) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(V11, ACC_PUBLIC, "sample/Screen", null, "java/lang/Object", null);
        if (ignoreClass) cw.visitAnnotation(Constants.IGNORE_ANNOTATION, false).visitEnd();
        String callerDesc = desc.substring(0, desc.indexOf(')')) + (desc.contains(COMPOSER) ? "" : COMPOSER) + ")V";
        MethodVisitor method = cw.visitMethod(ACC_STATIC, "screen", callerDesc, null, null);
        if (ignoreMethod) method.visitAnnotation(Constants.IGNORE_ANNOTATION, true).visitEnd();
        method.visitCode();
        for (int n = 0; n < 2; n++) {
            int slot = 0;
            for (Type type : Type.getArgumentTypes(desc)) {
                method.visitVarInsn(type.getOpcode(ILOAD), slot);
                slot += type.getSize();
            }
            method.visitMethodInsn(INVOKESTATIC, owner, name, desc, false);
            if (!desc.endsWith(")V")) method.visitInsn(POP);
        }
        method.visitInsn(RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private byte[] transform(byte[] input, boolean hasReplay) {
        return transform(input, true, false, owner -> hasReplay);
    }

    private byte[] transform(byte[] input, boolean images, boolean semantics, Predicate<String> available) {
        ClassWriter cw = new ClassWriter(0);
        new ClassReader(input).accept(new FTComposeVisitor(ASM9, cw, images, semantics, available), 0);
        return cw.toByteArray();
    }

    private MethodNode method(byte[] input) {
        ClassNode node = new ClassNode();
        new ClassReader(input).accept(node, 0);
        return node.methods.get(0);
    }

    private void assertMasks(String owner, String name, String desc, int modifier) {
        byte[] input = fixture(owner, name, desc, false, false);
        byte[] once = transform(input, true);
        MethodNode twice = method(transform(once, true));
        assertEquals(method(once).maxLocals, twice.maxLocals);
        List<Object> masks = new ArrayList<>();
        List<String> calls = new ArrayList<>();
        for (AbstractInsnNode insn : twice.instructions) {
            if (insn instanceof LdcInsnNode) masks.add(((LdcInsnNode) insn).cst);
            if (insn instanceof MethodInsnNode) calls.add(((MethodInsnNode) insn).name);
        }
        assertEquals(Arrays.asList("mark", name, "mark", name), calls);
        int changed = ~(7 << (1 + modifier * 3));
        int defaults = ~(1 << modifier);
        assertEquals(Arrays.asList(changed, defaults, changed, defaults), masks);
    }

    @Test public void handlesWideTintDefaultModifierAndColorProducer() {
        assertMasks(ICON, "Icon-ww6aTOc", ICON_DESC, 2);
        assertMasks("androidx/compose/material/IconKt", "Icon-ww6aTOc", ICON_DESC, 2);
        assertMasks(ICON, "Icon", "(" + PAINTER + "Landroidx/compose/ui/graphics/ColorProducer;"
                + "Ljava/lang/String;" + MODIFIER + COMPOSER + "II)V", 3);
    }

    @Test public void supportsBothCoilEntryPointsAndChangeMaskCounts() {
        String prefix = "(Ljava/lang/Object;Ljava/lang/String;";
        String tail = MODIFIER + "Lkotlin/jvm/functions/Function1;Lkotlin/jvm/functions/Function1;"
                + "Landroidx/compose/ui/Alignment;Landroidx/compose/ui/layout/ContentScale;"
                + "FLandroidx/compose/ui/graphics/ColorFilter;I";
        for (String coil : Arrays.asList("coil", "coil3")) {
            assertMasks(coil + "/compose/SingletonAsyncImageKt", "AsyncImage-3HmZ8SU",
                    prefix + tail + COMPOSER + "II)V", 2);
            assertMasks(coil + "/compose/AsyncImageKt", "AsyncImage-MvsnxeU",
                    prefix + "L" + coil + "/ImageLoader;" + tail + COMPOSER + "III)V", 3);
        }
    }

    @Test public void missingHookUnknownCallsAndIgnoredCodeStayUnchanged() {
        byte[] valid = fixture(ICON, "Icon-ww6aTOc", ICON_DESC, false, false);
        assertArrayEquals(valid, transform(valid, false));
        for (byte[] input : Arrays.asList(
                fixture(ICON, "Icon", ICON_DESC, true, false),
                fixture(ICON, "Icon", ICON_DESC, false, true),
                fixture(ICON, "IconButton", ICON_DESC, false, false),
                fixture("sample/IconKt", "Icon", ICON_DESC, false, false),
                fixture(ICON, "Icon", ICON_DESC.replace("II)V", "I)V"), false, false),
                fixture(ICON, "Icon", ICON_DESC.replace(MODIFIER, MODIFIER + MODIFIER), false, false),
                fixture(ICON, "Icon", ICON_DESC.replace("J", "D"), false, false))) {
            assertArrayEquals(input, transform(input, true));
        }
    }

    @Test public void respectsPackageFiltersAndNeverMarksLibraryInternals() {
        List<String> excluded = Collections.singletonList("example.private.**");
        assertFalse(FTComposeVisitor.accepts("example.private.ui.Screen", excluded));
        assertFalse(FTComposeVisitor.accepts("com.ft.sdk.sessionreplay.Mapper", excluded));
        assertFalse(FTComposeVisitor.accepts("androidx.compose.foundation.ImageKt", excluded));
        assertTrue(FTComposeVisitor.accepts("com.ft.app.oncall.ProfileUiKt", excluded));
    }

    private void assertLayout(String owner, String name, String desc, int expectedMarks, boolean direct) {
        byte[] input = fixture(owner, name, desc, false, false);
        List<String> lookups = new ArrayList<>();
        byte[] once = transform(input, false, true, lookups::add);
        assertEquals(Collections.singletonList(FTComposeVisitor.SEMANTICS_HOOK), lookups);
        assertArrayEquals(once, transform(once, true, true, ignored -> true));
        MethodNode actual = method(once);
        if (direct) assertEquals(method(input).maxLocals, actual.maxLocals);
        int markers = 0;
        for (AbstractInsnNode insn : actual.instructions) {
            assertNotEquals(IAND, insn.getOpcode());
            if (insn instanceof MethodInsnNode && ((MethodInsnNode) insn).name.equals("mark")) {
                MethodInsnNode mark = (MethodInsnNode) insn;
                assertEquals(FTComposeVisitor.SEMANTICS_HOOK, mark.owner);
                assertEquals("(" + MODIFIER + ")" + MODIFIER, mark.desc);
                markers++;
            }
        }
        assertEquals(expectedMarks * 2, markers);
    }

    @Test public void handlesInlineAndOrdinaryLayoutsWithoutChangingDefaultOrChangeMasks() {
        assertLayout("androidx/compose/ui/layout/LayoutKt", "materializerOf",
                "(" + MODIFIER + ")Lkotlin/jvm/functions/Function3;", 1, true);
        assertLayout("androidx/compose/ui/layout/LayoutKt", "modifierMaterializerOf",
                "(" + MODIFIER + ")Lkotlin/jvm/functions/Function3;", 1, true);
        assertLayout("androidx/compose/ui/ComposedModifierKt", "materializeModifier",
                "(" + COMPOSER + MODIFIER + ")" + MODIFIER, 1, true);
        assertLayout("androidx/compose/foundation/layout/SpacerKt", "Spacer",
                "(" + MODIFIER + COMPOSER + "I)V", 1, true);
        assertLayout("sample/UiKt", "CustomRow", "(I" + MODIFIER + "JD" + COMPOSER + "II)V", 1, true);
        assertLayout("sample/UiKt", "CustomSlots", "(I" + MODIFIER + "J" + MODIFIER + "D" + COMPOSER + "II)V", 2, false);
    }

    @Test public void independentOptInsAndHookAvailability() {
        byte[] layout = fixture("sample/UiKt", "Tile", "(" + MODIFIER + COMPOSER + "I)V", false, false);
        byte[] icon = fixture(ICON, "Icon", ICON_DESC, false, false);
        assertArrayEquals(layout, transform(layout, true));
        assertArrayEquals(icon, transform(icon, false, true, ignored -> true));
        assertArrayEquals(layout, transform(layout, true, true, FTComposeVisitor.IMAGE_HOOK::equals));
        assertArrayEquals(transform(icon, true), transform(icon, true, true, FTComposeVisitor.IMAGE_HOOK::equals));
        assertArrayEquals(icon, transform(icon, true, true, FTComposeVisitor.SEMANTICS_HOOK::equals));
    }

    @Test public void skipsIgnoredLayoutsImagesAndNonUiMethods() {
        String desc = "(" + MODIFIER + COMPOSER + "II)V";
        for (byte[] input : Arrays.asList(
                fixture("sample/UiKt", "Tile", desc, true, false),
                fixture("sample/UiKt", "Tile", desc, false, true),
                fixture("sample/UiKt", "Tile$lambda$0", desc, false, false),
                fixture("sample/UiKt", "Other", "(" + MODIFIER + "I)V", false, false),
                fixture("sample/UiKt", "Other", "(" + MODIFIER + COMPOSER + "JI)V", false, false),
                fixture("androidx/compose/ui/layout/LayoutKt", "modifierMaterializerOf",
                        "(" + MODIFIER + ")Lkotlin/jvm/functions/Function2;", false, false),
                fixture("androidx/compose/foundation/ImageKt", "Image", desc, false, false),
                fixture("coil3/compose/SingletonAsyncImageKt", "AsyncImage-unknown", desc, false, false),
                fixture("androidx/compose/material3/CheckboxKt", "Checkbox", desc, false, false))) {
            assertArrayEquals(input, transform(input, true, true, ignored -> true));
        }
    }
}

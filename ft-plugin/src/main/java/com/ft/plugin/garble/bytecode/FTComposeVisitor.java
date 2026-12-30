package com.ft.plugin.garble.bytecode;

import com.ft.plugin.garble.ClassNameAnalytics;
import com.ft.plugin.garble.Constants;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.List;
import java.util.function.Predicate;

/** Marks only calls with a known Compose ABI, after Kotlin has evaluated all arguments. */
public final class FTComposeVisitor extends ClassVisitor {
    private static final String REPLAY = "com/ft/sdk/sessionreplay/compose/internal/";
    static final String IMAGE_HOOK = REPLAY + "ComposeImageInstrumentation";
    static final String SEMANTICS_HOOK = REPLAY + "ComposeSemanticsInstrumentation";
    private static final String MODIFIER = "Landroidx/compose/ui/Modifier;";
    private static final String COMPOSER = "Landroidx/compose/runtime/Composer;";
    private static final String STRING = "Ljava/lang/String;";
    private static final String PAINTER = "Landroidx/compose/ui/graphics/painter/Painter;";
    private final Predicate<String> hookAvailable;
    private Boolean images;
    private Boolean semantics;
    private boolean ignored;

    public FTComposeVisitor(int api, ClassVisitor next, boolean images, boolean semantics,
                            Predicate<String> hookAvailable) {
        super(api, next);
        this.hookAvailable = hookAvailable;
        // Disabled hooks never require a classpath lookup. Resolve enabled ones lazily, once per class.
        this.images = images ? null : Boolean.FALSE;
        this.semantics = semantics ? null : Boolean.FALSE;
    }

    public static boolean accepts(String name, List<String> ignorePackages) {
        String owner = name.replace('.', '/');
        return !ClassNameAnalytics.isFTSdkPackage(owner) && !owner.startsWith("androidx/")
                && !owner.startsWith("coil/") && !owner.startsWith("coil3/")
                && (ignorePackages.isEmpty() || !FTClassAdapter.isIgnorePackage(owner,
                        FTClassAdapter.normalizePackages(ignorePackages)));
    }

    @Override public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
        if (Constants.IGNORE_ANNOTATION.equals(descriptor)) ignored = true;
        return super.visitAnnotation(descriptor, visible);
    }

    @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
        MethodVisitor next = super.visitMethod(access, name, desc, signature, exceptions);
        if (ignored || next == null || !desc.contains(COMPOSER) ||
                (Boolean.FALSE.equals(images) && Boolean.FALSE.equals(semantics))) return next;
        return new MethodNode(api, access, name, desc, signature, exceptions) {
            @Override public void visitEnd() {
                if (!hasIgnore(visibleAnnotations) && !hasIgnore(invisibleAnnotations)) instrument(this);
                accept(next);
            }
        };
    }

    private static boolean hasIgnore(List<AnnotationNode> annotations) {
        return annotations != null && annotations.stream().anyMatch(a -> Constants.IGNORE_ANNOTATION.equals(a.desc));
    }

    private void instrument(MethodNode method) {
        int scratch = method.maxLocals;
        boolean imageAdded = false;
        MethodInsnNode previous = null;
        for (AbstractInsnNode node = method.instructions.getFirst(); node != null; node = node.getNext()) {
            if (!(node instanceof MethodInsnNode)) continue;
            MethodInsnNode call = (MethodInsnNode) node;
            // Only loads and mask adjustments separate the hook from its call on a second pass.
            boolean marked = previous != null && "mark".equals(previous.name)
                    && (IMAGE_HOOK.equals(previous.owner) || SEMANTICS_HOOK.equals(previous.owner));
            previous = call;
            if (marked || !call.desc.contains(MODIFIER)) continue;
            // Reserve the entire image family, even with images disabled or an unknown overload.
            if (isImage(call)) {
                if (Boolean.FALSE.equals(images) || call.getOpcode() != Opcodes.INVOKESTATIC || call.itf) continue;
                int modifier = imageModifierIndex(call);
                if (modifier < 0) continue;
                if (images == null) images = hookAvailable.test(IMAGE_HOOK);
                if (images) {
                    rewriteImage(method, call, modifier, scratch);
                    imageAdded = true;
                }
            } else if (!Boolean.FALSE.equals(semantics) && isLayoutCall(call)) {
                if (semantics == null) semantics = hookAvailable.test(SEMANTICS_HOOK);
                if (semantics) rewriteLayout(method, call, scratch);
            }
        }
        if (imageAdded) method.maxStack++;
    }

    private static boolean isImage(MethodInsnNode call) {
        String owner = call.owner;
        if (owner.equals("androidx/compose/foundation/ImageKt")) return matches(call.name, "Image");
        if (owner.equals("androidx/compose/material/IconKt") || owner.equals("androidx/compose/material3/IconKt")) {
            return matches(call.name, "Icon");
        }
        return (owner.startsWith("coil/compose/") || owner.startsWith("coil3/compose/"))
                && matches(call.name, "AsyncImage");
    }

    private static int imageModifierIndex(MethodInsnNode call) {
        String owner = call.owner;
        String name = call.name;
        String desc = call.desc;
        if (!desc.endsWith(COMPOSER + "II)V") && !desc.endsWith(COMPOSER + "III)V")) return -1;
        boolean icon = matches(name, "Icon");
        if (icon || matches(name, "Image")) {
            if (!desc.startsWith("(" + PAINTER) && !desc.startsWith("(Landroidx/compose/ui/graphics/ImageBitmap;")
                    && !desc.startsWith("(Landroidx/compose/ui/graphics/vector/ImageVector;")) return -1;
            if (icon && desc.equals("(" + PAINTER + "Landroidx/compose/ui/graphics/ColorProducer;" + STRING
                    + MODIFIER + COMPOSER + "II)V")) {
                return 3;
            }
            String remaining = desc.substring(desc.indexOf(';') + 1);
            if (icon) return remaining.equals(STRING + MODIFIER + "J" + COMPOSER + "II)V") ? 2 : -1;
            String tail = STRING + MODIFIER + "Landroidx/compose/ui/Alignment;Landroidx/compose/ui/layout/ContentScale;"
                    + "FLandroidx/compose/ui/graphics/ColorFilter;";
            return remaining.equals(tail + COMPOSER + "II)V") || remaining.equals(tail + "I" + COMPOSER + "II)V") ? 2 : -1;
        }
        if (matches(name, "AsyncImage") && desc.startsWith("(Ljava/lang/Object;" + STRING)
                && desc.contains("Landroidx/compose/ui/layout/ContentScale;FLandroidx/compose/ui/graphics/ColorFilter;")) {
            // Coil versions differ in their optional callbacks. Require exactly one default
            // mask after the change mask(s), one change mask per ten Kotlin parameters.
            boolean twoChangeMasks = desc.endsWith(COMPOSER + "III)V");
            int parameters = Type.getArgumentTypes(desc).length - (twoChangeMasks ? 4 : 3);
            if (parameters > 20 || (parameters > 10) != twoChangeMasks) return -1;
            String coil = owner.startsWith("coil3/") ? "coil3" : "coil";
            String prefix = "(Ljava/lang/Object;" + STRING;
            if (owner.equals(coil + "/compose/SingletonAsyncImageKt") && desc.startsWith(prefix + MODIFIER)) return 2;
            if (owner.equals(coil + "/compose/AsyncImageKt")
                    && desc.startsWith(prefix + "L" + coil + "/ImageLoader;" + MODIFIER)) return 3;
        }
        return -1;
    }

    private static boolean matches(String name, String base) {
        return name.equals(base) || name.startsWith(base + "-");
    }

    private static boolean isLayoutCall(MethodInsnNode call) {
        String desc = call.desc;
        // Inline Box/Row/Column and custom Layout bodies have no composable call left.
        // Compose 1.4 uses materializerOf, 1.5/1.6 use modifierMaterializerOf.
        // Newer layouts materialize their modifier directly.
        if (call.getOpcode() == Opcodes.INVOKESTATIC) {
            if (call.owner.equals("androidx/compose/ui/layout/LayoutKt") &&
                    (call.name.equals("materializerOf") || call.name.equals("modifierMaterializerOf"))) {
                return desc.equals("(" + MODIFIER + ")Lkotlin/jvm/functions/Function3;");
            }
            if (call.owner.equals("androidx/compose/ui/ComposedModifierKt") &&
                    (call.name.equals("materializeModifier") || call.name.equals("materialize"))) {
                return desc.equals("(" + COMPOSER + MODIFIER + ")" + MODIFIER);
            }
        }
        // Only Unit composables with a trailing Composer and integer change/default masks.
        // Synthetic lambda bridges carry captured variables, not UI arguments.
        if (!desc.endsWith("I)V") || call.name.startsWith("<") || call.name.contains("$lambda") ||
                call.name.startsWith("access$") || call.name.equals("invoke")) return false;
        int composer = desc.lastIndexOf(COMPOSER);
        if (composer < desc.indexOf(MODIFIER)) return false;
        for (int i = composer + COMPOSER.length(); i < desc.length() - 2; i++) {
            if (desc.charAt(i) != 'I') return false;
        }
        // Read-only Material choices are recovered from non-semantic drawing nodes by PassiveControls.
        if (call.owner.startsWith("androidx/compose/material/") || call.owner.startsWith("androidx/compose/material3/")) {
            if (call.owner.endsWith("/CheckboxKt") || call.owner.endsWith("/RadioButtonKt") ||
                    call.owner.endsWith("/SwitchKt")) return false;
        }
        return true;
    }

    private static MethodInsnNode markLayout() {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, SEMANTICS_HOOK, "mark",
                "(" + MODIFIER + ")" + MODIFIER, false);
    }

    private static void rewriteLayout(MethodNode method, MethodInsnNode call, int scratch) {
        // For inline layouts the modifier is already at the top of the stack.
        if (!call.desc.endsWith(")V")) {
            method.instructions.insertBefore(call, markLayout());
            return;
        }
        Type[] args = Type.getArgumentTypes(call.desc);
        int first = 0;
        while (first < args.length && !MODIFIER.equals(args[first].getDescriptor())) first++;
        if (first == args.length) return;

        // Box, Spacer and most defaulted calls end in simple loads. Insert directly on
        // the stack without introducing locals or touching the compiler's masks.
        AbstractInsnNode cursor = call;
        for (int i = args.length - 1; i > first; --i) {
            AbstractInsnNode load = cursor.getPrevious();
            int opcode = load == null ? -1 : load.getOpcode();
            if (MODIFIER.equals(args[i].getDescriptor()) || opcode < Opcodes.ACONST_NULL || opcode > Opcodes.ALOAD) {
                cursor = null;
                break;
            }
            cursor = load;
        }
        if (cursor != null) {
            if (cursor.getPrevious() == null || cursor.getPrevious().getOpcode() != Opcodes.ACONST_NULL) {
                method.instructions.insertBefore(cursor, markLayout());
            }
            return;
        }

        // Complex argument expressions have already been evaluated. Spill the tail once,
        // including wide values, leaving the receiver and earlier arguments untouched.
        // mark(null) stays null and mark(x) depends only on x, so defaults and stability
        // bits are unchanged, even for custom composables with several Modifier parameters.
        InsnList code = new InsnList();
        int end = scratch;
        for (int i = args.length - 1; i > first; --i) {
            code.add(new VarInsnNode(args[i].getOpcode(Opcodes.ISTORE), end));
            end += args[i].getSize();
        }
        method.maxLocals = Math.max(method.maxLocals, end);
        code.add(markLayout());
        for (int i = first + 1; i < args.length; i++) {
            end -= args[i].getSize();
            code.add(new VarInsnNode(args[i].getOpcode(Opcodes.ILOAD), end));
            if (MODIFIER.equals(args[i].getDescriptor())) code.add(markLayout());
        }
        method.instructions.insertBefore(call, code);
    }

    private static void rewriteImage(MethodNode method, MethodInsnNode call, int modifier, int scratch) {
        Type[] args = Type.getArgumentTypes(call.desc);
        int description = call.owner.startsWith("androidx/") ? modifier - 1 : 1;
        int[] slots = new int[args.length];
        int end = scratch;
        for (int i = description; i < args.length; i++) {
            slots[i] = end;
            end += args[i].getSize();
        }
        InsnList code = new InsnList();
        for (int i = args.length - 1; i >= description; i--) {
            code.add(new VarInsnNode(args[i].getOpcode(Opcodes.ISTORE), slots[i]));
        }
        int changed = call.desc.endsWith(COMPOSER + "III)V") ? args.length - 3 : args.length - 2;
        for (int i = description; i < args.length; i++) {
            code.add(new VarInsnNode(args[i].getOpcode(Opcodes.ILOAD), slots[i]));
            if (i == modifier) {
                code.add(new VarInsnNode(Opcodes.ALOAD, slots[description]));
                code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, IMAGE_HOOK, "mark",
                        "(" + MODIFIER + STRING + ")" + MODIFIER, false));
            } else if (i == changed || i == args.length - 1) {
                // Re-evaluate this modifier's stability and prevent the default argument from
                // overwriting it. All other parameters, including default tint, stay untouched.
                int bits = i == changed ? 7 << (1 + 3 * modifier) : 1 << modifier;
                code.add(new LdcInsnNode(~bits));
                code.add(new InsnNode(Opcodes.IAND));
            }
        }
        method.instructions.insertBefore(call, code);
        method.maxLocals = Math.max(method.maxLocals, end);
    }
}

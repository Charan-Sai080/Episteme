package com.episteme.indexer;

import spoon.support.SpoonClassNotFoundException;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtType;
import spoon.reflect.declaration.ModifierKind;
import spoon.reflect.reference.CtTypeReference;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Finds overridden declarations along the resolved superclass and interface hierarchy. */
final class JavaOverrides {
    private JavaOverrides() {}

    static List<CtMethod<?>> ancestors(CtMethod<?> method) {
        if (method.isPrivate() || method.isStatic() || method.getDeclaringType() == null) {
            return List.of();
        }
        var pending = new ArrayDeque<CtTypeReference<?>>();
        addParents(method.getDeclaringType(), pending);
        var seen = new HashSet<String>();
        var overrides = new ArrayList<CtMethod<?>>();
        while (!pending.isEmpty()) {
            CtTypeReference<?> ref = pending.removeFirst();
            if (!seen.add(ref.getQualifiedName())) {
                continue;
            }
            CtType<?> ancestor = resolvedType(ref);
            if (ancestor == null) {
                continue;
            }
            for (CtMethod<?> candidate : ancestor.getMethodsByName(method.getSimpleName())) {
                if (!candidate.isPrivate() && !candidate.isStatic() && !candidate.isFinal()
                        && method.isOverriding(candidate)
                        && (visibleFrom(method, candidate) || throughIntermediate(overrides, candidate))) {
                    overrides.add(candidate);
                }
            }
            addParents(ancestor, pending);
        }
        return List.copyOf(overrides);
    }

    private static boolean visibleFrom(CtMethod<?> child, CtMethod<?> ancestor) {
        return ancestor.isPublic() || ancestor.hasModifier(ModifierKind.PROTECTED)
                || packageName(child.getDeclaringType()).equals(packageName(ancestor.getDeclaringType()));
    }

    private static String packageName(CtType<?> type) {
        var pkg = type.getPackage();
        return pkg == null ? "" : pkg.getQualifiedName();
    }

    private static boolean throughIntermediate(List<CtMethod<?>> nearer, CtMethod<?> ancestor) {
        // A public/protected declaration can carry an otherwise package-local override across packages.
        return nearer.stream().anyMatch(parent -> visibleFrom(parent, ancestor) && parent.isOverriding(ancestor));
    }

    private static CtType<?> resolvedType(CtTypeReference<?> ref) {
        try {
            return ref.getTypeDeclaration();
        } catch (SpoonClassNotFoundException failure) {
            if (ref.getFactory().getEnvironment().getNoClasspath()) {
                return null;
            }
            throw failure;
        }
    }

    private static void addParents(CtType<?> type, ArrayDeque<CtTypeReference<?>> pending) {
        if (type.getSuperclass() != null) {
            pending.addLast(type.getSuperclass());
        }
        pending.addAll(type.getSuperInterfaces());
    }
}

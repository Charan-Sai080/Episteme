package com.episteme.indexer;

import spoon.SpoonException;
import spoon.reflect.code.CtSuperAccess;
import spoon.reflect.code.CtTargetedExpression;
import spoon.reflect.code.CtTypeAccess;
import spoon.reflect.declaration.CtElement;
import spoon.reflect.declaration.CtExecutable;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtShadowable;
import spoon.reflect.reference.CtExecutableReference;
import spoon.reflect.reference.CtTypeReference;

import java.sql.Connection;
import java.sql.SQLException;

/** Facts about an explicit Java call or method reference, without executing the code. */
record JavaCallSite(int offset, int end, int line, int column, String usage, String mode, String resolution,
                    String receiverType, String target) {
    static JavaCallSite from(CtElement site, CtExecutableReference<?> ref, boolean methodReference) {
        var position = site.getPosition();
        if (!position.isValidPosition() || site.isImplicit()) {
            return null;
        }
        var declaration = declaration(ref);
        var targetExpression = site instanceof CtTargetedExpression<?, ?> targeted ? targeted.getTarget() : null;
        var receiver = targetExpression instanceof CtTypeAccess<?> typeAccess
                ? typeAccess.getAccessedType() : targetExpression == null ? null : targetExpression.getType();
        String resolution = declaration == null ? "UNRESOLVED"
                : declaration instanceof CtShadowable shadowable && shadowable.isShadow() ? "CLASSPATH" : "SOURCE";

        var signature = declaration == null ? ref : declaration.getReference();
        String target = signature == null || signature.getDeclaringType() == null
                ? null : SymbolResolver.extractFqn(signature);
        return new JavaCallSite(position.getSourceStart(), position.getSourceEnd(), position.getLine(), position.getColumn(),
                methodReference ? "METHOD_REFERENCE" : "INVOCATION",
                mode(ref, declaration, receiver, targetExpression instanceof CtSuperAccess<?>), resolution,
                receiver == null ? null : receiver.getQualifiedName(), target);
    }

    static CtExecutable<?> declaration(CtExecutableReference<?> reference) {
        if (reference == null) {
            return null;
        }
        try {
            return reference.getExecutableDeclaration();
        } catch (SpoonException | LinkageError unavailable) {
            // No-classpath models and unavailable optional binaries can leave a symbolic reference.
            return null;
        }
    }

    private static String mode(CtExecutableReference<?> reference, CtExecutable<?> declaration,
                               CtTypeReference<?> receiver, boolean superAccess) {
        if (reference != null && reference.isConstructor()) {
            return "CONSTRUCTOR";
        }
        if (superAccess) {
            return "SUPER";
        }
        if (!(declaration instanceof CtMethod<?> method)) {
            return "UNRESOLVED";
        }
        if (method.isStatic()) {
            return "STATIC";
        }
        if (method.isPrivate()) {
            return "PRIVATE";
        }
        if (method.isFinal()) {
            return "FINAL_INSTANCE";
        }
        try {
            var qualifyingType = receiver == null ? null : receiver.getTypeDeclaration();
            if (qualifyingType != null) {
                return qualifyingType.isInterface() ? "INTERFACE" : "VIRTUAL";
            }
        } catch (SpoonException | LinkageError unavailable) {
            // The method definition may be known even when the receiver type is unavailable.
        }
        return "INSTANCE";
    }

    void insert(Connection connection, long source) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT OR IGNORE INTO java_call_sites
                    (source_symbol, source_offset, source_end, line, column_number, usage, mode, resolution, receiver_type, target)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setLong(1, source);
            statement.setInt(2, offset);
            statement.setInt(3, end);
            statement.setInt(4, line);
            statement.setInt(5, column);
            statement.setString(6, usage);
            statement.setString(7, mode);
            statement.setString(8, resolution);
            statement.setString(9, receiverType);
            statement.setString(10, target);
            statement.executeUpdate();
        }
    }
}

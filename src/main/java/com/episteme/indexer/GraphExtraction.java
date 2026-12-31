package com.episteme.indexer;

import spoon.SpoonException;
import spoon.reflect.code.CtAbstractInvocation;
import spoon.reflect.code.CtExecutableReferenceExpression;
import spoon.reflect.code.CtFieldAccess;
import spoon.reflect.code.CtFieldRead;
import spoon.reflect.code.CtFieldWrite;
import spoon.reflect.code.CtOperatorAssignment;
import spoon.reflect.code.CtUnaryOperator;
import spoon.reflect.declaration.CtConstructor;
import spoon.reflect.declaration.CtElement;
import spoon.reflect.declaration.CtExecutable;
import spoon.reflect.declaration.CtField;
import spoon.reflect.declaration.CtMethod;
import spoon.reflect.declaration.CtModifiable;
import spoon.reflect.declaration.CtNamedElement;
import spoon.reflect.declaration.CtRecord;
import spoon.reflect.declaration.CtShadowable;
import spoon.reflect.declaration.CtType;
import spoon.reflect.declaration.CtTypeParameter;
import spoon.reflect.reference.CtExecutableReference;
import spoon.reflect.reference.CtFieldReference;
import spoon.reflect.reference.CtReference;
import spoon.reflect.reference.CtTypeReference;
import spoon.reflect.visitor.CtScanner;

import java.sql.SQLException;
import java.util.Locale;

/** Single-pass extraction of declarations, contracts, and typed relationships. */
final class GraphExtraction extends CtScanner {
    private final GraphIndexWriter writer;
    private Long source;
    private Long sourceFile;

    GraphExtraction(GraphIndexWriter writer) {
        this.writer = writer;
    }

    @Override
    public void scan(CtElement element) {
        if (element instanceof CtShadowable shadowable && shadowable.isShadow()) {
            return;
        }
        Long previousSource = source;
        Long previousFile = sourceFile;
        try {
            switch (element) {
                // Type parameters erase to other types and do not own those declarations.
                case CtTypeParameter ignored -> { }
                case CtType<?> type -> visitType(type);
                case CtMethod<?> method -> visitExecutable(method, "METHOD");
                case CtConstructor<?> constructor -> visitExecutable(constructor, "CONSTRUCTOR");
                case CtField<?> field -> declare(field, "FIELD");
                case CtAbstractInvocation<?> invocation -> {
                    if (!invocation.isImplicit()) {
                        edge(invocation.getExecutable(), "CALLS");
                        callSite(invocation, invocation.getExecutable(), false);
                    }
                }
                case CtExecutableReferenceExpression<?, ?> reference -> {
                    edge(reference.getExecutable(), "REFERENCES_METHOD");
                    callSite(reference, reference.getExecutable(), true);
                }
                case CtFieldRead<?> read -> fieldEdge(read, "READS");
                case CtFieldWrite<?> write -> visitWrite(write);
                case null, default -> { }
            }
            super.scan(element);
        } catch (SQLException failure) {
            throw new WriteFailure(failure);
        } finally {
            source = previousSource;
            sourceFile = previousFile;
        }
    }

    private void visitType(CtType<?> type) throws SQLException {
        String kind;
        if (type instanceof CtRecord) {
            kind = "RECORD";
        } else if (type.isAnnotationType()) {
            kind = "ANNOTATION";
        } else if (type.isInterface()) {
            kind = "INTERFACE";
        } else if (type.isEnum()) {
            kind = "ENUM";
        } else {
            kind = "CLASS";
        }
        declare(type, kind);
        edge(type.getSuperclass(), "EXTENDS");
        for (var parent : type.getSuperInterfaces()) {
            edge(parent, type.isInterface() ? "EXTENDS" : "IMPLEMENTS");
        }
    }

    private void visitExecutable(CtExecutable<?> executable, String kind) throws SQLException {
        declare(executable, kind);
        if (source == null || sourceFile == null) {
            return;
        }
        var parameters = executable.getParameters().stream()
                .map(parameter -> new Parameter(parameter.getSimpleName(), qualifiedName(parameter.getType())))
                .toList();
        var annotations = executable.getAnnotations().stream().map(Object::toString).toList();
        var modifiers = ((CtModifiable) executable).getModifiers().stream()
                .map(modifier -> modifier.name().toLowerCase(Locale.ROOT)).sorted().toList();
        String javadoc = executable.getDocComment();
        writer.contract(source, executable instanceof CtConstructor<?> ? null : qualifiedName(executable.getType()),
                parameters, annotations, modifiers, javadoc == null || javadoc.isBlank() ? null : javadoc);

        if (executable instanceof CtMethod<?> method) {
            for (var parent : JavaOverrides.ancestors(method)) {
                if (!SymbolResolver.extractFqn(method.getReference()).equals(SymbolResolver.extractFqn(parent.getReference()))) {
                    edge(parent.getReference(), "OVERRIDES");
                }
            }
        }
    }

    private void declare(CtNamedElement declaration, String kind) throws SQLException {
        var position = declaration.getPosition();
        var path = position.isValidPosition() && position.getFile() != null
                ? position.getFile().toPath().toAbsolutePath().normalize() : null;
        if (path != null) {
            sourceFile = writer.fileId(path.toString());
        }
        if (sourceFile != null) {
            String name = declaration instanceof CtConstructor<?> constructor
                    ? constructor.getDeclaringType().getSimpleName() : declaration.getSimpleName();
            source = writer.symbol(SymbolResolver.extractFqn(declaration.getReference()), name, kind, sourceFile);
            if (path != null && !declaration.isImplicit()) {
                writer.sourceSpan(source, path, position.getSourceStart(), position.getSourceEnd() + 1,
                        position.getLine(), position.getEndLine());
            }
        } else {
            source = null;
        }
    }

    private void visitWrite(CtFieldWrite<?> write) throws SQLException {
        fieldEdge(write, "WRITES");
        if (write.getParent() instanceof CtOperatorAssignment<?, ?> assignment && assignment.getAssigned() == write) {
            fieldEdge(write, "READS");
        } else if (write.getParent() instanceof CtUnaryOperator<?> unary) {
            switch (unary.getKind()) {
                case PREINC, PREDEC, POSTINC, POSTDEC -> fieldEdge(write, "READS");
                default -> { }
            }
        }
    }

    private void fieldEdge(CtFieldAccess<?> access, String kind) throws SQLException {
        var field = access.getVariable();
        if (source != null && field != null && field.getDeclaringType() == null && access.getTarget() != null
                && access.getTarget().getType() != null) {
            String owner = SymbolResolver.extractFqn(access.getTarget().getType());
            String name = field.getSimpleName();
            long target = writer.symbol(owner + "#" + name, name, "FIELD", null);
            writer.edge(source, target, kind);
        } else {
            edge(field, kind);
        }
    }

    private void edge(CtReference target, String kind) throws SQLException {
        if (source == null || target == null) {
            return;
        }
        String symbolKind;
        String name = target.getSimpleName();
        if (target instanceof CtExecutableReference<?> executable) {
            symbolKind = executable.isConstructor() ? "CONSTRUCTOR" : "METHOD";
            if (executable.getDeclaringType() == null) {
                return;
            }
            if (executable.isConstructor()) {
                name = executable.getDeclaringType().getSimpleName();
            }
            var declaration = JavaCallSite.declaration(executable);
            if (declaration != null) {
                target = declaration.getReference();
            }
        } else if (target instanceof CtFieldReference<?> field) {
            if (field.getDeclaringType() == null) {
                return;
            }
            symbolKind = "FIELD";
            try {
                var declaration = field.getFieldDeclaration();
                if (declaration != null) {
                    target = declaration.getReference();
                }
            } catch (SpoonException | LinkageError unavailable) {
                // Retain the symbolic field reference when the declaring binary is unavailable.
            }
        } else if (target instanceof CtTypeReference<?> type && !type.isPrimitive()) {
            symbolKind = "TYPE";
        } else {
            return;
        }
        long targetId = writer.symbol(SymbolResolver.extractFqn(target), name, symbolKind, null);
        writer.edge(source, targetId, kind);
    }

    private void callSite(CtElement element, CtExecutableReference<?> reference, boolean methodReference)
            throws SQLException {
        if (source != null) {
            var site = JavaCallSite.from(element, reference, methodReference);
            if (site != null) {
                writer.callSite(source, site);
            }
        }
    }

    private String qualifiedName(CtTypeReference<?> type) {
        return type == null ? null : type.toString();
    }

    record Parameter(String name, String type) { }

    static final class WriteFailure extends RuntimeException {
        final SQLException sqlFailure;

        WriteFailure(SQLException failure) {
            super(failure);
            this.sqlFailure = failure;
        }
    }
}

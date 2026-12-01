package pl.demo.ice.rewrite.components;

import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.ScanningRecipe;
import org.openrewrite.Tree;
import org.openrewrite.TreeVisitor;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.JavaTemplate;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.TypeUtils;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Adapts Java callbacks referenced by the ICEfaces panelTabSet method binding. */
public final class MigrateTabChangeMethod extends ScanningRecipe<MigrateTabChangeMethod.Index> {
    private static final String LEGACY = "com.icesoft.faces.component.paneltabset.TabChangeEvent";
    private static final String TARGET = "org.primefaces.event.TabChangeEvent";
    private static final Pattern EXPRESSION = Pattern.compile("#\\{\\s*([\\w$]+)\\.([\\w$]+)\\s*}");

    @Override public String getDisplayName() { return "Migrate ICEfaces tab change callback methods"; }
    @Override public String getDescription() { return "Adapts source methods bound to tab change events and rejects unsupported event uses."; }
    @Override public Index getInitialValue(ExecutionContext ctx) { return new Index(); }

    @Override
    public TreeVisitor<?, ExecutionContext> getScanner(Index index) {
        XmlIsoVisitor<ExecutionContext> xml = new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                if ("ice:panelTabSet".equals(tag.getName())) {
                    String expression = attribute(tag, "tabChangeListener");
                    if (expression != null) index.expressions.add(expression);
                }
                collectBeanBinding(index.bindings, tag, getCursor());
                return super.visitTag(tag, ctx);
            }
        };
        JavaIsoVisitor<ExecutionContext> java = new JavaIsoVisitor<>() {
            @Override
            public J.CompilationUnit visitCompilationUnit(J.CompilationUnit cu, ExecutionContext ctx) {
                String pkg = cu.getPackageDeclaration() == null ? ""
                        : cu.getPackageDeclaration().getExpression().printTrimmed(getCursor()) + ".";
                boolean imported = cu.getImports().stream().anyMatch(imp -> LEGACY.equals(imp.getTypeName())
                        || "com.icesoft.faces.component.paneltabset.*".equals(imp.getQualid().printTrimmed(getCursor())));
                for (J.ClassDeclaration cls : cu.getClasses()) {
                    String type = pkg + cls.getSimpleName();
                    for (var member : cls.getBody().getStatements()) {
                        if (member instanceof J.MethodDeclaration method
                                && method.getParameters().size() == 1
                                && method.getParameters().getFirst() instanceof J.VariableDeclarations parameter
                                && parameter.getTypeExpression() != null) {
                            String sourceType = parameter.getTypeExpression().printTrimmed(getCursor());
                            boolean legacy = TypeUtils.isOfClassType(parameter.getType(), LEGACY)
                                    || LEGACY.equals(sourceType) || (imported && "TabChangeEvent".equals(sourceType));
                            boolean migrated = TypeUtils.isOfClassType(parameter.getType(), TARGET)
                                    || sourceType.equals(TARGET + "<?>");
                            if (legacy || migrated) {
                                index.methods.computeIfAbsent(new MethodKey(type, method.getSimpleName()), key -> new ArrayList<>())
                                        .add(new Candidate(method, parameter, legacy));
                            }
                        }
                    }
                }
                return cu;
            }
        };
        return new TreeVisitor<Tree, ExecutionContext>() {
            @Override
            public Tree visit(Tree tree, ExecutionContext ctx) {
                if (tree instanceof Xml.Document) return xml.visit(tree, ctx);
                if (tree instanceof J.CompilationUnit) return java.visit(tree, ctx);
                return tree;
            }
        };
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor(Index index) {
        Map<UUID, String> changes = new LinkedHashMap<>();
        for (String expression : index.expressions) {
            var match = EXPRESSION.matcher(expression);
            if (!match.matches()) throw unsupported(expression, "expected #{bean.method}");
            Set<String> classes = index.bindings.getOrDefault(match.group(1), Set.of());
            if (classes.size() != 1) throw unsupported(expression, "expected one Spring or JSF bean class");
            var methods = index.methods.getOrDefault(new MethodKey(classes.iterator().next(), match.group(2)), List.of());
            if (methods.size() != 1) throw unsupported(expression, "expected one tab change callback in the Java sources");
            Candidate candidate = methods.getFirst();
            if (!candidate.legacy()) continue;
            J.MethodDeclaration method = candidate.method();
            if (method.getBody() == null || !method.hasModifier(J.Modifier.Type.Public)
                    || method.hasModifier(J.Modifier.Type.Static) || !method.getLeadingAnnotations().isEmpty()
                    || !"void".equals(method.getReturnTypeExpression().printTrimmed())) {
                throw unsupported(expression, "expected a public void instance callback without method annotations");
            }
            J.VariableDeclarations parameter = candidate.parameter();
            if (!parameter.getLeadingAnnotations().isEmpty() || !parameter.getModifiers().isEmpty()) {
                throw unsupported(expression, "callback parameter has annotations or modifiers");
            }
            String name = parameter.getVariables().getFirst().getSimpleName();
            validateEventUses(method.getBody(), name, expression);
            changes.put(method.getId(), name);
        }
        if (changes.isEmpty()) return TreeVisitor.noop();
        return new JavaIsoVisitor<ExecutionContext>() {
            @Override
            public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration method, ExecutionContext ctx) {
                String name = changes.get(method.getId());
                if (name == null) return super.visitMethodDeclaration(method, ctx);
                J.Block body = (J.Block) new JavaIsoVisitor<ExecutionContext>() {
                    @Override
                    public J.MethodInvocation visitMethodInvocation(J.MethodInvocation invocation, ExecutionContext context) {
                        J.MethodInvocation result = super.visitMethodInvocation(invocation, context);
                        if (result.getSelect() instanceof J.Identifier identifier && identifier.getSimpleName().equals(name)) {
                            return result.withName(result.getName().withSimpleName("getIndex"));
                        }
                        return result;
                    }
                }.visit(method.getBody(), ctx);
                J.MethodDeclaration updated = method.withBody(body);
                maybeRemoveImport(LEGACY);
                return JavaTemplate.builder(TARGET + "<?> " + name).build()
                        .apply(updateCursor(updated), updated.getCoordinates().replaceParameters());
            }
        };
    }

    private static void validateEventUses(J.Block body, String parameter, String expression) {
        new JavaIsoVisitor<ExecutionContext>() {
            @Override
            public J.Identifier visitIdentifier(J.Identifier identifier, ExecutionContext ctx) {
                if (parameter.equals(identifier.getSimpleName())) {
                    Object parent = getCursor().getParentTreeCursor().getValue();
                    if (!(parent instanceof J.MethodInvocation invocation)
                            || invocation.getSelect() != identifier
                            || !"getNewTabIndex".equals(invocation.getSimpleName())
                            || invocation.getArguments().stream().anyMatch(argument -> !(argument instanceof J.Empty))) {
                        throw unsupported(expression, "only calls to the event's getNewTabIndex() can be migrated automatically");
                    }
                }
                return identifier;
            }
        }.visit(body, new org.openrewrite.InMemoryExecutionContext());
    }

    static void collectBeanBinding(Map<String, Set<String>> bindings, Xml.Tag tag, Cursor cursor) {
        if ("bean".equals(localName(tag.getName()))
                && "http://www.springframework.org/schema/beans".equals(namespace(tag, cursor))) {
            String id = attribute(tag, "id");
            String type = attribute(tag, "class");
            if (id != null && type != null) bindings.computeIfAbsent(id, key -> new LinkedHashSet<>()).add(type);
        } else if ("managed-bean".equals(localName(tag.getName()))
                && "faces-config".equals(localName(cursor.firstEnclosingOrThrow(Xml.Document.class).getRoot().getName()))) {
            String id = childValue(tag, "managed-bean-name");
            String type = childValue(tag, "managed-bean-class");
            if (id != null && type != null) bindings.computeIfAbsent(id, key -> new LinkedHashSet<>()).add(type);
        }
    }

    private static String localName(String name) {
        return name.substring(name.indexOf(':') + 1);
    }

    static String attribute(Xml.Tag tag, String name) {
        return tag.getAttributes().stream().filter(attr -> name.equals(attr.getKeyAsString()))
                .findFirst().map(Xml.Attribute::getValueAsString).orElse(null);
    }

    private static String namespace(Xml.Tag tag, Cursor cursor) {
        int colon = tag.getName().indexOf(':');
        String name = colon < 0 ? "xmlns" : "xmlns:" + tag.getName().substring(0, colon);
        for (Cursor scope = cursor; scope != null; scope = scope.getParent()) {
            if (scope.getValue() instanceof Xml.Tag ancestor) {
                String binding = attribute(ancestor, name);
                if (binding != null) return binding;
            }
        }
        return null;
    }

    private static String childValue(Xml.Tag tag, String name) {
        return tag.getChildren().stream().filter(child -> name.equals(localName(child.getName())))
                .findFirst().flatMap(Xml.Tag::getValue).map(String::trim).orElse(null);
    }

    private static IllegalStateException unsupported(String expression, String reason) {
        return new IllegalStateException("Ręczna migracja tabChangeListener " + expression + ": " + reason
                + "; adapt the Java callback or defer tabChangeListener with tagsMigratedLater.");
    }

    public static final class Index {
        final Set<String> expressions = new LinkedHashSet<>();
        final Map<String, Set<String>> bindings = new LinkedHashMap<>();
        final Map<MethodKey, List<Candidate>> methods = new LinkedHashMap<>();
    }

    private record MethodKey(String type, String name) {}
    private record Candidate(J.MethodDeclaration method, J.VariableDeclarations parameter, boolean legacy) {}
}

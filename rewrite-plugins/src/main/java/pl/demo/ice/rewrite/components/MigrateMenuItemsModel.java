package pl.demo.ice.rewrite.components;

import org.openrewrite.ExecutionContext;
import org.openrewrite.ScanningRecipe;
import org.openrewrite.Tree;
import org.openrewrite.TreeVisitor;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.JavaTemplate;
import org.openrewrite.java.tree.Expression;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.Statement;
import org.openrewrite.java.tree.TypeUtils;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.beans.Introspector;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Adapts the source of a flat ICEfaces menu whose items are built in one private factory. */
public final class MigrateMenuItemsModel extends ScanningRecipe<MigrateMenuItemsModel.Index> {
    private static final String LEGACY = "com.icesoft.faces.component.menubar.MenuItem";
    private static final String ITEM = "org.primefaces.model.menu.DefaultMenuItem";
    private static final String MODEL = "org.primefaces.model.menu.MenuModel";
    private static final Pattern EXPRESSION = Pattern.compile("#\\{([A-Za-z_$][\\w$]*)\\.([A-Za-z_$][\\w$]*)}");
    private final Set<String> explicitAdapters;

    public MigrateMenuItemsModel(Set<String> explicitAdapters) {
        this.explicitAdapters = Set.copyOf(explicitAdapters);
    }

    @Override public String getDisplayName() { return "Migrate ICEfaces flat Java menu models"; }
    @Override public String getDescription() { return "Adapts source-backed flat menu getters to PrimeFaces MenuModel."; }
    @Override public Index getInitialValue(ExecutionContext ctx) { return new Index(); }

    @Override
    public TreeVisitor<?, ExecutionContext> getScanner(Index index) {
        XmlIsoVisitor<ExecutionContext> xml = new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                MigrateTabChangeMethod.collectBeanBinding(index.beans, tag, getCursor());
                if ("ice:menuItems".equals(tag.getName())) {
                    String value = MigrateTabChangeMethod.attribute(tag, "value");
                    if (value != null && !explicitAdapters.contains(value)) index.expressions.add(value);
                }
                return super.visitTag(tag, ctx);
            }
        };
        JavaIsoVisitor<ExecutionContext> java = new JavaIsoVisitor<>() {
            @Override
            public J.CompilationUnit visitCompilationUnit(J.CompilationUnit cu, ExecutionContext ctx) {
                String pkg = cu.getPackageDeclaration() == null ? ""
                        : cu.getPackageDeclaration().getExpression().printTrimmed(getCursor()) + ".";
                for (J.ClassDeclaration cls : cu.getClasses()) {
                    index.classes.computeIfAbsent(pkg + cls.getSimpleName(), key -> new ArrayList<>())
                            .add(new SourceClass(cu, cls));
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
        Map<UUID, Edit> edits = new LinkedHashMap<>();
        for (String expression : index.expressions) {
            var match = EXPRESSION.matcher(expression);
            require(match.matches(), expression, "expected #{bean.property}");
            Set<String> bindings = index.beans.getOrDefault(match.group(1), Set.of());
            require(bindings.size() == 1, expression, "expected one Spring or JSF bean class");
            var classes = index.classes.getOrDefault(bindings.iterator().next(), List.of());
            require(classes.size() == 1, expression, "expected the bean's Java source");
            String property = match.group(2);
            String getter = "get" + Character.toUpperCase(property.charAt(0)) + property.substring(1);
            require(Introspector.decapitalize(getter.substring(3)).equals(property), expression, "unsupported JavaBeans property name");
            adapt(classes.getFirst(), getter, expression, edits);
        }
        if (edits.isEmpty()) return TreeVisitor.noop();
        return new JavaIsoVisitor<ExecutionContext>() {
            @Override
            public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration method, ExecutionContext ctx) {
                Edit edit = edits.get(method.getId());
                if (edit == null) return super.visitMethodDeclaration(method, ctx);
                maybeRemoveImport(LEGACY);
                J.MethodDeclaration replacement = JavaTemplate.builder(edit.source()).contextSensitive().build()
                        .apply(getCursor(), method.getCoordinates().replace(), edit.arguments().toArray());
                return replacement.withPrefix(method.getPrefix());
            }
        };
    }

    private static void adapt(SourceClass source, String getterName, String expression, Map<UUID, Edit> edits) {
        J.MethodDeclaration getter = method(source, getterName, expression);
        if (getter.getReturnTypeExpression() != null
                && (TypeUtils.isOfClassType(getter.getReturnTypeExpression().getType(), MODEL)
                || MODEL.equals(getter.getReturnTypeExpression().printTrimmed()))) return;
        require(getter.hasModifier(J.Modifier.Type.Public) && !getter.hasModifier(J.Modifier.Type.Static)
                && arguments(getter.getParameters()).isEmpty() && plain(getter), expression,
                "expected a public zero-argument getter");
        require(getter.getReturnTypeExpression() instanceof J.ParameterizedType type
                && importedType(source, type.getClazz(), "java.util.List")
                && type.getTypeParameters().size() == 1
                && importedType(source, type.getTypeParameters().getFirst(), LEGACY),
                expression, "expected a List of ICEfaces MenuItem");
        var statements = getter.getBody().getStatements();
        J.Return returned = statements.size() == 1 && statements.getFirst() instanceof J.Return r ? r : null;
        J.MethodInvocation list = returned != null && returned.getExpression() instanceof J.MethodInvocation call ? call : null;
        require(list != null && (("asList".equals(list.getSimpleName()) && importedType(source, list.getSelect(), "java.util.Arrays"))
                        || ("of".equals(list.getSimpleName()) && importedType(source, list.getSelect(), "java.util.List"))),
                expression, "expected the getter to return Arrays.asList or List.of of factory calls");
        var args = arguments(list.getArguments());
        require(!args.isEmpty() && args.stream().allMatch(J.MethodInvocation.class::isInstance),
                expression, "expected a nonempty flat list of factory calls");
        var items = args.stream().map(J.MethodInvocation.class::cast).toList();
        String factoryName = items.getFirst().getSimpleName();
        J.MethodDeclaration factory = method(source, factoryName, expression);
        require(factory.hasModifier(J.Modifier.Type.Private) && !factory.hasModifier(J.Modifier.Type.Static)
                && plain(factory) && importedType(source, factory.getReturnTypeExpression(), LEGACY),
                expression, "expected a private factory returning an ICEfaces MenuItem");
        var parameters = factory.getParameters();
        require(parameters.size() == 3 || parameters.size() == 4, expression, "expected id, label, action and optional disabled factory parameters");
        List<String> names = new ArrayList<>();
        for (int i = 0; i < parameters.size(); i++) {
            require(parameters.get(i) instanceof J.VariableDeclarations, expression, "unsupported factory parameter");
            J.VariableDeclarations parameter = (J.VariableDeclarations) parameters.get(i);
            require(parameter.getVariables().size() == 1
                            && parameter.getLeadingAnnotations().isEmpty() && parameter.getModifiers().isEmpty()
                            && importedType(source, parameter.getTypeExpression(), i == 3 ? "boolean" : "java.lang.String"),
                    expression, "expected String id, label and action followed by optional boolean disabled");
            names.add(parameter.getVariables().getFirst().getSimpleName());
        }
        Set<UUID> calls = new LinkedHashSet<>();
        for (J.MethodInvocation item : items) {
            var arguments = arguments(item.getArguments());
            require(factoryName.equals(item.getSimpleName()) && item.getSelect() == null && arguments.size() == names.size()
                            && arguments.get(2) instanceof J.Literal action && action.getValue() instanceof String value
                            && EXPRESSION.matcher(value).matches(),
                    expression, "expected calls to one factory with literal #{bean.action} bindings");
            calls.add(item.getId());
        }
        String itemVariable = validateFactory(source, factory, names, expression);
        new JavaIsoVisitor<ExecutionContext>() {
            @Override public J.MethodInvocation visitMethodInvocation(J.MethodInvocation call, ExecutionContext ctx) {
                require(!factoryName.equals(call.getSimpleName()) || calls.contains(call.getId()),
                        expression, "the item factory is also used outside this menu getter");
                return super.visitMethodInvocation(call, ctx);
            }

            @Override public J.MemberReference visitMemberReference(J.MemberReference reference, ExecutionContext ctx) {
                require(!factoryName.equals(reference.getReference().getSimpleName()),
                        expression, "the item factory is used as a method reference");
                return super.visitMemberReference(reference, ctx);
            }
        }.visit(source.cls(), new org.openrewrite.InMemoryExecutionContext());

        String model = "menuModel";
        String originalGetter = getter.getBody().printTrimmed();
        while (Pattern.compile("\\b" + model + "\\b").matcher(originalGetter).find()) model += "_";
        StringBuilder body = new StringBuilder("public ").append(MODEL).append(' ').append(getterName).append("() {\n")
                .append("    var ").append(model).append(" = new org.primefaces.model.menu.DefaultMenuModel();\n");
        for (var item : items) {
            body.append("    ").append(model).append(".getElements().add(#{any()});\n");
        }
        edits.put(getter.getId(), new Edit(body.append("    return ").append(model).append(";\n}").toString(), items));
        List<String> parameterSource = parameters.stream().map(J::printTrimmed).toList();
        String disabled = names.size() == 4 ? itemVariable + ".setDisabled(" + names.get(3) + ");" : "";
        edits.put(factory.getId(), new Edit("""
                private %s %s(%s) {
                    var %s = new %s();
                    %s.setId(%s);
                    %s.setValue(%s);
                    %s.setCommand(%s);
                    %s
                    %s.setAjax(true);
                    %s.setProcess("@form");
                    %s.setUpdate("@form");
                    return %s;
                }
                """.formatted(ITEM, factoryName, String.join(", ", parameterSource),
                itemVariable, ITEM, itemVariable, names.get(0), itemVariable, names.get(1), itemVariable, names.get(2),
                disabled, itemVariable, itemVariable, itemVariable, itemVariable), List.of()));
    }

    private static String validateFactory(SourceClass source, J.MethodDeclaration factory, List<String> names, String expression) {
        List<Statement> statements = factory.getBody().getStatements();
        require(statements.size() == names.size() + 2
                        && statements.getFirst() instanceof J.VariableDeclarations,
                expression, "unsupported item factory body");
        var declaration = (J.VariableDeclarations) statements.getFirst();
        require(declaration.getVariables().size() == 1
                        && importedType(source, declaration.getTypeExpression(), LEGACY)
                        && declaration.getVariables().getFirst().getInitializer() instanceof J.NewClass create
                        && create.getBody() == null && create.getEnclosing() == null
                        && importedType(source, create.getClazz(), LEGACY) && arguments(create.getArguments()).isEmpty(),
                expression, "expected construction of an ordinary ICEfaces MenuItem");
        String variable = declaration.getVariables().getFirst().getSimpleName();
        require(statements.getLast() instanceof J.Return returned && named(returned.getExpression(), variable),
                expression, "expected the factory to return the same MenuItem");
        Set<String> setters = new LinkedHashSet<>();
        for (Statement statement : statements.subList(1, statements.size() - 1)) {
            require(statement instanceof J.MethodInvocation, expression, "unsupported item factory statement");
            var call = (J.MethodInvocation) statement;
            String name = call.getSimpleName();
            var args = arguments(call.getArguments());
            require(named(call.getSelect(), variable) && args.size() == 1 && setters.add(name),
                    expression, "expected one call per supported setter on the item");
            boolean known = switch (name) {
                case "setId" -> named(args.getFirst(), names.get(0));
                case "setValue" -> named(args.getFirst(), names.get(1));
                case "setAction" -> binding(source, args.getFirst(), names.get(2));
                case "setDisabled" -> names.size() == 4 && named(args.getFirst(), names.get(3));
                default -> false;
            };
            require(known, expression, "unsupported item setter or argument: " + name);
        }
        return variable;
    }

    private static boolean binding(SourceClass source, J argument, String parameter) {
        return argument instanceof J.MethodInvocation method
                && "createMethodBinding".equals(method.getSimpleName()) && method.getArguments().size() == 2
                && named(method.getArguments().getFirst(), parameter)
                && method.getArguments().getLast() instanceof J.Literal empty && empty.getValue() == null
                && method.getSelect() instanceof J.MethodInvocation application
                && "getApplication".equals(application.getSimpleName()) && arguments(application.getArguments()).isEmpty()
                && application.getSelect() instanceof J.MethodInvocation context
                && "getCurrentInstance".equals(context.getSimpleName()) && arguments(context.getArguments()).isEmpty()
                && (importedType(source, context.getSelect(), "javax.faces.context.FacesContext")
                    || importedType(source, context.getSelect(), "jakarta.faces.context.FacesContext"));
    }

    private static boolean importedType(SourceClass source, J expression, String type) {
        if (expression == null) return false;
        String printed = expression.printTrimmed();
        if (type.equals(printed)) return true;
        String simple = type.substring(type.lastIndexOf('.') + 1);
        return simple.equals(printed) && (type.startsWith("java.lang.")
                || source.cu().getImports().stream().anyMatch(imp -> type.equals(imp.getTypeName())));
    }

    private static boolean plain(J.MethodDeclaration method) {
        return method.getBody() != null && method.getLeadingAnnotations().isEmpty()
                && method.getTypeParameters() == null && method.getThrows() == null;
    }

    private static boolean named(Expression expression, String name) {
        return expression instanceof J.Identifier identifier && name.equals(identifier.getSimpleName());
    }

    private static <T extends J> List<T> arguments(List<T> args) {
        return args.stream().filter(arg -> !(arg instanceof J.Empty)).toList();
    }

    private static J.MethodDeclaration method(SourceClass source, String name, String expression) {
        var methods = source.cls().getBody().getStatements().stream().filter(J.MethodDeclaration.class::isInstance)
                .map(J.MethodDeclaration.class::cast).filter(method -> name.equals(method.getSimpleName())).toList();
        require(methods.size() == 1, expression, "expected one non-overloaded method named " + name);
        return methods.getFirst();
    }

    private static void require(boolean valid, String expression, String reason) {
        if (!valid) throw new IllegalStateException("Ręczna migracja <ice:menuItems> " + expression + ": " + reason
                + "; provide an adapter in menuItemsModels or defer menuItems with tagsMigratedLater.");
    }

    public static final class Index {
        final Set<String> expressions = new LinkedHashSet<>();
        final Map<String, Set<String>> beans = new LinkedHashMap<>();
        final Map<String, List<SourceClass>> classes = new LinkedHashMap<>();
    }

    private record SourceClass(J.CompilationUnit cu, J.ClassDeclaration cls) {}
    private record Edit(String source, List<J.MethodInvocation> arguments) {}
}

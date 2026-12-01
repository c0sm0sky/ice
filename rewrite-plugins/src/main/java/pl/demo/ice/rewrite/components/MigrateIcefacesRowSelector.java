package pl.demo.ice.rewrite.components;

import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.ScanningRecipe;
import org.openrewrite.Tree;
import org.openrewrite.TreeVisitor;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.JavaTemplate;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.Statement;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Content;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Automatically migrates the default ICEfaces single rowSelector to PrimeFaces table selection. */
public final class MigrateIcefacesRowSelector extends ScanningRecipe<MigrateIcefacesRowSelector.Index> {
    private static final Pattern VALUE_EXPRESSION = Pattern.compile("#\\{\\s*([\\w$]+)\\.([\\w$]+)\\s*}");
    private static final Pattern METHOD_EXPRESSION = Pattern.compile("#\\{\\s*([\\w$]+)\\.([\\w$]+)\\s*}");
    private static final Pattern BEAN_VALUE = Pattern.compile("#\\{\\s*([\\w$]+)\\.[\\w$]+");
    private static final Pattern COLLECTION_ELEMENT = Pattern.compile("<\\s*(?:\\?\\s+extends\\s+)?([\\w$.]+)\\s*>");
    private static final List<String> CONVENTIONAL_KEYS = List.of("id", "key", "uuid", "login");

    @Override
    public Index getInitialValue(ExecutionContext ctx) {
        return new Index();
    }

    @Override
    public String getDisplayName() {
        return "Migrate ICEfaces rowSelector automatically";
    }

    @Override
    public String getDescription() {
        return "Finds rowSelector tables, their Spring-backed model and row type, then generates PrimeFaces selection support. "
                + "A stable row key is resolved from @Id or common key property names; ambiguous models fail explicitly.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getScanner(Index index) {
        XmlIsoVisitor<ExecutionContext> xmlScanner = new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag updated = super.visitTag(tag, ctx);
                if ("bean".equals(localName(updated.getName()))) {
                    String id = attribute(updated, "id");
                    String className = attribute(updated, "class");
                    if (id != null && className != null) index.beanClasses.put(id, className);
                }
                String id = attribute(updated, "id");
                if (!blank(id) && "outputText".equals(localName(updated.getName()))) {
                    String expression = selectedRowExpression(attribute(updated, "value"));
                    if (expression != null) index.selectionOutputIds
                            .computeIfAbsent(expression, ignored -> new LinkedHashSet<>()).add(id);
                } else if (!blank(id) && "panelGroup".equals(localName(updated.getName()))) {
                    for (String expression : selectedRowExpressions(updated)) {
                        index.selectionPanelIds.computeIfAbsent(expression, ignored -> new LinkedHashSet<>()).add(id);
                    }
                }
                if (!"dataTable".equals(localName(updated.getName()))) return updated;
                List<Xml.Tag> selectors = new ArrayList<>();
                collectSelectors(updated, selectors, true);
                if (selectors.isEmpty()) return updated;
                Matcher value = VALUE_EXPRESSION.matcher(nullToEmpty(attribute(updated, "value")));
                if (!value.matches()) {
                    index.tables.add(TableBinding.invalid(attribute(updated, "id"),
                            "value musi wskazywać kolekcję w formie #{bean.property}"));
                    return updated;
                }
                index.tables.add(new TableBinding(
                        attribute(updated, "id"), value.group(1), value.group(2), attribute(updated, "var"), selectors,
                        null));
                return updated;
            }

        };

        JavaIsoVisitor<ExecutionContext> javaScanner = new JavaIsoVisitor<>() {
            private String packageName = "";
            private Map<String, String> imports = Map.of();

            @Override
            public J.CompilationUnit visitCompilationUnit(J.CompilationUnit cu, ExecutionContext ctx) {
                packageName = cu.getPackageDeclaration() == null ? ""
                        : cu.getPackageDeclaration().getExpression().printTrimmed(getCursor());
                Map<String, String> knownImports = new LinkedHashMap<>();
                for (J.Import anImport : cu.getImports()) {
                    String name = anImport.getQualid().printTrimmed(getCursor());
                    if (!name.endsWith(".*")) knownImports.put(simpleName(name), name);
                }
                imports = knownImports;
                return super.visitCompilationUnit(cu, ctx);
            }

            @Override
            public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration declaration, ExecutionContext ctx) {
                ClassInfo info = new ClassInfo(qualify(packageName, declaration.getSimpleName()));
                for (Statement statement : declaration.getBody().getStatements()) {
                    if (statement instanceof J.MethodDeclaration method) {
                        if (looksLikeRowSelectionListener(method, getCursor())) {
                            info.listenerMethods.computeIfAbsent(method.getSimpleName(), ignored -> new ArrayList<>())
                                    .add(analyzeListener(method, ctx));
                        }
                        String property = getterProperty(method.getSimpleName());
                        if (property != null && method.getReturnTypeExpression() != null) {
                            String returnType = method.getReturnTypeExpression().printTrimmed(getCursor());
                            info.getters.put(property, resolveCollectionType(returnType, packageName, imports));
                            if (hasId(method.getLeadingAnnotations(), getCursor())) info.idProperties.add(property);
                        }
                    } else if (statement instanceof J.VariableDeclarations field) {
                        boolean id = hasId(field.getLeadingAnnotations(), getCursor());
                        for (J.VariableDeclarations.NamedVariable variable : field.getVariables()) {
                            info.fields.add(variable.getSimpleName());
                            if (id) info.idProperties.add(variable.getSimpleName());
                        }
                    }
                }
                index.classes.put(info.name, info);
                return super.visitClassDeclaration(declaration, ctx);
            }
        };
        return dispatch(xmlScanner, javaScanner);
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor(Index index) {
        List<ResolvedTable> resolved = resolveTables(index);
        XmlIsoVisitor<ExecutionContext> xmlVisitor = new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                if ("dataTable".equals(localName(tag.getName()))) {
                    List<Xml.Tag> selectors = new ArrayList<>();
                    collectSelectors(tag, selectors, true);
                    if (!selectors.isEmpty()) {
                        ResolvedTable model = findResolved(index, resolved, tag, selectors.size());
                        validateSelector(index, model, selectors.getFirst());
                        String immediate = attribute(selectors.getFirst(), "immediate");
                        if (blank(immediate)) immediate = "true";
                        Xml.Tag migrated = removeSelectors(tag, true);
                        migrated = withAttribute(migrated, "selectionMode", "single");
                        migrated = withAttribute(migrated, "selection", model.selectionExpression);
                        migrated = withAttribute(migrated, "rowKey", "#{" + model.binding.rowVariable + "." + model.rowKey + "}");
                        Set<String> updateTargets = selectionUpdateTargets(index, "#{" + model.binding.bean + "}");
                        migrated = withAjaxEvent(migrated, "rowSelect", immediate, updateTargets);
                        migrated = withAjaxEvent(migrated, "rowUnselect", immediate, updateTargets);
                        return super.visitTag(migrated, ctx);
                    }
                }
                Xml.Tag updated = super.visitTag(tag, ctx);
                if ("rowSelector".equals(localName(updated.getName()))) {
                    throw migrationError("ice:rowSelector musi znajdować się w p:dataTable z rozpoznawalnym value");
                }
                return updated;
            }
        };

        JavaIsoVisitor<ExecutionContext> javaVisitor = new JavaIsoVisitor<>() {
            @Override
            public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration declaration, ExecutionContext ctx) {
                J.ClassDeclaration updated = super.visitClassDeclaration(declaration, ctx);
                String className = qualify(packageName(getCursor()), updated.getSimpleName());
                StringBuilder additions = new StringBuilder();
                Set<String> addedMembers = new LinkedHashSet<>();
                for (ResolvedTable model : resolved) {
                    if (!model.beanClass.equals(className)) continue;
                    appendSelectionMembers(updated, model, additions, addedMembers);
                }
                if (additions.isEmpty()) return updated;
                return (J.ClassDeclaration) JavaTemplate.builder(additions.toString())
                        .contextSensitive().build().apply(getCursor(), updated.getBody().getCoordinates().lastStatement());
            }
        };
        return dispatch(xmlVisitor, javaVisitor);
    }

    private static List<ResolvedTable> resolveTables(Index index) {
        List<ResolvedTable> result = new ArrayList<>();
        for (TableBinding table : index.tables) {
            if (table.error != null) throw migrationError(table.error + tableSuffix(table.id));
            if (table.selectors.size() != 1) {
                throw migrationError("tabela '" + table.id + "' musi zawierać dokładnie jeden ice:rowSelector; znaleziono "
                        + table.selectors.size());
            }
            if (blank(table.rowVariable)) throw migrationError("tabela '" + table.id + "' wymaga statycznego atrybutu var");
            String beanClass = index.beanClasses.get(table.bean);
            if (beanClass == null) beanClass = inferBeanClass(index, table.bean);
            if (beanClass == null) throw migrationError("nie znaleziono klasy Spring beana '" + table.bean
                    + "'; zadeklaruj bean w applicationContext albo użyj konwencji nazwy klasy");
            ClassInfo bean = index.classes.get(beanClass);
            if (bean == null) throw migrationError("nie znaleziono kodu Java dla beana '" + table.bean + "' (" + beanClass + ")");
            String collectionGetter = capitalize(table.collection);
            String collectionType = bean.getters.get(table.collection);
            if (collectionType == null) throw migrationError("bean '" + table.bean + "' nie ma gettera get"
                    + collectionGetter + "() dla tabeli '" + table.id + "'");
            Matcher element = COLLECTION_ELEMENT.matcher(collectionType);
            if (!element.find()) throw migrationError("getter get" + collectionGetter
                    + "() musi zwracać kolekcję z określonym typem elementu, np. List<User>");
            String rowType = resolveTypeReference(element.group(1), beanClass, index);
            ClassInfo row = index.classes.get(rowType);
            if (row == null) throw migrationError("nie znaleziono klasy wiersza " + rowType
                    + "; wymagany jest kod źródłowy modelu, aby wykryć stabilny klucz");
            String rowKey = inferRowKey(row, table.id);
            String selectionProperty = table.collection + "SelectedRow";
            result.add(new ResolvedTable(table, beanClass, rowType, rowKey, selectionProperty,
                    "#{" + table.bean + "." + selectionProperty + "}"));
        }
        return result;
    }

    private static String inferBeanClass(Index index, String beanId) {
        List<String> candidates = index.classes.values().stream()
                .filter(info -> java.beans.Introspector.decapitalize(simpleName(info.name)).equals(beanId))
                .map(info -> info.name).toList();
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    private static String resolveTypeReference(String type, String beanClass, Index index) {
        if (type.contains(".")) return type;
        String packageName = packageName(beanClass);
        String samePackage = qualify(packageName, type);
        if (index.classes.containsKey(samePackage)) return samePackage;
        List<String> candidates = index.classes.keySet().stream().filter(name -> simpleName(name).equals(type)).toList();
        return candidates.size() == 1 ? candidates.getFirst() : samePackage;
    }

    private static String inferRowKey(ClassInfo row, String tableId) {
        if (row.idProperties.size() == 1) return row.idProperties.iterator().next();
        if (row.idProperties.size() > 1) throw migrationError("model " + row.name
                + " ma wiele właściwości @Id; wskaż jeden klucz w modelu");
        for (String candidate : CONVENTIONAL_KEYS) {
            if (row.getters.containsKey(candidate) || row.fields.contains(candidate)) return candidate;
        }
        throw migrationError("nie można wywnioskować stabilnego klucza dla modelu " + row.name
                + tableSuffix(tableId) + "; dodaj @Id do właściwości albo nazwij ją id, key, uuid lub login");
    }

    private static ResolvedTable findResolved(Index index, List<ResolvedTable> resolved, Xml.Tag tag, int selectorCount) {
        if (selectorCount != 1) throw migrationError("tabela '" + attribute(tag, "id")
                + "' musi zawierać dokładnie jeden ice:rowSelector; znaleziono " + selectorCount);
        Matcher value = VALUE_EXPRESSION.matcher(nullToEmpty(attribute(tag, "value")));
        if (!value.matches()) throw migrationError("value tabeli musi mieć formę #{bean.collection}");
        String bean = value.group(1), property = value.group(2), variable = attribute(tag, "var"), id = attribute(tag, "id");
        return resolved.stream().filter(model -> same(model.binding, id, bean, property, variable))
                .findFirst().orElseThrow(() -> migrationError("nie udało się dopasować modelu zaznaczenia do tabeli '" + id + "'"));
    }

    private static boolean same(TableBinding binding, String id, String bean, String property, String variable) {
        return equal(binding.id, id) && equal(binding.bean, bean) && equal(binding.collection, property)
                && equal(binding.rowVariable, variable);
    }

    private static void validateSelector(Index index, ResolvedTable model, Xml.Tag selector) {
        TableBinding binding = model.binding;
        for (Xml.Attribute attr : selector.getAttributes()) {
            String name = localName(attr.getKeyAsString());
            if ("selectionListener".equals(name)) {
                if (blank(attr.getValueAsString()) || isSelectionMirror(index, binding, model.selectionProperty,
                        attr.getValueAsString())) continue;
                throw migrationError("selectionListener musi wyłącznie synchronizować właściwość '"
                        + model.selectionProperty + "'; listener z dodatkową logiką wymaga jawnej migracji"
                        + tableSuffix(binding.id));
            }
            if (!Set.of("id", "multiple", "immediate").contains(name)) {
                throw migrationError("atrybut ice:rowSelector '" + name + "' nie jest obsługiwany; "
                        + "ta recepta obsługuje domyślny wybór jednego wiersza"
                        + tableSuffix(binding.id));
            }
        }
        if ("true".equalsIgnoreCase(attribute(selector, "multiple"))) {
            throw migrationError("multiple=true wymaga modelu wielokrotnego zaznaczenia i nie jest obsługiwane" + tableSuffix(binding.id));
        }
        String immediate = attribute(selector, "immediate");
        if (immediate != null && !Set.of("true", "false").contains(immediate.toLowerCase())) {
            throw migrationError("immediate musi mieć statyczną wartość true albo false" + tableSuffix(binding.id));
        }
    }

    private static boolean isSelectionMirror(Index index, TableBinding table, String selectionProperty,
                                             String listenerExpression) {
        Matcher listener = METHOD_EXPRESSION.matcher(listenerExpression);
        if (!listener.matches() || !table.bean.equals(listener.group(1))) return false;
        String className = index.beanClasses.get(table.bean);
        if (className == null) className = inferBeanClass(index, table.bean);
        ClassInfo bean = className == null ? null : index.classes.get(className);
        if (bean == null) return false;
        List<ListenerInfo> methods = bean.listenerMethods.get(listener.group(2));
        if (methods == null || methods.size() != 1) return false;
        ListenerInfo method = methods.getFirst();
        String collectionGetter = "get" + capitalize(table.collection);
        boolean eventAccess = method.body.contains("\"getRow\"") && method.body.contains("\"isSelected\"")
                && method.methodCalls.containsAll(List.of("getClass", "getMethod", "invoke"))
                || method.methodCalls.containsAll(List.of("getRow", "isSelected"));
        Set<String> allowedCalls = Set.of("getClass", "getMethod", "invoke", "intValue", "equals", "size", "get",
                "getRow", "isSelected", collectionGetter);
        return "void".equals(method.returnType) && method.parameterCount == 1 && eventAccess
                && method.methodCalls.contains(collectionGetter)
                && method.methodCalls.stream().allMatch(allowedCalls::contains)
                && method.assignmentTargets.equals(List.of(selectionProperty))
                && method.createdTypes.stream().allMatch(type -> type.endsWith("IllegalArgumentException"));
    }

    private static ListenerInfo analyzeListener(J.MethodDeclaration method, ExecutionContext ctx) {
        List<String> calls = new ArrayList<>();
        List<String> assignments = new ArrayList<>();
        List<String> createdTypes = new ArrayList<>();
        if (method.getBody() != null) {
            method.getBody().acceptJava(new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.MethodInvocation visitMethodInvocation(J.MethodInvocation invocation, ExecutionContext context) {
                    calls.add(invocation.getSimpleName());
                    return super.visitMethodInvocation(invocation, context);
                }

                @Override
                public J.Assignment visitAssignment(J.Assignment assignment, ExecutionContext context) {
                    assignments.add(expressionName(assignment.getVariable()));
                    return super.visitAssignment(assignment, context);
                }

                @Override
                public J.NewClass visitNewClass(J.NewClass newClass, ExecutionContext context) {
                    createdTypes.add(expressionName(newClass.getClazz()));
                    return super.visitNewClass(newClass, context);
                }
            }, ctx);
        }
        return new ListenerInfo(method.getParameters().size(), method.getReturnTypeExpression() == null ? ""
                : method.getReturnTypeExpression().printTrimmed(), calls, assignments, createdTypes,
                method.getBody() == null ? "" : method.getBody().printTrimmed());
    }

    private static String expressionName(J expression) {
        if (expression instanceof J.Identifier identifier) return identifier.getSimpleName();
        if (expression instanceof J.FieldAccess fieldAccess) return fieldAccess.getName().getSimpleName();
        return "";
    }

    private static boolean looksLikeRowSelectionListener(J.MethodDeclaration method, org.openrewrite.Cursor cursor) {
        if (method.getParameters().size() != 1 || method.getBody() == null
                || method.getReturnTypeExpression() == null
                || !"void".equals(method.getReturnTypeExpression().printTrimmed(cursor))) return false;
        String body = method.getBody().printTrimmed(cursor);
        return (body.contains("\"getRow\"") && body.contains("\"isSelected\""))
                || (body.contains(".getRow(") && body.contains(".isSelected("));
    }

    private static void appendSelectionMembers(J.ClassDeclaration declaration, ResolvedTable model,
                                               StringBuilder additions, Set<String> added) {
        String property = model.selectionProperty;
        String getter = "get" + capitalize(property), setter = "set" + capitalize(property);
        if (!hasField(declaration, property) && added.add(property)) {
            additions.append("private ").append(model.rowType).append(' ').append(property).append(";\n");
        }
        if (!hasMethod(declaration, getter) && added.add(getter)) {
            additions.append("public ").append(model.rowType).append(' ').append(getter)
                    .append("() { return ").append(property).append("; }\n");
        }
        if (!hasMethod(declaration, setter) && added.add(setter)) {
            additions.append("public void ").append(setter).append('(').append(model.rowType)
                    .append(" selected) { this.").append(property).append(" = selected; }\n");
        }
    }

    private static boolean hasField(J.ClassDeclaration declaration, String name) {
        return declaration.getBody().getStatements().stream().filter(J.VariableDeclarations.class::isInstance)
                .map(J.VariableDeclarations.class::cast).flatMap(field -> field.getVariables().stream())
                .anyMatch(variable -> name.equals(variable.getSimpleName()));
    }

    private static boolean hasMethod(J.ClassDeclaration declaration, String name) {
        return declaration.getBody().getStatements().stream().filter(J.MethodDeclaration.class::isInstance)
                .map(J.MethodDeclaration.class::cast).anyMatch(method -> name.equals(method.getSimpleName()));
    }

    private static String getterProperty(String methodName) {
        if (methodName.startsWith("get") && methodName.length() > 3) return java.beans.Introspector.decapitalize(methodName.substring(3));
        if (methodName.startsWith("is") && methodName.length() > 2) return java.beans.Introspector.decapitalize(methodName.substring(2));
        return null;
    }

    private static String resolveSimpleType(String type, String packageName, Map<String, String> imports) {
        if (type.contains(".")) return type;
        return imports.getOrDefault(type, qualify(packageName, type));
    }

    private static String resolveCollectionType(String type, String packageName, Map<String, String> imports) {
        Matcher generic = COLLECTION_ELEMENT.matcher(type);
        if (!generic.find()) return resolveSimpleType(type, packageName, imports);
        String elementType = resolveSimpleType(generic.group(1), packageName, imports);
        return type.substring(0, generic.start(1)) + elementType + type.substring(generic.end(1));
    }

    private static boolean hasId(List<J.Annotation> annotations, org.openrewrite.Cursor cursor) {
        return annotations.stream().map(annotation -> annotation.getAnnotationType().printTrimmed(cursor))
                .anyMatch(name -> name.equals("Id") || name.endsWith(".Id"));
    }

    private static String packageName(org.openrewrite.Cursor cursor) {
        J.CompilationUnit cu = cursor.firstEnclosing(J.CompilationUnit.class);
        return cu == null || cu.getPackageDeclaration() == null ? ""
                : cu.getPackageDeclaration().getExpression().printTrimmed(cursor);
    }

    private static TreeVisitor<Tree, ExecutionContext> dispatch(XmlIsoVisitor<ExecutionContext> xml,
                                                                JavaIsoVisitor<ExecutionContext> java) {
        return new TreeVisitor<>() {
            @Override
            public Tree visit(Tree tree, ExecutionContext ctx) {
                if (tree instanceof Xml.Document document) return xml.visit(document, ctx);
                if (tree instanceof J.CompilationUnit compilationUnit) return java.visit(compilationUnit, ctx);
                return tree;
            }
        };
    }

    private static void collectSelectors(Xml.Tag tag, List<Xml.Tag> result, boolean root) {
        if ("rowSelector".equals(localName(tag.getName()))) {
            result.add(tag);
            return;
        }
        if (!root && "dataTable".equals(localName(tag.getName()))) return;
        if (tag.getContent() != null) {
            for (Content child : tag.getContent()) if (child instanceof Xml.Tag childTag) collectSelectors(childTag, result, false);
        }
    }

    private static Xml.Tag removeSelectors(Xml.Tag tag, boolean root) {
        if (tag.getContent() == null) return tag;
        List<Content> content = new ArrayList<>(tag.getContent().size());
        for (Content child : tag.getContent()) {
            if (child instanceof Xml.Tag childTag && "rowSelector".equals(localName(childTag.getName()))) continue;
            if (child instanceof Xml.Tag childTag && !("dataTable".equals(localName(childTag.getName())) && !root)) {
                content.add(removeSelectors(childTag, false));
            } else content.add(child);
        }
        return tag.withContent(content);
    }

    private static boolean hasAjaxEvent(Xml.Tag table, String event) {
        return table.getContent() != null && table.getContent().stream().filter(Xml.Tag.class::isInstance)
                .map(Xml.Tag.class::cast).filter(child -> "ajax".equals(localName(child.getName())))
                .anyMatch(child -> event.equals(attribute(child, "event")));
    }

    private static Xml.Tag withAjaxEvent(Xml.Tag table, String event, String immediate, Set<String> updateTargets) {
        if (hasAjaxEvent(table, event)) return table;
        String updateAttribute = updateTargets.isEmpty() ? ""
                : " update=\"" + escape(String.join(" ", updateTargets)) + "\"";
        Xml.Tag ajax = Xml.Tag.build("<p:ajax event=\"" + event + "\" immediate=\""
                + immediate.toLowerCase() + "\"" + updateAttribute + "/>");
        String prefix = table.getContent() == null ? "" : table.getContent().stream().filter(Xml.Tag.class::isInstance)
                .map(Xml.Tag.class::cast).map(Xml.Tag::getPrefix).filter(value -> !value.isEmpty()).findFirst().orElse("");
        ajax = ajax.withPrefix(prefix);
        List<Content> content = new ArrayList<>(table.getContent() == null ? List.of() : table.getContent());
        int firstTag = -1;
        for (int i = 0; i < content.size(); i++) if (content.get(i) instanceof Xml.Tag) { firstTag = i; break; }
        content.add(firstTag < 0 ? content.size() : firstTag, ajax);
        return table.withContent(content);
    }

    private static Xml.Tag withAttribute(Xml.Tag tag, String name, String value) {
        List<Xml.Attribute> attrs = new ArrayList<>(tag.getAttributes().size() + 1);
        Xml.Attribute existing = null;
        for (Xml.Attribute attr : tag.getAttributes()) {
            if (name.equals(localName(attr.getKeyAsString()))) existing = attr;
            else attrs.add(attr);
        }
        if (existing != null && value.equals(existing.getValue().getValue())) return tag;
        Xml.Attribute replacement = Xml.Tag.build("<dataTable " + name + "=\"" + escape(value) + "\"/>")
                .getAttributes().getFirst().withPrefix(" ");
        attrs.add(existing == null ? replacement : existing.withValue(existing.getValue().withValue(value)));
        return tag.withAttributes(attrs);
    }

    private static String attribute(Xml.Tag tag, String name) {
        return tag.getAttributes().stream().filter(attr -> name.equals(localName(attr.getKeyAsString())))
                .map(Xml.Attribute::getValueAsString).findFirst().orElse(null);
    }

    private static Set<String> selectionUpdateTargets(Index index, String selectionExpression) {
        Set<String> panels = index.selectionPanelIds.get(selectionExpression);
        Set<String> outputs = index.selectionOutputIds.get(selectionExpression);
        if ((panels != null && !panels.isEmpty()) || (outputs != null && !outputs.isEmpty())) {
            // PrimeFaces data tables are naming containers, so a sibling feedback
            // component cannot be addressed by its bare id from the row event.
            return Set.of("@form");
        }
        return Set.of();
    }

    private static String selectedRowExpression(String value) {
        Matcher match = BEAN_VALUE.matcher(nullToEmpty(value));
        return match.find() ? "#{" + match.group(1) + "}" : null;
    }

    private static Set<String> selectedRowExpressions(Xml.Tag tag) {
        Set<String> expressions = new LinkedHashSet<>();
        if ("outputText".equals(localName(tag.getName()))) {
            String expression = selectedRowExpression(attribute(tag, "value"));
            if (expression != null) expressions.add(expression);
        }
        if (tag.getContent() != null) {
            for (Content child : tag.getContent()) {
                if (child instanceof Xml.Tag childTag) expressions.addAll(selectedRowExpressions(childTag));
            }
        }
        return expressions;
    }

    private static String localName(String name) {
        int colon = name.indexOf(':');
        return colon < 0 ? name : name.substring(colon + 1);
    }

    private static String capitalize(String value) {
        return value == null || value.isEmpty() ? value : Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private static String simpleName(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }

    private static String packageName(String className) {
        int dot = className.lastIndexOf('.');
        return dot < 0 ? "" : className.substring(0, dot);
    }

    private static String qualify(String packageName, String simpleName) {
        return packageName == null || packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static boolean equal(String left, String right) { return left == null ? right == null : left.equals(right); }
    private static String nullToEmpty(String value) { return value == null ? "" : value; }
    private static String escape(String value) { return value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;"); }
    private static String tableSuffix(String id) { return id == null ? "" : " (tabela '" + id + "')"; }
    private static IllegalStateException migrationError(String message) {
        return new IllegalStateException("Nie można bezpiecznie zmigrować ice:rowSelector: " + message + ".");
    }

    static final class Index {
        final Map<String, String> beanClasses = new LinkedHashMap<>();
        final Map<String, ClassInfo> classes = new LinkedHashMap<>();
        final List<TableBinding> tables = new ArrayList<>();
        final Map<String, Set<String>> selectionPanelIds = new LinkedHashMap<>();
        final Map<String, Set<String>> selectionOutputIds = new LinkedHashMap<>();
    }

    static final class ClassInfo {
        final String name;
        final Map<String, String> getters = new LinkedHashMap<>();
        final Set<String> fields = new LinkedHashSet<>();
        final Set<String> idProperties = new LinkedHashSet<>();
        final Map<String, List<ListenerInfo>> listenerMethods = new LinkedHashMap<>();
        ClassInfo(String name) { this.name = name; }
    }

    private record ListenerInfo(int parameterCount, String returnType, List<String> methodCalls,
                                List<String> assignmentTargets, List<String> createdTypes, String body) { }

    private static final class TableBinding {
        final String id, bean, collection, rowVariable, error;
        final List<Xml.Tag> selectors;
        TableBinding(String id, String bean, String collection, String rowVariable, List<Xml.Tag> selectors, String error) {
            this.id = id; this.bean = bean; this.collection = collection; this.rowVariable = rowVariable;
            this.selectors = List.copyOf(selectors); this.error = error;
        }
        static TableBinding invalid(String id, String error) { return new TableBinding(id, null, null, null, List.of(), error); }
    }

    private record ResolvedTable(TableBinding binding, String beanClass, String rowType, String rowKey,
                                 String selectionProperty, String selectionExpression) { }
}

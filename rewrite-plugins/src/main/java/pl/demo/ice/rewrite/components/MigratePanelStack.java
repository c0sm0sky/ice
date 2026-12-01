package pl.demo.ice.rewrite.components;

import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Content;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class MigratePanelStack extends Recipe {
    private static final Set<String> SUPPORTED = Set.of("id", "rendered", "selectedPanel", "style", "styleClass");
    private static final Set<String> HTML_NAMESPACES = Set.of(
            "jakarta.faces.html", "http://xmlns.jcp.org/jsf/html", "http://java.sun.com/jsf/html");

    @Override public String getDisplayName() { return "Migrate ICEfaces panel stacks"; }
    @Override public String getDescription() { return "Keeps only the selected child panel in the Faces processing lifecycle."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag result = super.visitTag(tag, ctx);
                if (!"ice:panelStack".equals(tag.getName())) return result;
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    String name = attribute.getKeyAsString();
                    if (!SUPPORTED.contains(name) && !"xmlns".equals(name) && !name.startsWith("xmlns:")) {
                        throw unsupported("unsupported attribute " + name);
                    }
                }
                String selection = ComponentXml.attribute(tag, "selectedPanel");
                if (!staticId(selection) && (selection == null
                        || !selection.matches("#\\{\\s*[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+\\s*}"))) {
                    throw unsupported("expected selectedPanel to name a child id or use a bean property");
                }
                String htmlNamespace = htmlNamespace(getCursor());
                if (htmlNamespace != null && !HTML_NAMESPACES.contains(htmlNamespace)) {
                    throw unsupported("prefix h belongs to another namespace");
                }

                Set<String> ids = new LinkedHashSet<>();
                List<Content> content = new ArrayList<>();
                if (tag.getContent() != null) {
                    for (int i = 0; i < tag.getContent().size(); i++) {
                        Content original = tag.getContent().get(i);
                        Content converted = result.getContent().get(i);
                        if (original instanceof Xml.Tag child) {
                            if (!Set.of("ice:panelGroup", "h:panelGroup").contains(child.getName())) {
                                throw unsupported("expected direct panelGroup children");
                            }
                            String id = ComponentXml.attribute(child, "id");
                            if (!staticId(id) || !ids.add(id)) {
                                throw unsupported("each child needs a unique static id");
                            }
                            converted = setRendered((Xml.Tag) converted, selection, id);
                        } else if (original instanceof Xml.CharData text && !text.getText().isBlank()) {
                            throw unsupported("expected only panelGroup children");
                        }
                        content.add(converted);
                    }
                }
                if (ids.isEmpty() || (staticId(selection) && !ids.contains(selection))) {
                    throw unsupported("no child matches selectedPanel");
                }

                result = ComponentXml.withoutAttribute(result, "selectedPanel").withName("h:panelGroup").withContent(content);
                if (htmlNamespace == null) result = ComponentXml.setAttribute(result, "xmlns:h", "jakarta.faces.html");
                return ComponentXml.setAttribute(result, "layout", "block");
            }
        };
    }

    private static Xml.Tag setRendered(Xml.Tag child, String selection, String id) {
        String rendered = condition(selection, id, ComponentXml.attribute(child, "rendered"));
        for (Xml.Attribute attribute : child.getAttributes()) {
            if ("rendered".equals(attribute.getKeyAsString())
                    && attribute.getValue().getQuote() == Xml.Attribute.Value.Quote.Single && !staticId(selection)) {
                rendered = rendered.replace("'", "&apos;");
                break;
            }
        }
        return ComponentXml.setAttribute(child, "rendered", rendered);
    }

    private static String condition(String selection, String id, String existing) {
        if (staticId(selection)) {
            return selection.equals(id) ? (existing == null ? "true" : existing) : "false";
        }
        String equals = "(" + expressionBody(selection) + ") eq '" + id + "'";
        if (existing == null || "true".equals(existing)) return "#{" + equals + "}";
        if ("false".equals(existing)) return "false";
        if (!isExpression(existing)) throw unsupported("expected a boolean or Faces value expression in child rendered");
        return "#{" + equals + " and (" + expressionBody(existing) + ")}";
    }

    private static boolean staticId(String value) {
        return value != null && value.matches("[A-Za-z_][A-Za-z0-9_-]*");
    }

    private static boolean isExpression(String value) {
        return value != null && value.matches("#\\{[^{}]+}");
    }

    private static String expressionBody(String expression) {
        return expression.substring(2, expression.length() - 1).trim();
    }

    private static String htmlNamespace(Cursor cursor) {
        for (Cursor scope = cursor; scope != null; scope = scope.getParent()) {
            if (scope.getValue() instanceof Xml.Tag tag) {
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    if ("xmlns:h".equals(attribute.getKeyAsString())) return attribute.getValueAsString();
                }
            }
        }
        return null;
    }

    private static IllegalStateException unsupported(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:panelStack>: " + reason
                + "; defer panelStack with tagsMigratedLater.");
    }
}

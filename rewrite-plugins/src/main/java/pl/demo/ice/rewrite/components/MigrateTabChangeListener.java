package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.util.Map;

import static pl.demo.ice.rewrite.components.ComponentXml.localName;

public final class MigrateTabChangeListener extends Recipe {
    private final Map<String, String> adapters;

    public MigrateTabChangeListener(Map<String, String> adapters) {
        this.adapters = adapters == null ? Map.of() : Map.copyOf(adapters);
    }

    @Override public String getDisplayName() { return "Migrate ICEfaces tab change listeners"; }
    @Override public String getDescription() { return "Connects explicitly configured adapters to the PrimeFaces tabChange event."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                if ("ice:panelTabSet".equals(tag.getName())) {
                    String listener = ComponentXml.attribute(tag, "tabChangeListener");
                    if (listener == null) return super.visitTag(tag, ctx);
                    if (!isListenerExpression(listener) || tag.getChildren().stream().anyMatch(child ->
                            "ice:tabChangeListener".equals(child.getName()) || isTabAjax(child))) {
                        throw unsupported("expected one tab change method expression and no other tab change listener");
                    }
                    Xml.Tag result = super.visitTag(tag, ctx);
                    result = ComponentXml.withoutAttribute(result, "tabChangeListener");
                    return ComponentXml.appendChild(result, ajax(listener));
                }
                if (!"ice:tabChangeListener".equals(tag.getName())) return super.visitTag(tag, ctx);
                if (!(getCursor().getParentOrThrow().getValue() instanceof Xml.Tag parent)
                        || !"ice:panelTabSet".equals(parent.getName())) {
                    throw unsupported("expected a direct child of ice:panelTabSet");
                }
                String type = ComponentXml.attribute(tag, "type");
                if (type == null || !type.matches("[A-Za-z_$][A-Za-z0-9_$.]*")
                        || tag.getAttributes().size() != 1
                        || (tag.getContent() != null && !tag.getContent().isEmpty())) {
                    throw unsupported("expected an empty tag with a literal listener class in type");
                }
                if (ComponentXml.attribute(parent, "tabChangeListener") != null
                        || parent.getChildren().stream().filter(child -> "ice:tabChangeListener".equals(child.getName())).count() != 1
                        || parent.getChildren().stream().anyMatch(MigrateTabChangeListener::isTabAjax)) {
                    throw unsupported("multiple listeners on one tab set require an explicit adapter");
                }
                String listener = adapters.get(type);
                if (!isListenerExpression(listener)) {
                    throw unsupported("configure tabChangeListenerAdapters for " + type
                            + " with a method that accepts org.primefaces.event.TabChangeEvent");
                }
                return ajax(listener).withPrefix(tag.getPrefix());
            }
        };
    }

    private static boolean isTabAjax(Xml.Tag tag) {
        return "ajax".equals(localName(tag.getName()))
                && "tabChange".equals(ComponentXml.attribute(tag, "event"));
    }

    private static boolean isListenerExpression(String expression) {
        return expression != null && expression.matches("#\\{[A-Za-z_$][A-Za-z0-9_$.]*}");
    }

    private static Xml.Tag ajax(String listener) {
        Xml.Tag tag = Xml.Tag.build("<p:ajax event=\"tabChange\" update=\"@form\"/>");
        return ComponentXml.setAttribute(tag, "listener", listener);
    }

    private static IllegalStateException unsupported(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:tabChangeListener>: " + reason
                + "; defer tabChangeListener with tagsMigratedLater.");
    }
}

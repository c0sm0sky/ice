package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;
import org.openrewrite.xml.tree.Content;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class MigrateMenuItems extends Recipe {
    private static final Set<String> MENUBAR_ATTRIBUTES = Set.of("id", "rendered", "style", "styleClass");
    private final Map<String, String> models;

    public MigrateMenuItems(Map<String, String> models) {
        this.models = models == null ? Map.of() : Map.copyOf(models);
    }

    @Override public String getDisplayName() { return "Migrate ICEfaces dynamic menubar models"; }
    @Override public String getDescription() { return "Moves a sole menuItems list into the configured PrimeFaces MenuModel."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                if ("ice:menuItems".equals(tag.getName())) {
                    throw unsupported("expected menuItems as the only child of ice:menuBar");
                }
                if (!"ice:menuBar".equals(tag.getName()) || tag.getChildren().stream()
                        .noneMatch(child -> "ice:menuItems".equals(child.getName()))) {
                    return super.visitTag(tag, ctx);
                }
                if (tag.getChildren().size() != 1) {
                    throw unsupported("mixed static and dynamic items require a single combined model");
                }
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    String name = attribute.getKeyAsString();
                    if (!MENUBAR_ATTRIBUTES.contains(name) && !name.equals("xmlns") && !name.startsWith("xmlns:")) {
                        throw unsupported("unsupported menubar attribute " + name);
                    }
                }
                Xml.Tag items = tag.getChildren().getFirst();
                String source = ComponentXml.attribute(items, "value");
                if (source == null || !source.matches("#\\{[A-Za-z_$][A-Za-z0-9_$.]*}")
                        || items.getAttributes().size() != 1
                        || (items.getContent() != null && !items.getContent().isEmpty())) {
                    throw unsupported("expected an empty menuItems with just a list expression in value");
                }
                String model = models.getOrDefault(source, source);
                if (model == null || !model.matches("#\\{[A-Za-z_$][A-Za-z0-9_$.]*}")) {
                    throw unsupported("provide a PrimeFaces MenuModel for " + source + " in menuItemsModels");
                }
                List<Content> content = new ArrayList<>(tag.getContent());
                content.remove(items);
                return ComponentXml.setAttribute(tag.withContent(content), "model", model);
            }
        };
    }

    private static IllegalStateException unsupported(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:menuItems>: " + reason
                + "; defer menuItems with tagsMigratedLater.");
    }
}

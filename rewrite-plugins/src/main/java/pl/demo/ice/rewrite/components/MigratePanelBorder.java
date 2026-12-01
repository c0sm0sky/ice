package pl.demo.ice.rewrite.components;

import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Content;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class MigratePanelBorder extends Recipe {
    private static final Set<String> SUPPORTED = Set.of("id", "rendered", "styleClass", "layout");
    private static final List<String> REGIONS = List.of("north", "west", "center", "east", "south");
    private static final Map<String, String> POSITIONS = Map.of(
            "north", "grid-area:1 / 1 / 2 / 4",
            "west", "grid-area:2 / 1",
            "center", "grid-area:2 / 2",
            "east", "grid-area:2 / 3",
            "south", "grid-area:3 / 1 / 4 / 4");
    private static final String GRID = "display:grid;grid-template-columns:auto minmax(0,1fr) auto";

    @Override public String getDisplayName() { return "Migrate ICEfaces border panels"; }
    @Override public String getDescription() { return "Preserves standard panelBorder regions in a CSS grid with JSF component children."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                if (!"ice:panelBorder".equals(tag.getName())) return super.visitTag(tag, ctx);
                Xml.Tag result = super.visitTag(tag, ctx);
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    String name = attribute.getKeyAsString();
                    if (!SUPPORTED.contains(name) && !"xmlns".equals(name) && !name.startsWith("xmlns:")) {
                        throw unsupported("unsupported attribute " + name);
                    }
                }
                String layout = ComponentXml.attribute(tag, "layout");
                if (layout != null && !"default".equalsIgnoreCase(layout) && !"none".equalsIgnoreCase(layout)) {
                    throw unsupported("unsupported layout " + layout);
                }

                Map<String, Xml.Tag> facets = new LinkedHashMap<>();
                List<Content> content = new ArrayList<>();
                if (result.getContent() != null) {
                    for (Content child : result.getContent()) {
                        if (child instanceof Xml.Tag facet) {
                            String name = ComponentXml.attribute(facet, "name");
                            if (!"facet".equals(ComponentXml.localName(facet.getName()))
                                    || !isFacesNamespace(namespace(facet.getName(), getCursor()), "core")
                                    || !REGIONS.contains(name == null ? "" : name)
                                    || facet.getAttributes().size() != 1
                                    || facet.getChildren().size() != 1
                                    || facet.getContent().stream().anyMatch(MigratePanelBorder::hasDirectText)
                                    || facets.putIfAbsent(name, facet) != null) {
                                throw unsupported("expected one component in each unique north, west, center, east or south facet");
                            }
                        } else {
                            if (hasDirectText(child)) throw unsupported("expected only region facets inside the panel");
                            content.add(child);
                        }
                    }
                }
                if (facets.isEmpty()) throw unsupported("missing region facets");
                for (String region : REGIONS) {
                    Xml.Tag facet = facets.get(region);
                    if (facet != null) {
                        Xml.Tag block = Xml.Tag.build("<h:panelGroup layout=\"block\"></h:panelGroup>");
                        block = ComponentXml.setAttribute(block, "style", POSITIONS.get(region));
                        content.add(block.withPrefix(facet.getPrefix()).withContent(facet.getContent())
                                .withClosing(block.getClosing().withPrefix(facet.getClosing().getPrefix())));
                    }
                }

                String htmlNamespace = namespace("h:panelGroup", getCursor());
                if (htmlNamespace != null && !isFacesNamespace(htmlNamespace, "html")) {
                    throw unsupported("prefix h belongs to another namespace");
                }
                result = ComponentXml.withoutAttribute(result, "layout").withName("h:panelGroup").withContent(content);
                if (htmlNamespace == null) result = ComponentXml.setAttribute(result, "xmlns:h", "jakarta.faces.html");
                result = ComponentXml.setAttribute(result, "layout", "block");
                return ComponentXml.setAttribute(result, "style", GRID);
            }
        };
    }

    private static boolean hasDirectText(Content content) {
        return content instanceof Xml.CharData text && !text.getText().isBlank();
    }

    private static String namespace(String name, Cursor scope) {
        int colon = name.indexOf(':');
        String key = colon < 0 ? "xmlns" : "xmlns:" + name.substring(0, colon);
        for (Cursor cursor = scope; cursor != null; cursor = cursor.getParent()) {
            if (cursor.getValue() instanceof Xml.Tag ancestor) {
                for (Xml.Attribute attribute : ancestor.getAttributes()) {
                    if (key.equals(attribute.getKeyAsString())) return attribute.getValueAsString();
                }
            }
        }
        return null;
    }

    private static boolean isFacesNamespace(String namespace, String library) {
        return ("jakarta.faces." + library).equals(namespace)
                || ("http://xmlns.jcp.org/jsf/" + library).equals(namespace)
                || ("http://java.sun.com/jsf/" + library).equals(namespace);
    }

    private static IllegalStateException unsupported(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:panelBorder>: " + reason
                + "; defer panelBorder with tagsMigratedLater.");
    }
}

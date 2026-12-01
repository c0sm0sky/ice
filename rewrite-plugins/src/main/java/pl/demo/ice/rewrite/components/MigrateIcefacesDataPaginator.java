package pl.demo.ice.rewrite.components;

import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Content;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Moves ICEfaces dataPaginator configuration onto its associated PrimeFaces dataTable. */
public final class MigrateIcefacesDataPaginator extends Recipe {
    private static final Set<String> SUPPORTED_ATTRIBUTES = Set.of(
            "id", "for", "paginator", "paginatorMaxPages", "renderFacetsIfSinglePage", "styleClass");
    private static final Set<String> NAVIGATION_FACETS = Set.of("first", "previous", "next", "last");

    @Override
    public String getDisplayName() {
        return "Migrate ICEfaces dataPaginator to PrimeFaces dataTable";
    }

    @Override
    public String getDescription() {
        return "Moves paginator, page-link, and visibility settings to the matching p:dataTable. "
                + "PrimeFaces renders its standard localized controls; unsupported ICE paginator behavior fails explicitly.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override
            public Xml.Document visitDocument(Xml.Document document, ExecutionContext ctx) {
                List<Xml.Tag> tags = new ArrayList<>();
                collectTags(document.getRoot(), tags);
                List<Xml.Tag> paginators = tags.stream()
                        .filter(tag -> "dataPaginator".equals(localName(tag.getName())))
                        .toList();
                if (paginators.isEmpty()) return super.visitDocument(document, ctx);

                Map<String, Xml.Tag> tables = new HashMap<>();
                Map<String, Integer> tableCounts = new HashMap<>();
                for (Xml.Tag tag : tags) {
                    if (!"dataTable".equals(localName(tag.getName()))) continue;
                    String id = attribute(tag, "id");
                    if (id != null) {
                        tables.put(id, tag);
                        tableCounts.merge(id, 1, Integer::sum);
                    }
                }

                Map<String, Settings> settingsByTableId = new HashMap<>();
                for (Xml.Tag paginator : paginators) {
                    String targetId = attribute(paginator, "for");
                    if (targetId == null || targetId.isBlank() || isExpression(targetId)) {
                        throw migrationError("for musi wskazywać statyczne id ice:dataTable", document);
                    }
                    if (tableCounts.getOrDefault(targetId, 0) != 1) {
                        throw migrationError("for='" + targetId + "' musi wskazywać dokładnie jedną ice:dataTable w tym pliku", document);
                    }
                    if (settingsByTableId.containsKey(targetId)) {
                        throw migrationError("więcej niż jeden dataPaginator wskazuje tabelę '" + targetId + "'", document);
                    }
                    validateAttributes(paginator, document);
                    validateFacets(paginator, document);
                    String paginatorId = attribute(paginator, "id");
                    if (paginatorId != null && tags.stream().filter(tag -> tag != paginator)
                            .anyMatch(tag -> tag.getAttributes().stream()
                                    .anyMatch(attr -> attr.getValue().getValue().contains(paginatorId)))) {
                        throw migrationError("id='" + paginatorId + "' jest używane poza dataPaginator i nie ma odpowiednika w p:dataTable", document);
                    }
                    settingsByTableId.put(targetId, new Settings(
                            attribute(paginator, "paginator"),
                            attribute(paginator, "paginatorMaxPages"),
                            attribute(paginator, "renderFacetsIfSinglePage")));
                }

                return new XmlIsoVisitor<ExecutionContext>() {
                    @Override
                    public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext executionContext) {
                        Xml.Tag updated = super.visitTag(tag, executionContext);
                        if ("dataTable".equals(localName(updated.getName()))) {
                            Settings settings = settingsByTableId.get(attribute(updated, "id"));
                            if (settings != null) {
                                if ("true".equals(settings.paginator())) updated = withoutAttribute(updated, "first");
                                updated = withAttribute(updated, "paginator", settings.paginator());
                                updated = withAttribute(updated, "pageLinks", settings.pageLinks());
                                updated = withAttribute(updated, "paginatorAlwaysVisible", settings.alwaysVisible());
                                updated = withAttribute(updated, "paginatorPosition", "bottom");
                            }
                        }
                        if (updated.getContent() == null) return updated;
                        List<Content> content = new ArrayList<>(updated.getContent().size());
                        for (Content child : updated.getContent()) {
                            if (child instanceof Xml.Tag childTag
                                    && "dataPaginator".equals(localName(childTag.getName()))) {
                                if (!content.isEmpty() && content.getLast() instanceof Xml.CharData text
                                        && text.getText().isBlank()) content.removeLast();
                                continue;
                            }
                            content.add(child);
                        }
                        return content.size() == updated.getContent().size() ? updated : updated.withContent(content);
                    }
                }.visitDocument(document, ctx);
            }
        };
    }

    private static void validateAttributes(Xml.Tag paginator, Xml.Document document) {
        for (Xml.Attribute attr : paginator.getAttributes()) {
            String name = localName(attr.getKeyAsString());
            if (!SUPPORTED_ATTRIBUTES.contains(name)) {
                throw migrationError("atrybut '" + name + "' wymaga ręcznego przeniesienia; obsługiwane są: "
                        + "for, paginator, paginatorMaxPages, renderFacetsIfSinglePage i styleClass", document);
            }
        }
    }

    private static void validateFacets(Xml.Tag paginator, Xml.Document document) {
        if (paginator.getContent() == null) return;
        for (Content content : paginator.getContent()) {
            if (content instanceof Xml.CharData text && text.getText().isBlank()) continue;
            if (!(content instanceof Xml.Tag facet) || !"facet".equals(localName(facet.getName()))) {
                throw migrationError("zawartość dataPaginator poza facetami first/previous/next/last wymaga ręcznego przeniesienia", document);
            }
            String name = attribute(facet, "name");
            if (!NAVIGATION_FACETS.contains(name)) {
                throw migrationError("facet '" + name + "' dataPaginator nie ma odpowiednika w PrimeFaces", document);
            }
            if (facet.getContent() == null) continue;
            for (Content facetContent : facet.getContent()) {
                if (facetContent instanceof Xml.CharData text && text.getText().isBlank()) continue;
                if (!(facetContent instanceof Xml.Tag label)
                        || !"outputText".equals(localName(label.getName()))
                        || attribute(label, "value") == null
                        || isExpression(attribute(label, "value"))) {
                    throw migrationError("facet '" + name + "' musi zawierać statyczny ice:outputText; PrimeFaces użyje własnej etykiety kontrolki", document);
                }
            }
        }
    }

    private static IllegalStateException migrationError(String detail, Xml.Document document) {
        return new IllegalStateException("Nie można bezpiecznie zmigrować ice:dataPaginator: " + detail
                + " (plik " + document.getSourcePath() + ")");
    }

    private static void collectTags(Xml.Tag tag, List<Xml.Tag> tags) {
        tags.add(tag);
        if (tag.getContent() == null) return;
        for (Content content : tag.getContent()) {
            if (content instanceof Xml.Tag child) collectTags(child, tags);
        }
    }

    private static String attribute(Xml.Tag tag, String name) {
        if (tag.getAttributes() == null) return null;
        return tag.getAttributes().stream()
                .filter(attr -> name.equals(localName(attr.getKeyAsString())))
                .map(attr -> attr.getValue().getValue()).findFirst().orElse(null);
    }

    private static Xml.Tag withAttribute(Xml.Tag tag, String name, String value) {
        if (value == null) return tag;
        List<Xml.Attribute> attributes = new ArrayList<>(tag.getAttributes().size() + 1);
        Xml.Attribute existing = null;
        for (Xml.Attribute attribute : tag.getAttributes()) {
            if (name.equals(localName(attribute.getKeyAsString()))) existing = attribute;
            else attributes.add(attribute);
        }
        Xml.Attribute replacement = Xml.Tag.build("<dataTable " + name + "=\"" + escape(value) + "\"/>")
                .getAttributes().getFirst().withPrefix(" ");
        attributes.add(existing == null ? replacement : existing.withValue(existing.getValue().withValue(value)));
        return tag.withAttributes(attributes);
    }

    private static Xml.Tag withoutAttribute(Xml.Tag tag, String name) {
        List<Xml.Attribute> attributes = tag.getAttributes().stream()
                .filter(attribute -> !name.equals(localName(attribute.getKeyAsString())))
                .toList();
        return attributes.size() == tag.getAttributes().size() ? tag : tag.withAttributes(attributes);
    }

    private static String localName(String name) {
        int separator = name.indexOf(':');
        return separator < 0 ? name : name.substring(separator + 1);
    }

    private static boolean isExpression(String value) {
        return value != null && (value.contains("#{") || value.contains("${"));
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }

    private record Settings(String paginator, String pageLinks, String alwaysVisible) { }
}

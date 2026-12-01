package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class MigrateOutputResource extends Recipe {
    private static final Set<String> SUPPORTED = Set.of("resource", "attachment", "fileName", "mimeType",
            "id", "label", "rendered", "style", "styleClass", "title");
    private final Map<String, List<String>> metadata;

    public MigrateOutputResource(Map<String, List<String>> metadata) {
        this.metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    @Override public String getDisplayName() { return "Migrate ICEfaces attachment download links"; }
    @Override public String getDescription() { return "Converts outputResource attachments with an explicit StreamedContent contract."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                if (!"ice:outputResource".equals(tag.getName())) return super.visitTag(tag, ctx);
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    if (!SUPPORTED.contains(attribute.getKeyAsString())) {
                        throw unsupported("unsupported attribute " + attribute.getKeyAsString());
                    }
                }
                String resource = ComponentXml.attribute(tag, "resource");
                String name = ComponentXml.attribute(tag, "fileName");
                String mime = ComponentXml.attribute(tag, "mimeType");
                String label = ComponentXml.attribute(tag, "label");
                if (!"true".equals(ComponentXml.attribute(tag, "attachment"))
                        || resource == null || !resource.matches("#\\{[A-Za-z_$][A-Za-z0-9_$.]*}")
                        || name == null || name.isBlank() || mime == null || mime.isBlank()
                        || name.contains("#{") || name.contains("${") || mime.contains("#{") || mime.contains("${")
                        || label == null || (tag.getContent() != null && !tag.getContent().isEmpty())) {
                    throw unsupported("expected an empty attachment link with a resource expression, literal filename/MIME and label");
                }
                if (!List.of(name, mime).equals(metadata.get(resource))) {
                    throw unsupported("provide StreamedContent for " + resource
                            + " and declare its filename and MIME in outputResourceMetadata");
                }
                Xml.Tag link = Xml.Tag.build("<p:commandLink ajax=\"false\"></p:commandLink>").withPrefix(tag.getPrefix());
                List<Xml.Attribute> attributes = new ArrayList<>(link.getAttributes());
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    String attributeName = attribute.getKeyAsString();
                    if (!Set.of("resource", "attachment", "fileName", "mimeType").contains(attributeName)) {
                        attributes.add("label".equals(attributeName)
                                ? attribute.withKey(attribute.getKey().withName("value")) : attribute);
                    }
                }
                Xml.Tag download = ComponentXml.setAttribute(Xml.Tag.build("<p:fileDownload/>"), "value", resource);
                return ComponentXml.appendChild(link.withAttributes(attributes), download);
            }
        };
    }

    private static IllegalStateException unsupported(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:outputResource>: " + reason
                + "; defer outputResource with tagsMigratedLater.");
    }
}

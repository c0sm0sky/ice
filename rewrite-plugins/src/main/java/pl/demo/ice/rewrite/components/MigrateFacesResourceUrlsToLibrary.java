package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.List;

/** Converts JSF resource URLs into library/name references without assuming a particular library or file. */
public final class MigrateFacesResourceUrlsToLibrary extends Recipe {
    @Override
    public String getDisplayName() {
        return "Convert JSF resource URLs to library references";
    }

    @Override
    public String getDescription() {
        return "Converts h:outputStylesheet href values under resources/{library}/{name} to library and name attributes.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag updated = super.visitTag(tag, ctx);
                if (!"h:outputStylesheet".equals(updated.getName())) return updated;
                String href = updated.getAttributes().stream()
                        .filter(attribute -> "href".equals(attribute.getKeyAsString()))
                        .map(Xml.Attribute::getValueAsString)
                        .findFirst().orElse(null);
                String[] resource = parseResourceUrl(href);
                if (resource == null) return updated;
                List<Xml.Attribute> attributes = new ArrayList<>(updated.getAttributes().size());
                for (Xml.Attribute attribute : updated.getAttributes()) {
                    if (!"href".equals(attribute.getKeyAsString())) attributes.add(attribute);
                }
                updated = updated.withAttributes(attributes);
                updated = setAttribute(updated, "name", resource[1]);
                return setAttribute(updated, "library", resource[0]);
            }
        };
    }

    private static String[] parseResourceUrl(String href) {
        if (href == null || href.contains("?") || href.contains("#")
                || href.contains("#{") || href.contains("${")) return null;
        String path = href;
        while (path.startsWith("../")) path = path.substring(3);
        while (path.startsWith("./")) path = path.substring(2);
        if (path.startsWith("/")) path = path.substring(1);
        if (!path.startsWith("resources/")) return null;
        String resourcePath = path.substring("resources/".length());
        int separator = resourcePath.indexOf('/');
        if (separator <= 0 || separator == resourcePath.length() - 1) return null;
        return new String[]{resourcePath.substring(0, separator), resourcePath.substring(separator + 1)};
    }

    private static Xml.Tag setAttribute(Xml.Tag tag, String name, String value) {
        List<Xml.Attribute> attributes = new ArrayList<>(tag.getAttributes());
        for (int i = 0; i < attributes.size(); i++) {
            if (name.equals(attributes.get(i).getKeyAsString())) {
                attributes.set(i, attributes.get(i).withValue(attributes.get(i).getValue().withValue(value)));
                return tag.withAttributes(attributes);
            }
        }
        String escaped = value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;");
        Xml.Attribute added = Xml.Tag.build("<holder " + name + "=\"" + escaped + "\"/>")
                .getAttributes().get(0).withPrefix(" ");
        attributes.add(added);
        return tag.withAttributes(attributes);
    }
}

package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.util.Set;

import static pl.demo.ice.rewrite.components.ComponentXml.localName;

public final class PreparePanelCollapsible extends Recipe {
    private static final Set<String> SUPPORTED = Set.of("id", "rendered", "style", "styleClass",
            "expanded", "toggleOnClick");

    @Override public String getDisplayName() { return "Prepare ICEfaces collapsible panels"; }
    @Override public String getDescription() { return "Preserves a header facet and maps static collapse and toggle settings."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag result = super.visitTag(tag, ctx);
                if (!"ice:panelCollapsible".equals(tag.getName())) return result;
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    String name = attribute.getKeyAsString();
                    if (!name.equals("xmlns") && !name.startsWith("xmlns:") && !SUPPORTED.contains(name)) {
                        throw unsupported("unsupported attribute " + name);
                    }
                }
                int headers = 0;
                for (Xml.Tag child : tag.getChildren()) {
                    if ("facet".equals(localName(child.getName()))) {
                        if (!"f:facet".equals(child.getName())
                                || !"header".equals(ComponentXml.attribute(child, "name"))) {
                            throw unsupported("expected an f:facet named header");
                        }
                        headers++;
                    }
                }
                if (headers != 1) throw unsupported("expected exactly one header facet");
                boolean expanded = staticBoolean(tag, "expanded", false);
                boolean toggleOnClick = staticBoolean(tag, "toggleOnClick", true);
                result = ComponentXml.withoutAttribute(result, "expanded");
                result = ComponentXml.withoutAttribute(result, "toggleOnClick");
                result = ComponentXml.setAttribute(result, "toggleable", "true");
                result = ComponentXml.setAttribute(result, "collapsed", Boolean.toString(!expanded));
                return ComponentXml.setAttribute(result, "toggleableHeader", Boolean.toString(toggleOnClick));
            }
        };
    }

    private static boolean staticBoolean(Xml.Tag tag, String name, boolean defaultValue) {
        String value = ComponentXml.attribute(tag, name);
        if (value == null) return defaultValue;
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw unsupported("expected a static boolean for " + name);
    }

    private static IllegalStateException unsupported(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:panelCollapsible>: " + reason
                + "; defer panelCollapsible with tagsMigratedLater.");
    }
}

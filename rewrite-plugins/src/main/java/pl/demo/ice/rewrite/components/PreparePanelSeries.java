package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.util.Set;

public final class PreparePanelSeries extends Recipe {
    private static final Set<String> SUPPORTED = Set.of("id", "value", "var", "rendered");

    @Override public String getDisplayName() { return "Prepare ICEfaces panelSeries for Facelets"; }
    @Override public String getDescription() { return "Preserves simple value/var iteration and identifies unsupported panelSeries options."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag result = super.visitTag(tag, ctx);
                if (!"ice:panelSeries".equals(tag.getName())) return result;
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    String name = attribute.getKeyAsString();
                    if (!name.equals("xmlns") && !name.startsWith("xmlns:") && !SUPPORTED.contains(name)) {
                        throw unsupported("unsupported attribute " + name);
                    }
                }
                String value = ComponentXml.attribute(tag, "value");
                String var = ComponentXml.attribute(tag, "var");
                if (value == null || value.trim().isEmpty() || var == null || !var.matches("[A-Za-z_$][A-Za-z0-9_$]*")) {
                    throw unsupported("expected value and a static var");
                }

                // A local declaration also makes the generated tag usable in fragments with no Facelets prefix.
                for (org.openrewrite.Cursor cursor = getCursor(); cursor != null; cursor = cursor.getParent()) {
                    if (cursor.getValue() instanceof Xml.Tag ancestor) {
                        for (Xml.Attribute attribute : ancestor.getAttributes()) {
                            if ("xmlns:ui".equals(attribute.getKeyAsString())) {
                                if (!Set.of("jakarta.faces.facelets", "http://xmlns.jcp.org/jsf/facelets",
                                        "http://java.sun.com/jsf/facelets").contains(attribute.getValueAsString())) {
                                    throw unsupported("xmlns:ui belongs to another namespace");
                                }
                                return result;
                            }
                        }
                    }
                }
                return ComponentXml.setAttribute(result, "xmlns:ui", "jakarta.faces.facelets");
            }
        };
    }

    private static IllegalStateException unsupported(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:panelSeries>: " + reason
                + "; defer panelSeries with tagsMigratedLater.");
    }
}

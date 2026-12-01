package pl.demo.ice.rewrite.components;

import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class MigratePanelLayouts extends Recipe {
    private static final Set<String> LAYOUT_ATTRIBUTES = Set.of("id", "layout", "rendered", "style", "styleClass");
    private static final Set<String> POSITIONED_ATTRIBUTES = Set.of("id", "disabled", "rendered", "style", "styleClass", "value", "var");

    private final boolean migrateLayout;
    private final boolean migratePositioned;

    public MigratePanelLayouts(boolean migrateLayout, boolean migratePositioned) {
        this.migrateLayout = migrateLayout;
        this.migratePositioned = migratePositioned;
    }

    @Override public String getDisplayName() { return "Migrate ICEfaces layout and positioned panels"; }
    @Override public String getDescription() { return "Preserves static CSS positioning and disabled item reordering."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag result = super.visitTag(tag, ctx);
                String name = result.getName();
                if (migrateLayout && "ice:panelLayout".equals(name)) {
                    validateAttributes(result, LAYOUT_ATTRIBUTES);
                    String layout = ComponentXml.attribute(result, "layout");
                    if (layout != null && !Set.of("flow", "absolute").contains(layout)) {
                        throw unsupported(name, "expected a static layout of flow or absolute");
                    }
                    String style = ComponentXml.attribute(result, "style");
                    String position = "flow".equals(layout) ? "relative" : "absolute";
                    result = group(ComponentXml.withoutAttribute(result, "layout"), name, getCursor());
                    String declaration = "position:" + position + ";";
                    if (style == null) return ComponentXml.setAttribute(result, "style", declaration);
                    return result.withAttributes(result.getAttributes().stream().map(attribute -> "style".equals(attribute.getKeyAsString())
                            ? attribute.withValue(attribute.getValue().withValue(declaration + style)) : attribute).toList());
                }
                if (migratePositioned && "ice:panelPositioned".equals(name)) {
                    validateAttributes(result, POSITIONED_ATTRIBUTES);
                    if (!"true".equals(ComponentXml.attribute(result, "disabled"))) {
                        throw unsupported(name, "active or conditional drag and drop requires a project-specific migration");
                    }
                    String value = ComponentXml.attribute(result, "value");
                    String var = ComponentXml.attribute(result, "var");
                    if (value == null || value.isBlank() || var == null || !var.matches("[A-Za-z_$][A-Za-z0-9_$]*")
                            || result.getChildren().size() != 1
                            || result.getContent().stream().anyMatch(content -> content instanceof Xml.CharData text && !text.getText().isBlank())) {
                        throw unsupported(name, "expected value, a static var and one repeated child");
                    }
                    Xml.Tag repeat = facesPrefix(Xml.Tag.build("<ui:repeat></ui:repeat>"),
                            name, "ui", "facelets", getCursor());
                    List<Xml.Attribute> attributes = new ArrayList<>(repeat.getAttributes());
                    for (Xml.Attribute attribute : result.getAttributes()) {
                        if ("value".equals(attribute.getKeyAsString()) || "var".equals(attribute.getKeyAsString())) {
                            attributes.add(attribute.withPrefix(" "));
                        }
                    }
                    repeat = repeat.withAttributes(attributes).withContent(result.getContent());
                    result = ComponentXml.withoutAttribute(ComponentXml.withoutAttribute(result, "value"), "var");
                    result = group(ComponentXml.withoutAttribute(result, "disabled"), name, getCursor());
                    repeat = repeat.withClosing(repeat.getClosing().withPrefix(repeat.getContent().getFirst().getPrefix()));
                    return autoFormat(result.withContent(List.of(repeat)), ctx, getCursor().getParentOrThrow());
                }
                return result;
            }
        };
    }

    private static Xml.Tag group(Xml.Tag tag, String legacy, Cursor cursor) {
        return ComponentXml.setAttribute(facesPrefix(tag.withName("h:panelGroup"), legacy, "h", "html", cursor),
                "layout", "block");
    }

    private static Xml.Tag facesPrefix(Xml.Tag tag, String legacy, String prefix, String library, Cursor cursor) {
        String key = "xmlns:" + prefix;
        for (Cursor scope = cursor; scope != null; scope = scope.getParent()) {
            if (scope.getValue() instanceof Xml.Tag ancestor) {
                for (Xml.Attribute attribute : ancestor.getAttributes()) {
                    if (key.equals(attribute.getKeyAsString())) {
                        if (!Set.of("jakarta.faces." + library, "http://xmlns.jcp.org/jsf/" + library,
                                "http://java.sun.com/jsf/" + library).contains(attribute.getValueAsString())) {
                            throw unsupported(legacy, "prefix " + prefix + " belongs to another namespace");
                        }
                        return tag;
                    }
                }
            }
        }
        return ComponentXml.setAttribute(tag, key, "jakarta.faces." + library);
    }

    private static void validateAttributes(Xml.Tag tag, Set<String> supported) {
        for (Xml.Attribute attribute : tag.getAttributes()) {
            String name = attribute.getKeyAsString();
            if (!supported.contains(name) && !"xmlns".equals(name) && !name.startsWith("xmlns:")) {
                throw unsupported(tag.getName(), "unsupported attribute " + name);
            }
        }
    }

    private static IllegalStateException unsupported(String tag, String reason) {
        return new IllegalStateException("Ręczna migracja <" + tag + ">: " + reason
                + "; defer " + ComponentXml.localName(tag) + " with tagsMigratedLater.");
    }
}

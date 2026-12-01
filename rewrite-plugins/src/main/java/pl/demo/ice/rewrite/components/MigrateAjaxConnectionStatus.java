package pl.demo.ice.rewrite.components;

import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Content;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class MigrateAjaxConnectionStatus extends Recipe {
    private static final Set<String> PASSTHROUGH = Set.of("id", "rendered", "style", "styleClass");
    private static final Set<String> LABELS = Set.of("inactiveLabel", "activeLabel", "disconnectedLabel");
    private static final Set<String> FALSE_ONLY = Set.of("displayHourglassWhenActive", "showPopupOnDisconnect");

    // A successful AJAX update may recreate the widget before its global complete handler runs.
    private static final String RESTORE_READY = """
            if (xhr && ((xhr.status >= 200 && xhr.status < 300) || xhr.status === 304)) {
                queueMicrotask(function () {
                    var status = document.getElementById('#{component.clientId}');
                    if (status && Array.from(status.children).every(function (facet) { return facet.style.display === 'none'; })) {
                        var ready = document.getElementById(status.id + '_default');
                        if (ready) ready.style.display = '';
                    }
                });
            }
            """.replaceAll("\\s+", " ").trim();

    @Override public String getDisplayName() { return "Migrate ICEfaces connection status to PrimeFaces AJAX status"; }
    @Override public String getDescription() { return "Converts opt-in request status indicators to ready, pending and error facets."; }

    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                if (!"ice:outputConnectionStatus".equals(tag.getName())) return super.visitTag(tag, ctx);
                if (tag.getContent() != null && !tag.getContent().isEmpty()) {
                    throw unsupported("expected an empty status component");
                }
                List<Xml.Attribute> attributes = new ArrayList<>();
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    String name = attribute.getKeyAsString();
                    if (PASSTHROUGH.contains(name) || "xmlns".equals(name) || name.startsWith("xmlns:")) {
                        attributes.add(attribute);
                    } else if (!LABELS.contains(name) && !(FALSE_ONLY.contains(name) && "false".equals(attribute.getValueAsString()))) {
                        throw unsupported("unsupported attribute " + name);
                    }
                }
                Xml.Tag status = Xml.Tag.build("<p:ajaxStatus></p:ajaxStatus>").withPrefix(tag.getPrefix())
                        .withAttributes(attributes);
                status = ComponentXml.setAttribute(status, "delay", "0");
                status = ComponentXml.setAttribute(status, "oncomplete", RESTORE_READY);
                status = ensurePrefix(status, getCursor(), "f", "core");
                status = ensurePrefix(status, getCursor(), "h", "html");
                List<Content> facets = new ArrayList<>();
                facets.add(facet(tag, "default", "inactiveLabel", "Ready"));
                facets.add(facet(tag, "start", "activeLabel", "Working"));
                facets.add(facet(tag, "success", "inactiveLabel", "Ready"));
                facets.add(facet(tag, "error", "disconnectedLabel", "Request failed"));
                return autoFormat(status.withContent(facets), ctx, getCursor().getParentOrThrow());
            }
        };
    }

    private static Xml.Tag facet(Xml.Tag original, String event, String label, String defaultText) {
        Xml.Tag facet = Xml.Tag.build("<f:facet name=\"" + event + "\"><h:outputText/></f:facet>");
        Xml.Tag text = facet.getChildren().getFirst();
        Xml.Attribute value = original.getAttributes().stream().filter(attr -> label.equals(attr.getKeyAsString()))
                .findFirst().orElse(null);
        if (value == null) {
            text = ComponentXml.setAttribute(text, "value", defaultText);
        } else {
            text = text.withAttributes(List.of(value.withKey(value.getKey().withName("value")).withPrefix(" ")));
        }
        return facet.withContent(List.of(text));
    }

    private static Xml.Tag ensurePrefix(Xml.Tag status, Cursor cursor, String prefix, String library) {
        String key = "xmlns:" + prefix;
        String jakarta = "jakarta.faces." + library;
        for (Cursor scope = cursor; scope != null; scope = scope.getParent()) {
            if (scope.getValue() instanceof Xml.Tag tag) {
                for (Xml.Attribute attribute : tag.getAttributes()) {
                    if (key.equals(attribute.getKeyAsString())) {
                        if (!Set.of(jakarta, "http://xmlns.jcp.org/jsf/" + library,
                                "http://java.sun.com/jsf/" + library).contains(attribute.getValueAsString())) {
                            throw unsupported("prefix " + prefix + " belongs to another namespace");
                        }
                        return status;
                    }
                }
            }
        }
        return ComponentXml.setAttribute(status, key, jakarta);
    }

    private static IllegalStateException unsupported(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:outputConnectionStatus>: " + reason
                + "; defer outputConnectionStatus with tagsMigratedLater.");
    }
}

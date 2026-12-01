package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Moves simple ICEfaces confirmations to the PrimeFaces confirmation behavior. */
public final class MigrateConfirmation extends Recipe {
    private static final Set<String> SUPPORTED = Set.of("id", "title", "message", "acceptLabel", "cancelLabel", "rendered", "style", "styleClass");
    @Override public String getDisplayName() { return "Migrate ICEfaces confirmation dialog"; }
    @Override public String getDescription() { return "Migrates a simple confirmation dialog and its command links without replacing their contents."; }
    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Document visitDocument(Xml.Document document, ExecutionContext ctx) {
                List<Xml.Tag> dialogs = new ArrayList<>(), triggers = new ArrayList<>();
                new XmlIsoVisitor<ExecutionContext>() {
                    @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext context) {
                        if ("ice:panelConfirmation".equals(tag.getName())) dialogs.add(tag);
                        if (ComponentXml.attribute(tag, "panelConfirmation") != null) triggers.add(tag);
                        return super.visitTag(tag, context);
                    }
                }.visit(document, ctx);
                if (dialogs.isEmpty() && triggers.isEmpty()) return document;
                if (dialogs.isEmpty() || triggers.isEmpty()) throw new IllegalStateException("Unlinked confirmations require a project migration; defer panelConfirmation with tagsMigratedLater.");
                Map<String, Xml.Tag> byId = new LinkedHashMap<>();
                Xml.Tag global = dialogs.getFirst();
                for (Xml.Tag dialog : dialogs) {
                    String id = ComponentXml.attribute(dialog, "id");
                    if (id == null || byId.putIfAbsent(id, dialog) != null || !dialog.getChildren().isEmpty())
                        throw new IllegalStateException("Unsupported or duplicate confirmation; defer panelConfirmation with tagsMigratedLater.");
                    for (Xml.Attribute attribute : dialog.getAttributes()) {
                        String name = attribute.getKeyAsString();
                        if (!name.startsWith("xmlns") && !SUPPORTED.contains(name)) throw new IllegalStateException("Unsupported confirmation attribute " + name + "; defer panelConfirmation with tagsMigratedLater.");
                    }
                    if (dialogs.size() > 1 && (ComponentXml.attribute(dialog, "rendered") != null
                            || !java.util.Objects.equals(ComponentXml.attribute(global, "style"), ComponentXml.attribute(dialog, "style"))
                            || !java.util.Objects.equals(ComponentXml.attribute(global, "styleClass"), ComponentXml.attribute(dialog, "styleClass"))))
                        throw new IllegalStateException("Confirmations with different rendering or styles require a project migration; defer panelConfirmation with tagsMigratedLater.");
                }
                Set<String> linked = new LinkedHashSet<>();
                for (Xml.Tag trigger : triggers) {
                    String ref = ComponentXml.attribute(trigger, "panelConfirmation");
                    if (!byId.containsKey(ref) || !("ice:commandLink".equals(trigger.getName()) || "ice:commandButton".equals(trigger.getName())))
                        throw new IllegalStateException("Unsupported confirmation trigger; defer panelConfirmation with tagsMigratedLater.");
                    linked.add(ref);
                }
                if (linked.size() != dialogs.size()) throw new IllegalStateException("Unlinked confirmation requires a project migration; defer panelConfirmation with tagsMigratedLater.");
                return (Xml.Document) new XmlIsoVisitor<ExecutionContext>() {
                    @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext context) {
                        Xml.Tag result = super.visitTag(tag, context);
                        String ref = ComponentXml.attribute(result, "panelConfirmation");
                        if (ref != null && byId.containsKey(ref)) {
                            Xml.Tag dialog = byId.get(ref);
                            String title = ComponentXml.attribute(dialog, "title"), message = ComponentXml.attribute(dialog, "message");
                            String accept = ComponentXml.attribute(dialog, "acceptLabel"), cancel = ComponentXml.attribute(dialog, "cancelLabel");
                            result = ComponentXml.withoutAttribute(result, "panelConfirmation");
                            Xml.Tag confirm = Xml.Tag.build("<p:confirm/>");
                            if (title != null) confirm = ComponentXml.setAttribute(confirm, "header", title);
                            if (message != null) confirm = ComponentXml.setAttribute(confirm, "message", message);
                            if (dialogs.size() > 1) {
                                confirm = ComponentXml.setAttribute(confirm, "yesButtonLabel", accept == null ? "Accept" : accept);
                                confirm = ComponentXml.setAttribute(confirm, "noButtonLabel", cancel == null ? "Cancel" : cancel);
                            }
                            return ComponentXml.appendChild(result, confirm);
                        }
                        String id = ComponentXml.attribute(result, "id");
                        Xml.Tag dialog = id == null ? null : byId.get(id);
                        if (dialog == null || !dialog.getId().equals(result.getId())) return result;
                        String title = ComponentXml.attribute(dialog, "title");
                        String accept = ComponentXml.attribute(dialog, "acceptLabel"), cancel = ComponentXml.attribute(dialog, "cancelLabel");
                        for (String name : List.of("title", "message", "acceptLabel", "cancelLabel")) result = ComponentXml.withoutAttribute(result, name);
                        if (dialog.getId().equals(global.getId())) result = ComponentXml.setAttribute(result, "global", "true");
                        if (title != null) result = ComponentXml.setAttribute(result, "header", title);
                        Xml.Tag yes = Xml.Tag.build("<p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-yes\"/>");
                        Xml.Tag no = Xml.Tag.build("<p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-no\"/>");
                        yes = ComponentXml.setAttribute(yes, "value", accept == null ? "Accept" : accept);
                        no = ComponentXml.setAttribute(no, "value", cancel == null ? "Cancel" : cancel);
                        result = ComponentXml.appendChild(result, yes);
                        return ComponentXml.appendChild(result, no);
                    }
                }.visit(document, ctx);
            }
        };
    }
}

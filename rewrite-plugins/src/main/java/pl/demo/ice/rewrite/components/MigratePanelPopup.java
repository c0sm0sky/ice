package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;
import org.openrewrite.xml.tree.Content;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Moves ICEfaces body facets into the dialog body while retaining header content. */
public final class MigratePanelPopup extends Recipe {
    private static final Set<String> SUPPORTED = Set.of("id", "rendered", "binding", "style", "styleClass",
            "visible", "draggable", "modal", "resizable", "autoCentre");
    @Override public String getDisplayName() { return "Migrate ICEfaces popup facets"; }
    @Override public String getDescription() { return "Preserves popup content and reports attributes or facets requiring manual migration."; }
    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag result = super.visitTag(tag, ctx);
                if (!"ice:panelPopup".equals(result.getName())) return result;
                for (Xml.Attribute attribute : result.getAttributes()) {
                    String name = attribute.getKeyAsString();
                    if (name.equals("xmlns") || name.startsWith("xmlns:")) continue;
                    if (!SUPPORTED.contains(name) || ("autoCentre".equals(name)
                            && !"true".equals(attribute.getValueAsString()))) {
                        throw new IllegalStateException("ICEfaces panelPopup attribute " + name
                                + " requires a project-specific migration; defer panelPopup with tagsMigratedLater.");
                    }
                }
                boolean header = false, body = false;
                List<Content> content = new ArrayList<>();
                if (result.getContent() != null) for (Content item : result.getContent()) {
                    if (!(item instanceof Xml.Tag child) || !"f:facet".equals(child.getName())) {
                        content.add(item);
                        continue;
                    }
                    String name = ComponentXml.attribute(child, "name");
                    if ("header".equals(name) && !header) {
                        header = true;
                        content.add(child);
                    } else if ("body".equals(name) && !body) {
                        body = true;
                        if (child.getContent() != null) content.addAll(child.getContent());
                    } else {
                        throw new IllegalStateException("ICEfaces panelPopup facet " + name
                                + " requires a project-specific migration; defer panelPopup with tagsMigratedLater.");
                    }
                }
                result = result.withContent(content);
                if ("true".equals(ComponentXml.attribute(result, "autoCentre")))
                    result = ComponentXml.withoutAttribute(result, "autoCentre");
                return result;
            }
        };
    }
}

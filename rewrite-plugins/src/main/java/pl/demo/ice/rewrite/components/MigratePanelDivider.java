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

/** Converts the two divider facets into splitter panels without replacing their contents. */
public final class MigratePanelDivider extends Recipe {
    private static final Set<String> SUPPORTED = Set.of("id", "rendered", "binding", "style", "styleClass", "orientation", "dividerPosition");
    @Override public String getDisplayName() { return "Migrate ICEfaces panel divider"; }
    @Override public String getDescription() { return "Converts divider facets to PrimeFaces splitter panels."; }
    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag result = super.visitTag(tag, ctx);
                if (!"ice:panelDivider".equals(result.getName())) return result;
                for (Xml.Attribute attribute : result.getAttributes()) {
                    String name = attribute.getKeyAsString();
                    if (!name.startsWith("xmlns") && !SUPPORTED.contains(name))
                        throw new IllegalStateException("Unsupported panelDivider attribute " + name + "; defer panelDivider with tagsMigratedLater.");
                }
                String orientation = ComponentXml.attribute(result, "orientation");
                String position = ComponentXml.attribute(result, "dividerPosition");
                if (orientation == null) orientation = "vertical";
                if ((!"vertical".equalsIgnoreCase(orientation) && !"horizontal".equalsIgnoreCase(orientation))
                        || (position != null && (!position.matches("[0-9]{1,3}") || Integer.parseInt(position) < 1 || Integer.parseInt(position) > 99)))
                    throw new IllegalStateException("Unsupported panelDivider orientation or position; defer panelDivider with tagsMigratedLater.");
                Xml.Tag first = null, second = null;
                for (Xml.Tag child : result.getChildren()) {
                    if (!"f:facet".equals(child.getName())) throw new IllegalStateException("Unsupported panelDivider children; defer panelDivider with tagsMigratedLater.");
                    String name = ComponentXml.attribute(child, "name");
                    if ("first".equals(name) && first == null) first = child;
                    else if ("second".equals(name) && second == null) second = child;
                    else throw new IllegalStateException("Unsupported panelDivider facet; defer panelDivider with tagsMigratedLater.");
                }
                if (first == null || second == null) throw new IllegalStateException("Missing panelDivider facet; defer panelDivider with tagsMigratedLater.");
                Xml.Tag left = Xml.Tag.build("<p:splitterPanel></p:splitterPanel>").withPrefix(first.getPrefix()).withContent(first.getContent());
                Xml.Tag right = Xml.Tag.build("<p:splitterPanel></p:splitterPanel>").withPrefix(second.getPrefix()).withContent(second.getContent());
                if (position != null) {
                    left = ComponentXml.setAttribute(left, "size", position);
                    right = ComponentXml.setAttribute(right, "size", Integer.toString(100 - Integer.parseInt(position)));
                }
                List<Content> content = new ArrayList<>();
                if (result.getContent() != null) for (Content item : result.getContent()) {
                    if (item == first) content.add(left);
                    else if (item == second) content.add(right);
                    else content.add(item);
                }
                result = result.withContent(content);
                result = ComponentXml.withoutAttribute(result, "orientation");
                result = ComponentXml.withoutAttribute(result, "dividerPosition");
                return ComponentXml.setAttribute(result, "layout", "vertical".equalsIgnoreCase(orientation) ? "horizontal" : "vertical");
            }
        };
    }
}

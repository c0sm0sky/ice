package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;
import org.openrewrite.xml.tree.Content;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reverses ICEfaces menu target-to-overlay links. */
public final class MigrateLinkedComponents extends Recipe {
    private final String attr;
    private final boolean enabled;
    public MigrateLinkedComponents(String attr, boolean enabled) {
        this.attr = attr;
        this.enabled = enabled;
    }
    @Override public String getDisplayName() { return "Migrate ICEfaces overlay links"; }
    @Override public String getDescription() { return "Moves menu and tooltip target references to PrimeFaces overlays."; }
    @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new XmlIsoVisitor<>() {
            @Override public Xml.Document visitDocument(Xml.Document document, ExecutionContext ctx) {
                Map<String, List<Xml.Tag>> ids = new LinkedHashMap<>();
                List<Xml.Tag> targets = new ArrayList<>();
                Map<java.util.UUID, java.util.UUID> parents = new LinkedHashMap<>();
                boolean tooltip = "panelTooltip".equals(attr);
                new XmlIsoVisitor<ExecutionContext>() {
                    @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext context) {
                        String id = ComponentXml.attribute(tag, "id");
                        if (id != null) ids.computeIfAbsent(id, unused -> new ArrayList<>()).add(tag);
                        if (enabled && ComponentXml.attribute(tag, attr) != null) targets.add(tag);
                        Xml.Tag parent = getCursor().getParentOrThrow().firstEnclosing(Xml.Tag.class);
                        if (parent != null) parents.put(tag.getId(), parent.getId());
                        return super.visitTag(tag, context);
                    }
                }.visit(document, ctx);
                Map<java.util.UUID, String> targetIds = new LinkedHashMap<>();
                Map<java.util.UUID, String> overlayTargets = new LinkedHashMap<>();
                Set<String> usedIds = new LinkedHashSet<>(ids.keySet());
                for (Xml.Tag target : targets) {
                    String ref = ComponentXml.attribute(target, attr);
                    if (ref == null) continue;
                    String expected = "ice:" + attr;
                    List<Xml.Tag> candidates = ids.getOrDefault(ref, List.of()).stream().filter(t -> expected.equals(t.getName())).toList();
                    if (candidates.size() != 1 || overlayTargets.containsKey(candidates.getFirst().getId()))
                        throw new IllegalStateException("Ambiguous ICEfaces " + attr + " reference " + ref + "; defer the overlay with tagsMigratedLater.");
                    if (tooltip && (!ref.matches("[A-Za-z_][A-Za-z0-9_-]*")
                            || parents.get(target.getId()) == null
                            || !parents.get(target.getId()).equals(parents.get(candidates.getFirst().getId())))) {
                        throw tooltipError("expected a static reference to a sibling tooltip");
                    }
                    String targetId = targetIds.getOrDefault(target.getId(), ComponentXml.attribute(target, "id"));
                    if (targetId == null) {
                        targetId = ref + "Target";
                        int suffix = 2;
                        while (!usedIds.add(targetId)) targetId = ref + "Target" + suffix++;
                    }
                    if (tooltip && (!targetId.matches("[A-Za-z_][A-Za-z0-9_-]*")
                            || ids.getOrDefault(targetId, List.of()).size() > 1)) {
                        throw tooltipError("expected a unique static target id");
                    }
                    targetIds.put(target.getId(), targetId);
                    overlayTargets.put(candidates.getFirst().getId(), targetId);
                }
                return (Xml.Document) new XmlIsoVisitor<ExecutionContext>() {
                    @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext context) {
                        Xml.Tag result = super.visitTag(tag, context);
                        String targetId = targetIds.get(result.getId());
                        if (targetId != null) {
                            result = ComponentXml.setAttribute(result, "id", targetId);
                            result = ComponentXml.withoutAttribute(result, attr);
                        }
                        String target = overlayTargets.get(result.getId());
                        if (target != null) {
                            if (ComponentXml.attribute(result, "for") != null)
                                throw new IllegalStateException("ICEfaces overlay already has a target; defer it with tagsMigratedLater.");
                            result = ComponentXml.setAttribute(result, "for", target);
                        }
                        if (tooltip && "ice:panelTooltip".equals(result.getName())) {
                            if (target == null) throw tooltipError("missing target");
                            result = tooltipContent(result);
                        }
                        return result;
                    }
                }.visit(document, ctx);
            }
        };
    }

    private static IllegalStateException tooltipError(String reason) {
        return new IllegalStateException("Ręczna migracja <ice:panelTooltip>: " + reason
                + "; defer panelTooltip with tagsMigratedLater.");
    }

    private static Xml.Tag tooltipContent(Xml.Tag tag) {
        for (Xml.Attribute attribute : tag.getAttributes()) {
            String name = attribute.getKeyAsString();
            if (!Set.of("id", "style", "styleClass", "rendered", "for").contains(name)) {
                throw tooltipError("unsupported attribute " + name);
            }
        }
        List<Content> content = new ArrayList<>();
        Set<String> facets = new LinkedHashSet<>();
        if (tag.getContent() != null) for (Content item : tag.getContent()) {
            if (item instanceof Xml.Tag facet && "f:facet".equals(facet.getName())) {
                String name = ComponentXml.attribute(facet, "name");
                if (!Set.of("header", "body").contains(name == null ? "" : name)
                        || facet.getAttributes().size() != 1 || !facets.add(name)) {
                    throw tooltipError("unsupported or duplicate facet " + name);
                }
                Xml.Tag block = Xml.Tag.build("<div></div>").withPrefix(facet.getPrefix());
                content.add(facet.getContent() == null ? block : block.withContent(facet.getContent()));
            } else {
                content.add(item);
            }
        }
        return tag.withContent(content);
    }
}

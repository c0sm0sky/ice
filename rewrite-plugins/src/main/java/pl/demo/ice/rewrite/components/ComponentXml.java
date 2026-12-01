package pl.demo.ice.rewrite.components;

import org.openrewrite.xml.tree.Xml;
import org.openrewrite.xml.tree.Content;

import java.util.ArrayList;
import java.util.List;

final class ComponentXml {
    private ComponentXml() {}

    static String localName(String name) {
        return name.substring(name.indexOf(':') + 1);
    }

    static Xml.Tag withoutAttribute(Xml.Tag tag, String name) {
        List<Xml.Attribute> attributes = new ArrayList<>(tag.getAttributes().size());
        boolean changed = false;
        for (Xml.Attribute attribute : tag.getAttributes()) {
            if (name.equals(localName(attribute.getKeyAsString()))) changed = true;
            else attributes.add(attribute);
        }
        return changed ? tag.withAttributes(attributes) : tag;
    }

    static Xml.Tag setAttribute(Xml.Tag tag, String name, String value) {
        List<Xml.Attribute> attributes = new ArrayList<>(tag.getAttributes());
        for (int i = 0; i < attributes.size(); i++) {
            if (name.equals(localName(attributes.get(i).getKeyAsString()))) {
                attributes.set(i, attributes.get(i).withValue(attributes.get(i).getValue().withValue(value)));
                return tag.withAttributes(attributes);
            }
        }
        String escaped = value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;");
        attributes.add(Xml.Tag.build("<holder " + name + "=\"" + escaped + "\"/>")
                .getAttributes().get(0).withPrefix(" "));
        return tag.withAttributes(attributes);
    }

    static Xml.Tag appendChild(Xml.Tag parent, Xml.Tag child) {
        List<Content> content = parent.getContent() == null
                ? new ArrayList<>() : new ArrayList<>(parent.getContent());
        if (content.isEmpty()) {
            String indent = parent.getPrefix().isBlank() ? "\n  " : parent.getPrefix();
            Xml.Tag.Closing closing = parent.getClosing();
            if (closing == null) {
                closing = Xml.Tag.build("<holder></holder>").getClosing().withName(parent.getName());
            }
            content.add(child.withPrefix(indent + "  "));
            return parent.withContent(content).withClosing(closing.withPrefix(indent));
        }

        String indent = parent.getChildren().isEmpty()
                ? "\n    " : parent.getChildren().getLast().getPrefix();
        int insertionPoint = content.size();
        if (content.get(insertionPoint - 1) instanceof Xml.CharData data && data.getText().isBlank()) {
            insertionPoint--;
        }
        content.add(insertionPoint, child.withPrefix(indent));
        return parent.withContent(content);
    }

    static String attribute(Xml.Tag tag, String name) {
        return tag.getAttributes().stream()
                .filter(attribute -> name.equals(localName(attribute.getKeyAsString())))
                .map(Xml.Attribute::getValueAsString).findFirst().orElse(null);
    }
}

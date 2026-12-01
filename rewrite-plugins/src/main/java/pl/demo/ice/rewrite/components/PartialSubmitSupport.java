package pl.demo.ice.rewrite.components;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.text.CreateTextFile;
import org.openrewrite.maven.AddDependency;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;
import org.openrewrite.xml.tree.Content;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static pl.demo.ice.rewrite.components.ComponentXml.*;

/** Migrates partialSubmit on PrimeFaces components and installs its shared client runtime. */
public final class PartialSubmitSupport extends Recipe {
    private static final String PARTIAL_SUBMIT_SCRIPT_RESOURCE = "/primefaces-partial-submit.js";
    private final boolean useDedicatedAttribute;
    private final String listenerPackage;
    private final String listenerPath;
    private final String scriptPath;
    private final String elVersion;

    public PartialSubmitSupport(boolean useDedicatedAttribute, String listenerPackage, String listenerPath, String scriptPath, String elVersion) {
        this.useDedicatedAttribute = useDedicatedAttribute;
        this.listenerPackage = listenerPackage;
        this.listenerPath = listenerPath;
        this.scriptPath = scriptPath;
        this.elVersion = elVersion;
    }
    private static final Set<String> EDITABLE = Set.of("selectOneMenu", "selectOneListbox",
            "selectManyListbox", "selectOneRadio", "selectManyCheckbox", "selectBooleanCheckbox",
            "inputText", "inputTextarea", "inputSecret", "password", "datePicker", "autoComplete");
    private String[] scriptCoordinates() {
        if (scriptPath == null || !scriptPath.matches(".*/resources/[^/]+/[^/]+\\.js"))
            throw new IllegalStateException("Configure partialSubmitScriptPath under a JSF resources/{library}/ directory.");
        String remainder = scriptPath.substring(scriptPath.indexOf("/resources/") + "/resources/".length());
        String[] segments = remainder.split("/");
        return new String[]{segments[0], segments[1]};
    }

    @Override
    public String getDisplayName() {
        return "Preserve ICEfaces partialSubmit with Faces lifecycle behavior";
    }

    @Override
    public String getDescription() {
        return "Renames ICEfaces partialSubmit to icePartialSubmit and lets the Faces listener attach AJAX behavior.";
    }

    @Override
    public List<Recipe> getRecipeList() {
        if (!useDedicatedAttribute) {
            try (InputStream resource = PartialSubmitSupport.class
                    .getResourceAsStream(PARTIAL_SUBMIT_SCRIPT_RESOURCE)) {
                if (resource == null) throw new IllegalStateException("Missing recipe resource: " + PARTIAL_SUBMIT_SCRIPT_RESOURCE);
                String script = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
                return List.of(new CreateTextFile(script, scriptPath, false));
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read recipe resource: " + PARTIAL_SUBMIT_SCRIPT_RESOURCE, e);
            }
        }
        try {
            String listener;
            try (InputStream source = PartialSubmitSupport.class.getResourceAsStream("PartialSubmitPhaseListener.java")) {
                if (source == null) throw new IllegalStateException("Missing partial-submit listener resource");
                listener = new String(source.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (listenerPackage == null || !listenerPackage.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")
                    || listenerPath == null || listenerPath.isBlank() || elVersion == null || elVersion.isBlank())
                throw new IllegalStateException("Configure partialSubmitListenerPackage, partialSubmitListenerPath and partialSubmitElVersion for the ICE partial-submit listener.");
            String packagePath = listenerPackage.replace('.', '/') + "/PartialSubmitPhaseListener.java";
            if (!listenerPath.replace('\\', '/').endsWith("/" + packagePath))
                throw new IllegalStateException("partialSubmitListenerPath must end with " + packagePath);
            int packageStart = listener.indexOf("package ");
            int packageEnd = listener.indexOf(';', packageStart);
            if (packageStart < 0 || packageEnd < 0)
                throw new IllegalStateException("The partial-submit listener source must declare a Java package.");
            listener = listener.substring(0, packageStart) + "package " + listenerPackage + ";"
                    + listener.substring(packageEnd + 1);
            return List.of(
                    new CreateTextFile(listener, listenerPath, false),
                    new AddDependency("jakarta.el", "jakarta.el-api", elVersion, null, "provided", null,
                            null, null, null, null, null, null)
            );
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read partial-submit listener resource", e);
        }
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        String listenerClass = listenerPackage == null ? "" : listenerPackage + ".PartialSubmitPhaseListener";
        String[] scriptCoordinates = useDedicatedAttribute ? null : scriptCoordinates();
        return new XmlIsoVisitor<>() {
        @Override
        public Xml.Document visitDocument(Xml.Document document, ExecutionContext ctx) {
            Xml.Document updated = super.visitDocument(document, ctx);
            if (!useDedicatedAttribute) return updated;
            if (updated.getSourcePath() == null
                    || !updated.getSourcePath().toString().replace('\\', '/').endsWith("/faces-config.xml")
                    || !"faces-config".equals(localName(updated.getRoot().getName()))) {
                return updated;
            }

            Xml.Tag root = updated.getRoot();
            List<Content> content = root.getContent() == null
                    ? new ArrayList<>() : new ArrayList<>(root.getContent());
            boolean[] listenerPresent = {false};
            for (int i = 0; i < content.size(); i++) {
                if (!(content.get(i) instanceof Xml.Tag child)) continue;
                if ("lifecycle".equals(localName(child.getName()))) {
                    content.set(i, migrateLifecycle(child, listenerPresent, listenerClass));
                }
            }
            root = root.withContent(content);
            if (!listenerPresent[0]) {
                Xml.Tag lifecycle = Xml.Tag.build("<lifecycle><phase-listener>" + listenerClass
                        + "</phase-listener></lifecycle>");
                listenerPresent[0] = true;
                root = appendFacesChild(root, lifecycle);
            }
            return updated.withRoot(root);
        }
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                Xml.Tag updated = super.visitTag(tag, ctx);
                if (updated.getName().startsWith("ice:")
                        && Set.of("commandLink", "commandButton", "menuItem").contains(localName(updated.getName()))) {
                    if (attribute(updated, "process") == null) updated = setAttribute(updated, "process", "@form");
                    if (attribute(updated, "update") == null) updated = setAttribute(updated, "update", "@form");
                }
                if (!useDedicatedAttribute) {
                    if ("head".equals(localName(updated.getName())) && updated.getChildren().stream().noneMatch(child ->
                            "outputScript".equals(localName(child.getName())) && scriptCoordinates[1].equals(attribute(child, "name")))) {
                        String prefix = updated.getName().contains(":") ? updated.getName().substring(0, updated.getName().indexOf(':')) : "h";
                        updated = appendChild(updated, Xml.Tag.build("<" + prefix + ":outputScript library=\"" + scriptCoordinates[0] + "\" name=\"" + scriptCoordinates[1] + "\" target=\"head\"/>"));
                    }
                    String local = localName(updated.getName());
                    if ((updated.getName().startsWith("ice:") || updated.getName().startsWith("p:") || updated.getName().startsWith("h:"))
                            && EDITABLE.contains(local) && "true".equals(attribute(updated, "partialSubmit"))) {
                        updated = withoutAttribute(updated, "partialSubmit");
                        boolean hasAjax = updated.getChildren().stream().anyMatch(child -> child instanceof Xml.Tag nested
                                && "ajax".equals(localName(nested.getName())) && nested.getName().startsWith("p:"));
                        if (!hasAjax) {
                            String process = "true".equals(attribute(updated, "immediate")) ? "@this" : "@form";
                            updated = appendChild(updated, Xml.Tag.build("<p:ajax process=\"" + process + "\" update=\"@form\" onstart=\"PrimeFacesPartialSubmit.capture(cfg.source)\" oncomplete=\"PrimeFacesPartialSubmit.restore()\" onerror=\"PrimeFacesPartialSubmit.clear()\" />"));
                        }
                    }
                    return updated;
                }
                if (!updated.getName().startsWith("ice:")) return updated;
                if (useDedicatedAttribute && "true".equals(attribute(updated, "partialSubmit")))
                    updated = setAttribute(withoutAttribute(updated, "partialSubmit"), "icePartialSubmit", "true");
                return updated;
            }
        };
    }

private static Xml.Tag migrateLifecycle(Xml.Tag lifecycle, boolean[] listenerPresent, String listenerClass) {
    List<Content> content = lifecycle.getContent() == null
            ? new ArrayList<>() : new ArrayList<>(lifecycle.getContent());
    content.removeIf(item -> {
        if (!(item instanceof Xml.Tag tag) || !"phase-listener".equals(localName(tag.getName()))) return false;
        String value = tag.getValue().orElse("").trim();
        if (!listenerClass.equals(value)) return false;
        if (listenerPresent[0]) return true;
        listenerPresent[0] = true;
        return false;
    });
    Xml.Tag migrated = lifecycle.withContent(content);
    if (listenerPresent[0]) return migrated;
    listenerPresent[0] = true;
    return appendFacesChild(migrated, Xml.Tag.build("<phase-listener>" + listenerClass + "</phase-listener>"));
}

private static Xml.Tag appendFacesChild(Xml.Tag parent, Xml.Tag child) {
    List<Content> content = parent.getContent() == null ? new ArrayList<>() : new ArrayList<>(parent.getContent());
    String indent = parent.getChildren().isEmpty()
            ? (parent.getPrefix().isBlank() ? "\n  " : parent.getPrefix() + "  ")
            : parent.getChildren().getLast().getPrefix();
    int insertionPoint = content.size();
    if (insertionPoint > 0 && content.get(insertionPoint - 1) instanceof Xml.CharData data
            && data.getText().isBlank()) {
        insertionPoint--;
    }
    content.add(insertionPoint, child.withPrefix(indent));
    Xml.Tag updated = parent.withContent(content);
    if (updated.getClosing() == null) {
        Xml.Tag.Closing closing = Xml.Tag.build("<holder></holder>").getClosing()
                .withName(parent.getName()).withPrefix(indent.substring(0, Math.max(0, indent.length() - 2)));
        updated = updated.withClosing(closing);
    }
    return updated;
}
}

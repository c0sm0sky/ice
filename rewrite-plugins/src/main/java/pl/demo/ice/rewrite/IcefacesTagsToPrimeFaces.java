package pl.demo.ice.rewrite;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.ChangeTagAttribute;
import org.openrewrite.xml.ChangeTagAttributeKey;
import org.openrewrite.xml.ChangeTagName;
import org.openrewrite.xml.AddTagAttribute;
import org.openrewrite.text.CreateTextFile;
import org.openrewrite.maven.AddDependency;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;
import org.openrewrite.xml.tree.Content;
import org.openrewrite.Option;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Migrates ICEfaces tags and their partial-submit behavior to PrimeFaces. */
public final class IcefacesTagsToPrimeFaces extends Recipe {
    private static final String PARTIAL_SUBMIT_SCRIPT_RESOURCE = "/primefaces-partial-submit.js";
    private static final String ICEFACES_TAGLIB = "META-INF/icefaces_component.tld";
    private static final String PRIMEFACES_TAGLIB = "META-INF/primefaces.taglib.xml";
    private static final String ICEFACES_PREFIX = "ice";
    private final boolean includePartialSubmitSupport;
    @Option(displayName = "Use the dedicated ICE partial-submit attribute",
            description = "Rename ICEfaces partialSubmit to icePartialSubmit. Disable to retain partialSubmit for the legacy migration mode.",
            example = "true", required = false)
    public Boolean useIcePartialSubmitAttribute = true;
    @Option(displayName = "Partial-submit listener package",
            description = "Java package for the generated Faces phase listener.",
            example = "example.migration.faces", required = false)
    public String partialSubmitListenerPackage;
    @Option(displayName = "Partial-submit listener source path",
            description = "Project-relative Java source path for the generated Faces phase listener.",
            example = "src/main/java/example/migration/faces/PartialSubmitPhaseListener.java", required = false)
    public String partialSubmitListenerPath;
    @Option(displayName = "Partial-submit script path",
            description = "Project-relative web resource path for the AJAX compatibility script.",
            example = "src/main/webapp/resources/js/primefaces-partial-submit.js", required = false)
    public String partialSubmitScriptPath;
    @Option(displayName = "Jakarta EL API version",
            description = "Provided Jakarta EL API version for the generated listener.",
            example = "6.0.0", required = false)
    public String partialSubmitElVersion;
    @Option(displayName = "Tags migrated by a later recipe",
            description = "ICEfaces tags handled by a later project recipe, including unsupported confirmation, popup, divider, tooltip, or context menu variants.",
            example = "outputResource")
    public Set<String> tagsMigratedLater = Set.of();

    public IcefacesTagsToPrimeFaces() {
        this(true);
    }

    IcefacesTagsToPrimeFaces(boolean includePartialSubmitSupport) {
        this.includePartialSubmitSupport = includePartialSubmitSupport;
    }

    public IcefacesTagsToPrimeFaces(Set<String> tagsMigratedLater) {
        this(tagsMigratedLater, true);
    }

    IcefacesTagsToPrimeFaces(Set<String> tagsMigratedLater, boolean includePartialSubmitSupport) {
        this(includePartialSubmitSupport);
        this.tagsMigratedLater = Set.copyOf(tagsMigratedLater);
    }
    /** Komponenty bez rzetelnego zamiennika jeden do jednego; migracja podaje wskazówkę ręcznej przebudowy. */
    private static final Map<String, String> MANUAL_MIGRATIONS = Map.ofEntries(
            Map.entry("gMapControl", "przenieś ustawienia kontrolek do atrybutów/modelu p:gmap"),
            Map.entry("gMapDirection", "zastąp kierunki osobnym modelem i API mapy używanym przez p:gmap"),
            Map.entry("gMapGeoXml", "przenieś warstwy GeoXML do modelu mapy lub własnej warstwy JavaScript"),
            Map.entry("gMapLatLng", "przenieś współrzędne do modelu/obiektu mapy PrimeFaces"),
            Map.entry("gMapLatLngs", "przenieś listę współrzędnych do modelu/obiektu mapy PrimeFaces"),
            Map.entry("gMapMarker", "przenieś znaczniki do modelu mapy PrimeFaces"),
            Map.entry("menuItems", "przebuduj dynamiczne menu jako model p:menu/p:submenu"),
            Map.entry("outputConnectionStatus", "zastąp własnym wskaźnikiem połączenia; p:poll nie jest równoważny"),
            Map.entry("outputDeclaration", "przenieś deklarację DOCTYPE poza drzewo komponentów XHTML"),
            Map.entry("outputResource", "zastąp p:fileDownload i dostarcz org.primefaces.model.StreamedContent"),
            Map.entry("panelBorder", "przebuduj regiony north/south/east/west/center w układzie CSS lub komponentach"),
            Map.entry("panelCollapsible", "użyj p:panel toggleable=true i przenieś stan/zdarzenia rozwijania"),
            Map.entry("panelLayout", "przebuduj pozycjonowanie w układzie CSS/Grid"),
            Map.entry("panelPositioned", "przenieś pozycjonowanie i iterację do XHTML/CSS oraz ui:repeat"),
            Map.entry("panelSeries", "przenieś generowanie powtarzanych komponentów do ui:repeat"),
            Map.entry("panelStack", "przebuduj przełączanie paneli; p:tabView ma inną semantykę"),
            Map.entry("panelTooltip", "PrimeFaces nie ma równoważnych facetów header/body; przenieś treść i cel tooltipa do recepty projektu"),
            Map.entry("portlet", "zastąp kontenerem p:panel lub własnym układem portletu"),
            Map.entry("setEventPhase", "przenieś obsługę do p:ajax i dobierz właściwy cykl przetwarzania JSF"),
            Map.entry("tabChangeListener", "obsłuż zmianę zakładki przez p:ajax event=tabChange"));
    private static final Map<String, String> JSF_AND_RENAMED_EQUIVALENTS = Map.ofEntries(
            Map.entry("commandSortHeader", "h:panelGroup"),
            Map.entry("form", "h:form"),
            Map.entry("inputHidden", "h:inputHidden"),
            Map.entry("inputSecret", "p:password"),
            Map.entry("inputFile", "p:fileUpload"),
            Map.entry("inputRichText", "p:textEditor"),
            Map.entry("loadBundle", "f:loadBundle"),
            Map.entry("menuBar", "p:menubar"),
            Map.entry("menuItem", "p:menuitem"),
            Map.entry("menuItemSeparator", "p:divider"),
            Map.entry("menuPopup", "p:contextMenu"),
            Map.entry("outputBody", "h:body"),
            Map.entry("outputChart", "p:chart"),
            Map.entry("outputFormat", "h:outputFormat"),
            Map.entry("outputHead", "h:head"),
            Map.entry("outputHtml", "html"),
            Map.entry("outputLink", "h:outputLink"),
            Map.entry("outputMedia", "p:media"),
            Map.entry("outputProgress", "p:progressBar"),
            Map.entry("outputStyle", "h:outputStylesheet"),
            Map.entry("outputText", "h:outputText"),
            Map.entry("panelDivider", "p:splitter"),
            Map.entry("panelGroup", "h:panelGroup"),
            Map.entry("panelConfirmation", "p:confirmDialog"),
            Map.entry("panelPopup", "p:dialog"),
            Map.entry("panelTab", "p:tab"),
            Map.entry("panelTabSet", "p:tabView"),
            Map.entry("radio", "h:selectOneRadio"),
            Map.entry("selectInputDate", "p:datePicker"),
            Map.entry("selectInputText", "p:autoComplete"),
            Map.entry("selectManyListbox", "h:selectManyListbox"),
            Map.entry("gMap", "p:gmap"));

    @Override
    public String getDisplayName() {
        return "Migrate ICEfaces tags and partial submits to PrimeFaces";
    }

    @Override
    public String getDescription() {
        return "Maps ICEfaces tags to PrimeFaces and Jakarta Faces, migrates partialSubmit behavior, installs its runtime script, and stops on components requiring structural or Java-bean migration.";
    }

    @Override
    public List<Recipe> getRecipeList() {
        Set<String> icefacesTags = readTagNames(ICEFACES_TAGLIB, "tag", "name");
        Set<String> primefacesTags = readTagNames(PRIMEFACES_TAGLIB, "tag", "tag-name");
        Map<String, String> mappings = new LinkedHashMap<>();
        icefacesTags.stream().filter(primefacesTags::contains)
                .forEach(tag -> mappings.put(tag, "p:" + tag));
        JSF_AND_RENAMED_EQUIVALENTS.forEach((oldName, newName) -> {
            if (!icefacesTags.contains(oldName)) {
                throw new IllegalStateException("ICEfaces tag is absent from its TLD: " + oldName);
            }
            String targetPrefix = prefix(newName);
            String targetTag = localName(newName);
            if ("p".equals(targetPrefix) && !primefacesTags.contains(targetTag)) {
                throw new IllegalStateException("PrimeFaces tag is absent from its tag library: " + targetTag);
            }
            mappings.put(oldName, newName);
        });
        Set<String> unmappedTags = new LinkedHashSet<>(icefacesTags);
        unmappedTags.removeAll(mappings.keySet());
        unmappedTags.remove("dataPaginator"); // MigrateIcefacesDataPaginator handles this structural mapping.
        unmappedTags.remove("rowSelector"); // MigrateIcefacesRowSelector infers the model and stable row key.
        if (!unmappedTags.equals(MANUAL_MIGRATIONS.keySet())) {
            Set<String> unclassified = new LinkedHashSet<>(unmappedTags);
            unclassified.removeAll(MANUAL_MIGRATIONS.keySet());
            Set<String> stale = new LinkedHashSet<>(MANUAL_MIGRATIONS.keySet());
            stale.removeAll(unmappedTags);
            throw new IllegalStateException("Taglib ICEfaces nie ma pełnej klasyfikacji. Nowe: " + unclassified
                    + "; nieaktualne: " + stale);
        }
        Set<String> deferrableTags = new LinkedHashSet<>(MANUAL_MIGRATIONS.keySet());
        deferrableTags.add("panelPopup");
        deferrableTags.add("panelDivider");
        deferrableTags.add("menuPopup");
        deferrableTags.add("panelConfirmation");
        if (!deferrableTags.containsAll(tagsMigratedLater)) {
            Set<String> unsupportedOverrides = new LinkedHashSet<>(tagsMigratedLater);
            unsupportedOverrides.removeAll(deferrableTags);
            throw new IllegalStateException("Nie można odroczyć nieznanych tagów ICEfaces: " + unsupportedOverrides);
        }

        if (tagsMigratedLater.contains("panelPopup")) mappings.remove("panelPopup");
        if (tagsMigratedLater.contains("panelDivider")) mappings.remove("panelDivider");
        if (tagsMigratedLater.contains("menuPopup")) mappings.remove("menuPopup");
        if (tagsMigratedLater.contains("panelConfirmation")) mappings.remove("panelConfirmation");
        List<Recipe> recipes = new java.util.ArrayList<>();
        if (!tagsMigratedLater.contains("panelPopup")) recipes.add(new MigratePanelPopup());
        if (!tagsMigratedLater.contains("panelDivider")) recipes.add(new MigratePanelDivider());
        recipes.add(new MigrateLinkedComponents(!tagsMigratedLater.contains("menuPopup")));
        if (!tagsMigratedLater.contains("panelConfirmation")) recipes.add(new MigrateConfirmation());
        recipes.add(new MigrateIcefacesDataPaginator());
        recipes.add(new MigrateIcefacesTableSorting());
        recipes.add(new MigrateIcefacesRowSelector());
        recipes.add(new org.openrewrite.xml.RemoveXmlTag(
                "//*[local-name()='application']/*[local-name()='view-handler' and text()='com.icesoft.faces.facelets.D2DFaceletViewHandler']",
                "**/faces-config.xml"));

        if (includePartialSubmitSupport) recipes.add(new PartialSubmitSupport(
                useIcePartialSubmitAttribute == null || useIcePartialSubmitAttribute,
                partialSubmitListenerPackage, partialSubmitListenerPath, partialSubmitScriptPath, partialSubmitElVersion));
        Set<String> handledTags = new LinkedHashSet<>(mappings.keySet());
        handledTags.addAll(tagsMigratedLater);
        handledTags.add("dataPaginator");
        recipes.add(new FailOnUnmappedIcefacesTags(handledTags));
        mappings.forEach((oldName, newName) -> recipes.add(
                new ChangeTagName("//" + ICEFACES_PREFIX + ":" + oldName, newName)));
        // Przepisz elementy, zanim zmienisz deklarację xmlns:ice; w przeciwnym razie XPath ice:* traci prefiks.
        if (tagsMigratedLater.isEmpty()) {
            recipes.add(new ChangeTagAttributeKey("//@xmlns:ice", "xmlns:p"));
        } else {
            recipes.add(new AddTagAttribute("//*[@xmlns:ice]", "xmlns:p", "http://primefaces.org/ui"));
        }
        recipes.add(new ChangeTagAttribute("//*[@xmlns:p]", "xmlns:p",
                "http://primefaces.org/ui", "http://www.icesoft.com/icefaces/component", false));
        // Migracja Jakarta może wcześniej przepisać URI ICEfaces na wartość tymczasową "primefaces".
        // Ustawiamy docelowy URI bez warunku na poprzednią wartość.
        recipes.add(new ChangeTagAttribute("//*[local-name()='view']", "xmlns:p",
                "http://primefaces.org/ui", null, false));
        recipes.add(new ChangeTagAttribute("//*[local-name()='composition']", "xmlns:p",
                "http://primefaces.org/ui", null, false));
        // ICEfaces command links submit through AJAX by default; preserve that behavior explicitly in PrimeFaces.
        recipes.add(new AddTagAttribute("//p:commandLink", "ajax", "true"));
        // ICEfaces menu items that invoke actions also migrate to AJAX PrimeFaces menu items.
        recipes.add(new AddTagAttribute("//p:menuitem", "ajax", "true"));
        // Zamień statyczne ścieżki JSF resources/{library}/{name} na atrybuty biblioteki Faces.
        recipes.add(new MigrateFacesResourceUrlsToLibrary());
        // Zachowaj etykiety panelTab po zmianie ich na p:tab.
        recipes.add(new ChangeTagAttributeKey("//p:tab/@label", "title"));
        return recipes;
    }

    static Set<String> getIcefacesTagNames() {
        return readTagNames(ICEFACES_TAGLIB, "tag", "name");
    }

    static Set<String> getPrimefacesTagNames() {
        return readTagNames(PRIMEFACES_TAGLIB, "tag", "tag-name");
    }

    static Map<String, String> getManualMigrations() {
        return MANUAL_MIGRATIONS;
    }

    private static Set<String> readTagNames(String resource, String tagElement, String nameElement) {
        try (InputStream stream = IcefacesTagsToPrimeFaces.class.getClassLoader().getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IllegalStateException("Missing tag-library descriptor: " + resource);
            }
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var document = factory.newDocumentBuilder().parse(stream);
            var elements = document.getElementsByTagNameNS("*", tagElement);
            if (elements.getLength() == 0) {
                elements = document.getElementsByTagName(tagElement);
            }
            Set<String> names = new LinkedHashSet<>();
            for (int i = 0; i < elements.getLength(); i++) {
                var children = elements.item(i).getChildNodes();
                for (int j = 0; j < children.getLength(); j++) {
                    var child = children.item(j);
                    String localName = child.getLocalName() == null ? child.getNodeName() : child.getLocalName();
                    if (nameElement.equals(localName) && child.getTextContent() != null) {
                        names.add(child.getTextContent().trim());
                        break;
                    }
                }
            }
            if (names.isEmpty()) {
                throw new IllegalStateException("No tag names found in descriptor: " + resource);
            }
            return names;
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to read tag-library descriptor " + resource, exception);
        }
    }

    private static String prefix(String tagName) {
        int colon = tagName.indexOf(':');
        return colon < 0 ? "" : tagName.substring(0, colon);
    }

    private static String localName(String tagName) {
        int colon = tagName.indexOf(':');
        return colon < 0 ? tagName : tagName.substring(colon + 1);
    }

    /** Moves simple ICEfaces confirmations to the PrimeFaces confirmation behavior. */
    private static final class MigrateConfirmation extends Recipe {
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
                            if (PartialSubmitSupport.attribute(tag, "panelConfirmation") != null) triggers.add(tag);
                            return super.visitTag(tag, context);
                        }
                    }.visit(document, ctx);
                    if (dialogs.isEmpty() && triggers.isEmpty()) return document;
                    if (dialogs.isEmpty() || triggers.isEmpty()) throw new IllegalStateException("Unlinked confirmations require a project migration; defer panelConfirmation with tagsMigratedLater.");
                    Map<String, Xml.Tag> byId = new LinkedHashMap<>();
                    Xml.Tag global = dialogs.getFirst();
                    for (Xml.Tag dialog : dialogs) {
                        String id = PartialSubmitSupport.attribute(dialog, "id");
                        if (id == null || byId.putIfAbsent(id, dialog) != null || !dialog.getChildren().isEmpty())
                            throw new IllegalStateException("Unsupported or duplicate confirmation; defer panelConfirmation with tagsMigratedLater.");
                        for (Xml.Attribute attribute : dialog.getAttributes()) {
                            String name = attribute.getKeyAsString();
                            if (!name.startsWith("xmlns") && !SUPPORTED.contains(name)) throw new IllegalStateException("Unsupported confirmation attribute " + name + "; defer panelConfirmation with tagsMigratedLater.");
                        }
                        if (dialogs.size() > 1 && (PartialSubmitSupport.attribute(dialog, "rendered") != null
                                || !java.util.Objects.equals(PartialSubmitSupport.attribute(global, "style"), PartialSubmitSupport.attribute(dialog, "style"))
                                || !java.util.Objects.equals(PartialSubmitSupport.attribute(global, "styleClass"), PartialSubmitSupport.attribute(dialog, "styleClass"))))
                            throw new IllegalStateException("Confirmations with different rendering or styles require a project migration; defer panelConfirmation with tagsMigratedLater.");
                    }
                    Set<String> linked = new LinkedHashSet<>();
                    for (Xml.Tag trigger : triggers) {
                        String ref = PartialSubmitSupport.attribute(trigger, "panelConfirmation");
                        if (!byId.containsKey(ref) || !("ice:commandLink".equals(trigger.getName()) || "ice:commandButton".equals(trigger.getName())))
                            throw new IllegalStateException("Unsupported confirmation trigger; defer panelConfirmation with tagsMigratedLater.");
                        linked.add(ref);
                    }
                    if (linked.size() != dialogs.size()) throw new IllegalStateException("Unlinked confirmation requires a project migration; defer panelConfirmation with tagsMigratedLater.");
                    return (Xml.Document) new XmlIsoVisitor<ExecutionContext>() {
                        @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext context) {
                            Xml.Tag result = super.visitTag(tag, context);
                            String ref = PartialSubmitSupport.attribute(result, "panelConfirmation");
                            if (ref != null && byId.containsKey(ref)) {
                                Xml.Tag dialog = byId.get(ref);
                                String title = PartialSubmitSupport.attribute(dialog, "title"), message = PartialSubmitSupport.attribute(dialog, "message");
                                String accept = PartialSubmitSupport.attribute(dialog, "acceptLabel"), cancel = PartialSubmitSupport.attribute(dialog, "cancelLabel");
                                result = PartialSubmitSupport.withoutAttribute(result, "panelConfirmation");
                                Xml.Tag confirm = Xml.Tag.build("<p:confirm/>");
                                if (title != null) confirm = PartialSubmitSupport.setAttribute(confirm, "header", title);
                                if (message != null) confirm = PartialSubmitSupport.setAttribute(confirm, "message", message);
                                if (dialogs.size() > 1) {
                                    confirm = PartialSubmitSupport.setAttribute(confirm, "yesButtonLabel", accept == null ? "Accept" : accept);
                                    confirm = PartialSubmitSupport.setAttribute(confirm, "noButtonLabel", cancel == null ? "Cancel" : cancel);
                                }
                                return PartialSubmitSupport.appendChild(result, confirm);
                            }
                            String id = PartialSubmitSupport.attribute(result, "id");
                            Xml.Tag dialog = id == null ? null : byId.get(id);
                            if (dialog == null || !dialog.getId().equals(result.getId())) return result;
                            String title = PartialSubmitSupport.attribute(dialog, "title");
                            String accept = PartialSubmitSupport.attribute(dialog, "acceptLabel"), cancel = PartialSubmitSupport.attribute(dialog, "cancelLabel");
                            for (String name : List.of("title", "message", "acceptLabel", "cancelLabel")) result = PartialSubmitSupport.withoutAttribute(result, name);
                            if (dialog.getId().equals(global.getId())) result = PartialSubmitSupport.setAttribute(result, "global", "true");
                            if (title != null) result = PartialSubmitSupport.setAttribute(result, "header", title);
                            Xml.Tag yes = Xml.Tag.build("<p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-yes\"/>");
                            Xml.Tag no = Xml.Tag.build("<p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-no\"/>");
                            yes = PartialSubmitSupport.setAttribute(yes, "value", accept == null ? "Accept" : accept);
                            no = PartialSubmitSupport.setAttribute(no, "value", cancel == null ? "Cancel" : cancel);
                            result = PartialSubmitSupport.appendChild(result, yes);
                            return PartialSubmitSupport.appendChild(result, no);
                        }
                    }.visit(document, ctx);
                }
            };
        }
    }

    /** Reverses ICEfaces menu target-to-overlay links. */
    private static final class MigrateLinkedComponents extends Recipe {
        private final boolean menu;
        private MigrateLinkedComponents(boolean menu) { this.menu = menu; }
        @Override public String getDisplayName() { return "Migrate ICEfaces overlay links"; }
        @Override public String getDescription() { return "Moves menu and tooltip target references to PrimeFaces overlays."; }
        @Override public TreeVisitor<?, ExecutionContext> getVisitor() {
            return new XmlIsoVisitor<>() {
                @Override public Xml.Document visitDocument(Xml.Document document, ExecutionContext ctx) {
                    Map<String, List<Xml.Tag>> ids = new LinkedHashMap<>();
                    List<Xml.Tag> targets = new ArrayList<>();
                    new XmlIsoVisitor<ExecutionContext>() {
                        @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext context) {
                            String id = PartialSubmitSupport.attribute(tag, "id");
                            if (id != null) ids.computeIfAbsent(id, unused -> new ArrayList<>()).add(tag);
                            if (menu && PartialSubmitSupport.attribute(tag, "menuPopup") != null) targets.add(tag);
                            return super.visitTag(tag, context);
                        }
                    }.visit(document, ctx);
                    Map<java.util.UUID, String> targetIds = new LinkedHashMap<>();
                    Map<java.util.UUID, String> overlayTargets = new LinkedHashMap<>();
                    Set<String> usedIds = new LinkedHashSet<>(ids.keySet());
                    for (Xml.Tag target : targets) {
                        for (String attr : List.of("menuPopup")) {
                            String ref = PartialSubmitSupport.attribute(target, attr);
                            if (ref == null) continue;
                            String expected = "ice:menuPopup";
                            List<Xml.Tag> candidates = ids.getOrDefault(ref, List.of()).stream().filter(t -> expected.equals(t.getName())).toList();
                            if (candidates.size() != 1 || overlayTargets.containsKey(candidates.getFirst().getId()))
                                throw new IllegalStateException("Ambiguous ICEfaces " + attr + " reference " + ref + "; defer the overlay with tagsMigratedLater.");
                            String targetId = targetIds.getOrDefault(target.getId(), PartialSubmitSupport.attribute(target, "id"));
                            if (targetId == null) {
                                targetId = ref + "Target";
                                int suffix = 2;
                                while (!usedIds.add(targetId)) targetId = ref + "Target" + suffix++;
                            }
                            targetIds.put(target.getId(), targetId);
                            overlayTargets.put(candidates.getFirst().getId(), targetId);
                        }
                    }
                    return (Xml.Document) new XmlIsoVisitor<ExecutionContext>() {
                        @Override public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext context) {
                            Xml.Tag result = super.visitTag(tag, context);
                            String targetId = targetIds.get(result.getId());
                            if (targetId != null) {
                                result = PartialSubmitSupport.setAttribute(result, "id", targetId);
                                if (menu) result = PartialSubmitSupport.withoutAttribute(result, "menuPopup");
                            }
                            String target = overlayTargets.get(result.getId());
                            if (target != null) {
                                if (PartialSubmitSupport.attribute(result, "for") != null)
                                    throw new IllegalStateException("ICEfaces overlay already has a target; defer it with tagsMigratedLater.");
                                result = PartialSubmitSupport.setAttribute(result, "for", target);
                            }
                            return result;
                        }
                    }.visit(document, ctx);
                }
            };
        }
    }

    /** Converts the two divider facets into splitter panels without replacing their contents. */
    private static final class MigratePanelDivider extends Recipe {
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
                    String orientation = PartialSubmitSupport.attribute(result, "orientation");
                    String position = PartialSubmitSupport.attribute(result, "dividerPosition");
                    if (orientation == null) orientation = "vertical";
                    if ((!"vertical".equalsIgnoreCase(orientation) && !"horizontal".equalsIgnoreCase(orientation))
                            || (position != null && (!position.matches("[0-9]{1,3}") || Integer.parseInt(position) < 1 || Integer.parseInt(position) > 99)))
                        throw new IllegalStateException("Unsupported panelDivider orientation or position; defer panelDivider with tagsMigratedLater.");
                    Xml.Tag first = null, second = null;
                    for (Xml.Tag child : result.getChildren()) {
                        if (!"f:facet".equals(child.getName())) throw new IllegalStateException("Unsupported panelDivider children; defer panelDivider with tagsMigratedLater.");
                        String name = PartialSubmitSupport.attribute(child, "name");
                        if ("first".equals(name) && first == null) first = child;
                        else if ("second".equals(name) && second == null) second = child;
                        else throw new IllegalStateException("Unsupported panelDivider facet; defer panelDivider with tagsMigratedLater.");
                    }
                    if (first == null || second == null) throw new IllegalStateException("Missing panelDivider facet; defer panelDivider with tagsMigratedLater.");
                    Xml.Tag left = Xml.Tag.build("<p:splitterPanel></p:splitterPanel>").withPrefix(first.getPrefix()).withContent(first.getContent());
                    Xml.Tag right = Xml.Tag.build("<p:splitterPanel></p:splitterPanel>").withPrefix(second.getPrefix()).withContent(second.getContent());
                    if (position != null) {
                        left = PartialSubmitSupport.setAttribute(left, "size", position);
                        right = PartialSubmitSupport.setAttribute(right, "size", Integer.toString(100 - Integer.parseInt(position)));
                    }
                    List<Content> content = new ArrayList<>();
                    if (result.getContent() != null) for (Content item : result.getContent()) {
                        if (item == first) content.add(left);
                        else if (item == second) content.add(right);
                        else content.add(item);
                    }
                    result = result.withContent(content);
                    result = PartialSubmitSupport.withoutAttribute(result, "orientation");
                    result = PartialSubmitSupport.withoutAttribute(result, "dividerPosition");
                    return PartialSubmitSupport.setAttribute(result, "layout", "vertical".equalsIgnoreCase(orientation) ? "horizontal" : "vertical");
                }
            };
        }
    }

    /** Moves ICEfaces body facets into the dialog body while retaining header content. */
    private static final class MigratePanelPopup extends Recipe {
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
                        String name = PartialSubmitSupport.attribute(child, "name");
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
                    if ("true".equals(PartialSubmitSupport.attribute(result, "autoCentre")))
                        result = PartialSubmitSupport.withoutAttribute(result, "autoCentre");
                    return result;
                }
            };
        }
    }

    /** Migrates partialSubmit on PrimeFaces components and installs its shared client runtime. */
    static final class PartialSubmitSupport extends Recipe {
        private final boolean useDedicatedAttribute;
        private final String listenerPackage;
        private final String listenerPath;
        private final String scriptPath;
        private final String elVersion;

        PartialSubmitSupport() { this(true, null, null, null, null); }

        PartialSubmitSupport(boolean useDedicatedAttribute, String listenerPackage, String listenerPath, String scriptPath, String elVersion) {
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
                try (InputStream resource = IcefacesTagsToPrimeFaces.class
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
                try (InputStream source = IcefacesTagsToPrimeFaces.class.getResourceAsStream("/pl/demo/ice/rewrite/PartialSubmitPhaseListener.java")) {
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

        private static Xml.Tag withoutAttribute(Xml.Tag tag, String name) {
            List<Xml.Attribute> attributes = new ArrayList<>(tag.getAttributes().size());
            boolean changed = false;
            for (Xml.Attribute attribute : tag.getAttributes()) {
                if (name.equals(localName(attribute.getKeyAsString()))) changed = true;
                else attributes.add(attribute);
            }
            return changed ? tag.withAttributes(attributes) : tag;
        }

        private static Xml.Tag setAttribute(Xml.Tag tag, String name, String value) {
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

        private static Xml.Tag appendChild(Xml.Tag parent, Xml.Tag child) {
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

        private static String attribute(Xml.Tag tag, String name) {
            return tag.getAttributes().stream()
                    .filter(attribute -> name.equals(localName(attribute.getKeyAsString())))
                    .map(Xml.Attribute::getValueAsString).findFirst().orElse(null);
        }
    }

    /** Converts JSF resource URLs into library/name references without assuming a particular library or file. */
    private static final class MigrateFacesResourceUrlsToLibrary extends Recipe {
        @Override
        public String getDisplayName() {
            return "Convert JSF resource URLs to library references";
        }

        @Override
        public String getDescription() {
            return "Converts h:outputStylesheet href values under resources/{library}/{name} to library and name attributes.";
        }

        @Override
        public TreeVisitor<?, ExecutionContext> getVisitor() {
            return new XmlIsoVisitor<>() {
                @Override
                public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                    Xml.Tag updated = super.visitTag(tag, ctx);
                    if (!"h:outputStylesheet".equals(updated.getName())) return updated;
                    String href = updated.getAttributes().stream()
                            .filter(attribute -> "href".equals(attribute.getKeyAsString()))
                            .map(Xml.Attribute::getValueAsString)
                            .findFirst().orElse(null);
                    String[] resource = parseResourceUrl(href);
                    if (resource == null) return updated;
                    List<Xml.Attribute> attributes = new ArrayList<>(updated.getAttributes().size());
                    for (Xml.Attribute attribute : updated.getAttributes()) {
                        if (!"href".equals(attribute.getKeyAsString())) attributes.add(attribute);
                    }
                    updated = updated.withAttributes(attributes);
                    updated = setAttribute(updated, "name", resource[1]);
                    return setAttribute(updated, "library", resource[0]);
                }
            };
        }

        private static String[] parseResourceUrl(String href) {
            if (href == null || href.contains("?") || href.contains("#")
                    || href.contains("#{") || href.contains("${")) return null;
            String path = href;
            while (path.startsWith("../")) path = path.substring(3);
            while (path.startsWith("./")) path = path.substring(2);
            if (path.startsWith("/")) path = path.substring(1);
            if (!path.startsWith("resources/")) return null;
            String resourcePath = path.substring("resources/".length());
            int separator = resourcePath.indexOf('/');
            if (separator <= 0 || separator == resourcePath.length() - 1) return null;
            return new String[]{resourcePath.substring(0, separator), resourcePath.substring(separator + 1)};
        }

        private static Xml.Tag setAttribute(Xml.Tag tag, String name, String value) {
            List<Xml.Attribute> attributes = new ArrayList<>(tag.getAttributes());
            for (int i = 0; i < attributes.size(); i++) {
                if (name.equals(attributes.get(i).getKeyAsString())) {
                    attributes.set(i, attributes.get(i).withValue(attributes.get(i).getValue().withValue(value)));
                    return tag.withAttributes(attributes);
                }
            }
            String escaped = value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;");
            Xml.Attribute added = Xml.Tag.build("<holder " + name + "=\"" + escaped + "\"/>")
                    .getAttributes().get(0).withPrefix(" ");
            attributes.add(added);
            return tag.withAttributes(attributes);
        }
    }

    /** Stops the migration before the ICEfaces dependency is removed if a view uses an unmapped component. */
    private static final class FailOnUnmappedIcefacesTags extends Recipe {
        private final Set<String> mappedNames;

        private FailOnUnmappedIcefacesTags(Set<String> mappedNames) {
            this.mappedNames = Set.copyOf(mappedNames);
        }

        @Override
        public String getDisplayName() {
            return "Require mappings for ICEfaces tags before removing ICEfaces";
        }

        @Override
        public String getDescription() {
            return "Fails fast when an XHTML view uses a component that needs a structural, model, or listener migration, and reports a component-specific hint.";
        }

        @Override
        public TreeVisitor<?, ExecutionContext> getVisitor() {
            return new XmlIsoVisitor<>() {
                @Override
                public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext ctx) {
                    String tagName = tag.getName();
                    if (tagName.startsWith(ICEFACES_PREFIX + ":")) {
                        String localName = tagName.substring(ICEFACES_PREFIX.length() + 1);
                        if (!mappedNames.contains(localName)) {
                            String hint = MANUAL_MIGRATIONS.getOrDefault(localName,
                                    "dodaj jawne mapowanie do recepty przed migracją");
                            throw new IllegalStateException("Ręczna migracja <" + tagName + ">: " + hint
                                    + " (plik " + getCursor().firstEnclosing(Xml.Document.class).getSourcePath() + ")");
                        }
                    }
                    return super.visitTag(tag, ctx);
                }
            };
        }
    }
}

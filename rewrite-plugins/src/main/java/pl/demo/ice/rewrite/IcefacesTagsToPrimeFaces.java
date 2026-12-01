package pl.demo.ice.rewrite;

import org.openrewrite.Recipe;
import org.openrewrite.ExecutionContext;
import org.openrewrite.TreeVisitor;
import org.openrewrite.xml.ChangeTagAttribute;
import org.openrewrite.xml.ChangeTagAttributeKey;
import org.openrewrite.xml.ChangeTagName;
import org.openrewrite.xml.AddTagAttribute;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.tree.Xml;
import org.openrewrite.Option;

import pl.demo.ice.rewrite.components.MigrateIcefacesDataPaginator;
import pl.demo.ice.rewrite.components.MigrateIcefacesRowSelector;
import pl.demo.ice.rewrite.components.MigrateIcefacesTableSorting;
import pl.demo.ice.rewrite.components.MigrateAjaxConnectionStatus;
import pl.demo.ice.rewrite.components.MigrateConfirmation;
import pl.demo.ice.rewrite.components.MigrateFacesResourceUrlsToLibrary;
import pl.demo.ice.rewrite.components.MigrateLinkedComponents;
import pl.demo.ice.rewrite.components.MigrateMenuItems;
import pl.demo.ice.rewrite.components.MigrateMenuItemsModel;
import pl.demo.ice.rewrite.components.MigrateOutputResource;
import pl.demo.ice.rewrite.components.MigratePanelBorder;
import pl.demo.ice.rewrite.components.MigratePanelDivider;
import pl.demo.ice.rewrite.components.MigratePanelLayouts;
import pl.demo.ice.rewrite.components.MigratePanelPopup;
import pl.demo.ice.rewrite.components.MigratePanelStack;
import pl.demo.ice.rewrite.components.MigrateTabChangeListener;
import pl.demo.ice.rewrite.components.MigrateTabChangeMethod;
import pl.demo.ice.rewrite.components.PartialSubmitSupport;
import pl.demo.ice.rewrite.components.PreparePanelCollapsible;
import pl.demo.ice.rewrite.components.PreparePanelSeries;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Migrates ICEfaces tags and their partial-submit behavior to PrimeFaces. */
public final class IcefacesTagsToPrimeFaces extends Recipe {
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

    @Option(displayName = "Tab change listener adapters",
            description = "Maps ICEfaces listener class names to PrimeFaces listener method expressions.", required = false)
    public Map<String, String> tabChangeListenerAdapters = Map.of();

    @Option(displayName = "Output resource download metadata",
            description = "Declares the literal fileName and mimeType provided by each migrated StreamedContent EL resource.",
            required = false)
    public Map<String, List<String>> outputResourceMetadata = Map.of();

    @Option(displayName = "Menu model expressions",
            description = "Maps ICEfaces menuItems list expressions to PrimeFaces MenuModel expressions.", required = false)
    public Map<String, String> menuItemsModels = Map.of();

    @Option(displayName = "Migrate connection status as AJAX request status",
            description = "Opt in only for request indicators. PrimeFaces does not monitor the ICEfaces persistent connection.",
            required = false)
    public Boolean migrateAjaxConnectionStatus = false;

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
            Map.entry("outputConnectionStatus", "dla wskaźnika żądań włącz migrateAjaxConnectionStatus; stałe połączenie wymaga osobnego rozwiązania"),
            Map.entry("outputDeclaration", "przenieś deklarację DOCTYPE poza drzewo komponentów XHTML"),
            Map.entry("portlet", "zastąp kontenerem p:panel lub własnym układem portletu"),
            Map.entry("setEventPhase", "przenieś obsługę do p:ajax i dobierz właściwy cykl przetwarzania JSF"));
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
            Map.entry("panelTooltip", "p:tooltip"),
            Map.entry("panelSeries", "ui:repeat"),
            Map.entry("panelCollapsible", "p:panel"),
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
        unmappedTags.remove("tabChangeListener");
        unmappedTags.remove("outputResource");
        unmappedTags.remove("menuItems");
        unmappedTags.remove("panelBorder");
        unmappedTags.remove("panelLayout");
        unmappedTags.remove("panelPositioned");
        unmappedTags.remove("panelStack");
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
        deferrableTags.add("panelTooltip");
        deferrableTags.add("panelSeries");
        deferrableTags.add("tabChangeListener");
        deferrableTags.add("outputResource");
        deferrableTags.add("menuItems");
        deferrableTags.add("panelCollapsible");
        deferrableTags.add("panelDivider");
        deferrableTags.add("panelBorder");
        deferrableTags.add("panelLayout");
        deferrableTags.add("panelStack");
        deferrableTags.add("panelPositioned");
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
        if (Boolean.TRUE.equals(migrateAjaxConnectionStatus) && !tagsMigratedLater.contains("outputConnectionStatus")) {
            recipes.add(new MigrateAjaxConnectionStatus());
        }
        if (!tagsMigratedLater.contains("panelBorder")) recipes.add(new MigratePanelBorder());
        if (!tagsMigratedLater.contains("panelStack")) recipes.add(new MigratePanelStack());
        boolean layout = !tagsMigratedLater.contains("panelLayout");
        boolean positioned = !tagsMigratedLater.contains("panelPositioned");
        if (layout || positioned) recipes.add(new MigratePanelLayouts(layout, positioned));
        if (tagsMigratedLater.contains("panelTooltip")) mappings.remove("panelTooltip");
        recipes.add(new MigrateLinkedComponents("menuPopup", !tagsMigratedLater.contains("menuPopup")));
        if (!tagsMigratedLater.contains("panelTooltip")) recipes.add(new MigrateLinkedComponents("panelTooltip", true));
        if (!tagsMigratedLater.contains("panelConfirmation")) recipes.add(new MigrateConfirmation());
        if (tagsMigratedLater.contains("panelSeries")) mappings.remove("panelSeries");
        else recipes.add(new PreparePanelSeries());
        if (tagsMigratedLater.contains("panelCollapsible")) mappings.remove("panelCollapsible");
        else recipes.add(new PreparePanelCollapsible());
        if (!tagsMigratedLater.contains("tabChangeListener")) {
            recipes.add(new MigrateTabChangeMethod());
            recipes.add(new MigrateTabChangeListener(tabChangeListenerAdapters));
        }
        if (!tagsMigratedLater.contains("outputResource")) recipes.add(new MigrateOutputResource(outputResourceMetadata));
        if (!tagsMigratedLater.contains("menuItems")) {
            Map<String, String> models = menuItemsModels == null ? Map.of() : menuItemsModels;
            recipes.add(new MigrateMenuItemsModel(models.keySet()));
            recipes.add(new MigrateMenuItems(models));
        }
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

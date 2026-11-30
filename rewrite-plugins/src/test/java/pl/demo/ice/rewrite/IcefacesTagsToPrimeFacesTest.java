package pl.demo.ice.rewrite;

import org.junit.jupiter.api.Test;
import org.openrewrite.Recipe;
import org.openrewrite.test.RecipeSpec;
import org.openrewrite.test.RewriteTest;
import org.openrewrite.xml.ChangeTagAttribute;
import org.openrewrite.xml.ChangeTagAttributeKey;
import org.openrewrite.xml.ChangeTagName;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openrewrite.xml.Assertions.xml;

class IcefacesTagsToPrimeFacesTest implements RewriteTest {
    @Override
    public void defaults(RecipeSpec spec) {
        spec.recipe(new IcefacesTagsToPrimeFaces(false));
    }

    @Test
    void buildsMappingsFromBothTagLibrariesAndUsesExplicitAliases() {
        assertEquals(79, IcefacesTagsToPrimeFaces.getIcefacesTagNames().size());
        assertEquals(176, IcefacesTagsToPrimeFaces.getPrimefacesTagNames().size());

        IcefacesTagsToPrimeFaces recipe = new IcefacesTagsToPrimeFaces();
        recipe.partialSubmitListenerPackage = "example.migration.faces";
        recipe.partialSubmitListenerPath = "src/main/java/example/migration/faces/PartialSubmitPhaseListener.java";
        recipe.partialSubmitScriptPath = "src/main/webapp/resources/js/primefaces-partial-submit.js";
        recipe.partialSubmitElVersion = "6.0.0";
        List<Recipe> recipeSteps = recipe.getRecipeList();
        List<ChangeTagName> mappings = recipeSteps.stream()
                .filter(ChangeTagName.class::isInstance)
                .map(ChangeTagName.class::cast)
                .toList();

        assertEquals(57, mappings.size());
        assertEquals(75, recipeSteps.size());
        assertTrue(recipeSteps.stream().anyMatch(MigrateIcefacesTableSorting.class::isInstance));
        assertTrue(recipeSteps.stream().anyMatch(MigrateIcefacesDataPaginator.class::isInstance));
        assertTrue(recipeSteps.stream().anyMatch(MigrateIcefacesRowSelector.class::isInstance));
        assertFalse(IcefacesTagsToPrimeFaces.getManualMigrations().containsKey("rowSelector"));
        assertTrue(recipeSteps.stream().anyMatch(ChangeTagAttributeKey.class::isInstance));
        assertEquals(3, recipeSteps.stream().filter(ChangeTagAttribute.class::isInstance).count());
        ChangeTagAttribute primefacesNamespace = recipeSteps.stream()
                .filter(ChangeTagAttribute.class::isInstance)
                .map(ChangeTagAttribute.class::cast)
                .filter(change -> change.getOldValue() == null)
                .findFirst().orElseThrow();
        assertEquals(null, primefacesNamespace.getOldValue());
        assertEquals("http://primefaces.org/ui", primefacesNamespace.getNewValue());
        assertMapping(mappings, "//ice:commandLink", "p:commandLink");
        assertMapping(mappings, "//ice:commandSortHeader", "h:panelGroup");
        assertMapping(mappings, "//ice:form", "h:form");
        assertMapping(mappings, "//ice:inputSecret", "p:password");
        assertMapping(mappings, "//ice:outputText", "h:outputText");
        assertMapping(mappings, "//ice:outputStyle", "h:outputStylesheet");
        assertMapping(mappings, "//ice:outputMedia", "p:media");
        assertMapping(mappings, "//ice:menuPopup", "p:contextMenu");
        assertMapping(mappings, "//ice:panelPopup", "p:dialog");
        assertMapping(mappings, "//ice:panelConfirmation", "p:confirmDialog");
        assertMapping(mappings, "//ice:menuItemSeparator", "p:divider");
        assertTrue(mappings.stream().anyMatch(mapping -> "//ice:tree".equals(mapping.getElementName())));

        var migrated = mappings.stream()
                .map(mapping -> mapping.getElementName().substring("//ice:".length()))
                .collect(java.util.stream.Collectors.toSet());
        var manual = IcefacesTagsToPrimeFaces.getManualMigrations().keySet();
        assertEquals(20, manual.size());
        assertTrue(java.util.Collections.disjoint(migrated, manual));
        var classified = new java.util.HashSet<>(migrated);
        classified.addAll(manual);
        classified.add("dataPaginator");
        classified.add("rowSelector");
        assertEquals(IcefacesTagsToPrimeFaces.getIcefacesTagNames(), classified);
    }

    @Test
    void movesPaginatorSettingsToItsReferencedTableAndRemovesIcePaginator() {
        rewriteRun(spec -> spec.recipe(new IcefacesTagsToPrimeFaces(false)), xml(
                """
                <ui:composition xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:ui="jakarta.faces.facelets" xmlns:f="jakarta.faces.core">
                  <ice:dataTable id="users" value="#{bean.users}" var="user" rows="2" first="#{bean.first}" styleClass="table-style">
                    <ice:column/>
                  </ice:dataTable>
                  <ice:dataPaginator id="usersPager" for="users" paginator="true" paginatorMaxPages="5"
                                     renderFacetsIfSinglePage="true" styleClass="pager-style">
                    <f:facet name="first"><ice:outputText value="Pierwsza"/></f:facet>
                    <f:facet name="previous"><ice:outputText value="Poprzednia"/></f:facet>
                    <f:facet name="next"><ice:outputText value="Następna"/></f:facet>
                    <f:facet name="last"><ice:outputText value="Ostatnia"/></f:facet>
                  </ice:dataPaginator>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:f="jakarta.faces.core">
                  <p:dataTable id="users" value="#{bean.users}" var="user" rows="2" styleClass="table-style" paginator="true" pageLinks="5" paginatorAlwaysVisible="true" paginatorPosition="bottom">
                    <p:column/>
                  </p:dataTable>
                </ui:composition>
                """
        ));
    }

    @Test
    void reportsMissingPaginatorTargetAndUnsupportedBehavior() {
        var parser = org.openrewrite.xml.XmlParser.builder().build();
        var recipe = new MigrateIcefacesDataPaginator();
        var missingTable = parser.parse("<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\"><ice:dataPaginator for=\"missing\"/></root>")
                .findFirst().orElseThrow();
        var missingError = org.junit.jupiter.api.Assertions.assertThrows(org.openrewrite.internal.RecipeRunException.class,
                () -> recipe.getVisitor().visit(missingTable, new org.openrewrite.InMemoryExecutionContext()));
        assertTrue(missingError.getCause().getMessage().contains("dokładnie jedną ice:dataTable"));

        var unsupported = parser.parse("<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\"><ice:dataTable id=\"users\"/><ice:dataPaginator for=\"users\" actionListener=\"#{bean.pageChanged}\"/></root>")
                .findFirst().orElseThrow();
        var unsupportedError = org.junit.jupiter.api.Assertions.assertThrows(org.openrewrite.internal.RecipeRunException.class,
                () -> recipe.getVisitor().visit(unsupported, new org.openrewrite.InMemoryExecutionContext()));
        assertTrue(unsupportedError.getCause().getMessage().contains("actionListener"));
    }

    @Test
    void normalizesPrimefacesNamespaceAfterJakartaMigration() {
        rewriteRun(xml(
                """
                <ui:composition xmlns:p="primefaces" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <p:commandLink/>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <p:commandLink ajax="true"/>
                </ui:composition>
                """
        ));
    }

    @Test
    void migratesIceTagsAcrossFilesWhoseNamespaceWasAlreadyChangedByJakarta() {
        rewriteRun(xml(
                """
                <ui:composition xmlns:ice="primefaces" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <ice:outputText value="Raport"/>
                  <ice:dataTable value="#{users}" var="user">
                    <ice:column><ice:outputText value="#{user.login}"/></ice:column>
                  </ice:dataTable>
                  <ice:commandLink action="finish" value="Wróć"/>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <h:outputText value="Raport"/>
                  <p:dataTable value="#{users}" var="user">
                    <p:column><h:outputText value="#{user.login}"/></p:column>
                  </p:dataTable>
                  <p:commandLink action="finish" value="Wróć" ajax="true"/>
                </ui:composition>
                """
        ));
    }

    @Test
    void migratesTagsDeclaredWithTheRealIcefacesNamespace() {
        rewriteRun(xml(
                """
                <ui:composition xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <ice:commandLink id="loginAction" actionListener="#{userBean.loginAction}"/>
                  <ice:outputText value="Login"/>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <p:commandLink id="loginAction" actionListener="#{userBean.loginAction}" ajax="true"/>
                  <h:outputText value="Login"/>
                </ui:composition>
                """
        ));
    }

    @Test
    void mapsSelectionMenuAndPreservesPartialSubmitForMigration() {
        rewriteRun(xml(
                """
                <ui:composition xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:ui="jakarta.faces.facelets" xmlns:f="jakarta.faces.core" xmlns:h="jakarta.faces.html">
                  <ice:selectOneMenu id="role" value="#{bean.role}" partialSubmit="true">
                    <f:selectItems value="#{bean.roles}" />
                  </ice:selectOneMenu>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:f="jakarta.faces.core" xmlns:h="jakarta.faces.html">
                  <p:selectOneMenu id="role" value="#{bean.role}" partialSubmit="true">
                    <f:selectItems value="#{bean.roles}" />
                  </p:selectOneMenu>
                </ui:composition>
                """
        ));
    }

    @Test
    void mapsTextInputAndPreservesPartialSubmitForMigration() {
        rewriteRun(xml(
                """
                <ui:composition xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <ice:inputText id="query" value="#{bean.query}" partialSubmit="true" />
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <p:inputText id="query" value="#{bean.query}" partialSubmit="true" />
                </ui:composition>
                """
        ));
    }

    @Test
    void migratesActionMenuItemsAsAjaxPrimeFacesMenuItems() {
        rewriteRun(xml(
                """
                <ui:composition xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <ice:menuBar>
                    <ice:menuItem value="Użytkownicy" action="#{userBean.returnUsers}"/>
                  </ice:menuBar>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <p:menubar>
                    <p:menuitem value="Użytkownicy" action="#{userBean.returnUsers}" ajax="true"/>
                  </p:menubar>
                </ui:composition>
                """
        ));
    }

    @Test
    void preservesPanelTabLabelsAsPrimeFacesTabTitles() {
        rewriteRun(xml(
                """
                <ui:composition xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <ice:panelTabSet>
                    <ice:panelTab label="Użytkownicy">Lista</ice:panelTab>
                    <ice:panelTab label="Profil">Dane</ice:panelTab>
                  </ice:panelTabSet>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <p:tabView>
                    <p:tab title="Użytkownicy">Lista</p:tab>
                    <p:tab title="Profil">Dane</p:tab>
                  </p:tabView>
                </ui:composition>
                """
        ));
    }

    @Test
    void convertsNestedRelativeFacesResourcesToLibraryReferences() {
        rewriteRun(xml(
                """
                <ui:composition xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <ice:outputStyle href="../resources/css/ice.css"/>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:p="http://primefaces.org/ui" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <h:outputStylesheet name="ice.css" library="css"/>
                </ui:composition>
                """
        ));
    }

    @Test
    void allowsASeparateRecipeToHandleAClassifiedStructuralMigration() {
        rewriteRun(spec -> spec.recipe(new IcefacesTagsToPrimeFaces(Set.of("outputResource"), false)), xml(
                """
                <ui:composition xmlns:ice="primefaces" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html">
                  <ice:outputResource id="downloadReport"/>
                  <ice:dataTable value="#{users}" var="user">
                    <ice:column><ice:outputText value="#{user.login}"/></ice:column>
                  </ice:dataTable>
                </ui:composition>
                """,
                """
                <ui:composition xmlns:ice="primefaces" xmlns:ui="jakarta.faces.facelets" xmlns:h="jakarta.faces.html" xmlns:p="http://primefaces.org/ui">
                  <ice:outputResource id="downloadReport"/>
                  <p:dataTable value="#{users}" var="user">
                    <p:column><h:outputText value="#{user.login}"/></p:column>
                  </p:dataTable>
                </ui:composition>
                """
        ));
    }

    @Test
    void migratesPopupFacetsWithoutProjectSpecificValues() {
        rewriteRun(xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:f=\"jakarta.faces.core\" xmlns:h=\"jakarta.faces.html\"><ice:panelPopup id=\"different\" autoCentre=\"true\"><f:facet name=\"header\"><ice:outputText value=\"Another title\"/></f:facet><f:facet name=\"body\"><ice:outputText value=\"Custom body\"/></f:facet></ice:panelPopup></root>",
                "<root xmlns:p=\"http://primefaces.org/ui\" xmlns:f=\"jakarta.faces.core\" xmlns:h=\"jakarta.faces.html\"><p:dialog id=\"different\"><f:facet name=\"header\"><h:outputText value=\"Another title\"/></f:facet><h:outputText value=\"Custom body\"/></p:dialog></root>"));
    }

    @Test
    void preservesComplexHeaderAndMixedPopupContent() {
        rewriteRun(xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:f=\"jakarta.faces.core\"><ice:panelPopup id=\"complex\"><ice:outputText value=\"Before\"/><f:facet name=\"body\"><ice:outputText value=\"Body\"/></f:facet><f:facet name=\"header\"><ice:outputText value=\"First\"/><ice:outputText value=\"Second\"/></f:facet><ice:outputText value=\"After\"/></ice:panelPopup></root>",
                "<root xmlns:p=\"http://primefaces.org/ui\" xmlns:f=\"jakarta.faces.core\"><p:dialog id=\"complex\"><h:outputText value=\"Before\"/><h:outputText value=\"Body\"/><f:facet name=\"header\"><h:outputText value=\"First\"/><h:outputText value=\"Second\"/></f:facet><h:outputText value=\"After\"/></p:dialog></root>"));
    }

    @Test
    void permitsProjectRecipeToHandlePopup() {
        rewriteRun(spec -> spec.recipe(new IcefacesTagsToPrimeFaces(Set.of("panelPopup"), false)), xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\"><ice:panelPopup id=\"custom\" autoPosition=\"35,200\"/></root>",
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:p=\"http://primefaces.org/ui\"><ice:panelPopup id=\"custom\" autoPosition=\"35,200\"/></root>"));
    }

    @Test
    void reportsPopupAttributesRequiringProjectMigration() {
        var input = org.openrewrite.xml.XmlParser.builder().build().parse(
                "<ice:panelPopup xmlns:ice=\"http://www.icesoft.com/icefaces/component\" autoPosition=\"35,200\"/>")
                .findFirst().orElseThrow();
        var visitor = new IcefacesTagsToPrimeFaces(false).getRecipeList().getFirst().getVisitor();
        var error = org.junit.jupiter.api.Assertions.assertThrows(org.openrewrite.internal.RecipeRunException.class,
                () -> visitor.visit(input, new org.openrewrite.InMemoryExecutionContext()));
        assertTrue(error.getCause().getMessage().contains("autoPosition"));
        assertTrue(error.getCause().getMessage().contains("tagsMigratedLater"));
    }

    @Test
    void migratesDividerWithoutReplacingPaneContent() {
        rewriteRun(xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:f=\"jakarta.faces.core\" xmlns:h=\"jakarta.faces.html\"><ice:panelDivider id=\"custom\" orientation=\"vertical\" dividerPosition=\"35\"><f:facet name=\"first\"><ice:outputText value=\"First custom\"/></f:facet><f:facet name=\"second\"><ice:outputText value=\"Second custom\"/></f:facet></ice:panelDivider></root>",
                "<root xmlns:p=\"http://primefaces.org/ui\" xmlns:f=\"jakarta.faces.core\" xmlns:h=\"jakarta.faces.html\"><p:splitter id=\"custom\" layout=\"horizontal\"><p:splitterPanel size=\"35\"><h:outputText value=\"First custom\"/></p:splitterPanel><p:splitterPanel size=\"65\"><h:outputText value=\"Second custom\"/></p:splitterPanel></p:splitter></root>"));
    }

    @Test
    void usesLegacyDefaultDividerOrientation() {
        rewriteRun(xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:f=\"jakarta.faces.core\"><ice:panelDivider><f:facet name=\"first\"><ice:outputText value=\"A\"/></f:facet><f:facet name=\"second\"><ice:outputText value=\"B\"/></f:facet></ice:panelDivider></root>",
                "<root xmlns:p=\"http://primefaces.org/ui\" xmlns:f=\"jakarta.faces.core\"><p:splitter layout=\"horizontal\"><p:splitterPanel><h:outputText value=\"A\"/></p:splitterPanel><p:splitterPanel><h:outputText value=\"B\"/></p:splitterPanel></p:splitter></root>"));
    }

    @Test
    void migratesMenuOverlayReferences() {
        rewriteRun(xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:h=\"jakarta.faces.html\"><ice:panelGroup menuPopup=\"menuA\"/><ice:menuPopup id=\"menuA\"/></root>",
                "<root xmlns:p=\"http://primefaces.org/ui\" xmlns:h=\"jakarta.faces.html\"><h:panelGroup id=\"menuATarget\"/><p:contextMenu id=\"menuA\" for=\"menuATarget\"/></root>"));
    }

    @Test
    void requiresProjectRecipeForTooltipStructure() {
        var input = org.openrewrite.xml.XmlParser.builder().build().parse(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\"><ice:panelTooltip id=\"tip\"/></root>")
                .findFirst().orElseThrow();
        var failRecipe = new IcefacesTagsToPrimeFaces(false).getRecipeList().stream()
                .filter(recipe -> recipe.getDisplayName().startsWith("Require mappings"))
                .findFirst().orElseThrow();
        var error = org.junit.jupiter.api.Assertions.assertThrows(org.openrewrite.internal.RecipeRunException.class,
                () -> failRecipe.getVisitor().visit(input, new org.openrewrite.InMemoryExecutionContext()));
        assertTrue(error.getCause().getMessage().contains("panelTooltip"));
        assertTrue(error.getCause().getMessage().contains("facetów header/body"));
    }

    @Test
    void defersTooltipTagAndFacetsToProjectRecipe() {
        rewriteRun(spec -> spec.recipe(new IcefacesTagsToPrimeFaces(Set.of("panelTooltip"), false)), xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:f=\"jakarta.faces.core\"><ice:panelTooltip id=\"tip\"><f:facet name=\"header\"><ice:outputText value=\"Header\"/></f:facet></ice:panelTooltip></root>",
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:f=\"jakarta.faces.core\" xmlns:p=\"http://primefaces.org/ui\"><ice:panelTooltip id=\"tip\"><f:facet name=\"header\"><h:outputText value=\"Header\"/></f:facet></ice:panelTooltip></root>"));
    }

    @Test
    void migratesConfirmationUsingItsOwnLabelsAndAction() {
        rewriteRun(xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\"><ice:commandLink id=\"approve\" value=\"Go\" action=\"#{flow.go}\" panelConfirmation=\"confirmX\"/><ice:panelConfirmation id=\"confirmX\" title=\"Careful\" message=\"Proceed?\" acceptLabel=\"Proceed\" cancelLabel=\"Stop\"/></root>",
                "<root xmlns:p=\"http://primefaces.org/ui\"><p:commandLink id=\"approve\" value=\"Go\" action=\"#{flow.go}\" ajax=\"true\">\n    <p:confirm header=\"Careful\" message=\"Proceed?\"/>\n  </p:commandLink><p:confirmDialog id=\"confirmX\" global=\"true\" header=\"Careful\">\n    <p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-yes\" value=\"Proceed\"/>\n    <p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-no\" value=\"Stop\"/>\n  </p:confirmDialog></root>"));
    }

    @Test
    void permitsProjectRecipeToHandleMultipleConfirmations() {
        rewriteRun(spec -> spec.recipe(new IcefacesTagsToPrimeFaces(Set.of("panelConfirmation"), false)), xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\"><ice:commandLink id=\"first\" panelConfirmation=\"a\"/><ice:panelConfirmation id=\"a\"/><ice:commandButton id=\"second\" panelConfirmation=\"b\"/><ice:panelConfirmation id=\"b\"/></root>",
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\" xmlns:p=\"http://primefaces.org/ui\"><p:commandLink id=\"first\" panelConfirmation=\"a\" ajax=\"true\"/><ice:panelConfirmation id=\"a\"/><p:commandButton id=\"second\" panelConfirmation=\"b\"/><ice:panelConfirmation id=\"b\"/></root>"));
    }

    @Test
    void migratesSeveralConfirmationsWithDistinctMessagesAndLabels() {
        rewriteRun(xml(
                "<root xmlns:ice=\"http://www.icesoft.com/icefaces/component\"><ice:commandLink id=\"first\" action=\"#{flow.one}\" panelConfirmation=\"a\"/><ice:panelConfirmation id=\"a\" title=\"One\" message=\"First?\" acceptLabel=\"Yes one\" cancelLabel=\"No one\"/><ice:commandButton id=\"second\" action=\"#{flow.two}\" panelConfirmation=\"b\"/><ice:panelConfirmation id=\"b\" title=\"Two\" message=\"Second?\" acceptLabel=\"Yes two\" cancelLabel=\"No two\"/></root>",
                "<root xmlns:p=\"http://primefaces.org/ui\"><p:commandLink id=\"first\" action=\"#{flow.one}\" ajax=\"true\">\n    <p:confirm header=\"One\" message=\"First?\" yesButtonLabel=\"Yes one\" noButtonLabel=\"No one\"/>\n  </p:commandLink><p:confirmDialog id=\"a\" global=\"true\" header=\"One\">\n    <p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-yes\" value=\"Yes one\"/>\n    <p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-no\" value=\"No one\"/>\n  </p:confirmDialog><p:commandButton id=\"second\" action=\"#{flow.two}\">\n    <p:confirm header=\"Two\" message=\"Second?\" yesButtonLabel=\"Yes two\" noButtonLabel=\"No two\"/>\n  </p:commandButton><p:confirmDialog id=\"b\" header=\"Two\">\n    <p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-yes\" value=\"Yes two\"/>\n    <p:commandButton type=\"button\" styleClass=\"ui-confirmdialog-no\" value=\"No two\"/>\n  </p:confirmDialog></root>"));
    }

    private static void assertMapping(List<ChangeTagName> mappings, String oldName, String newName) {
        assertTrue(mappings.stream().anyMatch(mapping -> oldName.equals(mapping.getElementName())
                && newName.equals(mapping.getNewName())), oldName + " -> " + newName);
    }
}

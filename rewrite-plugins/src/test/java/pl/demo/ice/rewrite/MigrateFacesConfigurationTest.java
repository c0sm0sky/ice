package pl.demo.ice.rewrite;

import org.junit.jupiter.api.Test;
import pl.demo.ice.rewrite.components.PartialSubmitSupport;
import org.openrewrite.test.RewriteTest;

import static org.openrewrite.xml.Assertions.xml;

class MigrateFacesConfigurationTest implements RewriteTest {
    public static class ListenerVisitorRecipe extends org.openrewrite.Recipe {
        @Override public String getDisplayName() { return "Register partial submit listener"; }
        @Override public String getDescription() { return "Registers the ICEfaces partial submit listener."; }
        @Override public org.openrewrite.TreeVisitor<?, org.openrewrite.ExecutionContext> getVisitor() {
 return new PartialSubmitSupport(true, "pl.demo.ice.rewrite",
 "src/main/java/pl/demo/ice/rewrite/PartialSubmitPhaseListener.java",
 "src/main/webapp/resources/js/primefaces-partial-submit.js", "6.0.0").getVisitor();
        }
    }

    @Test
    void marksOnlyMigratedIcefacesCommands() {
        rewriteRun(spec -> spec.recipe(new ListenerVisitorRecipe()), xml(
                """
                <root xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:p="http://primefaces.org/ui">
                  <ice:commandLink id="legacy"/>
                  <ice:commandButton id="partial" partialSubmit="true"/>
                  <ice:menuItem id="menu"/>
                  <p:commandLink id="existing" process="@this"/>
                </root>
                """,
                """
                <root xmlns:ice="http://www.icesoft.com/icefaces/component" xmlns:p="http://primefaces.org/ui">
                  <ice:commandLink id="legacy" process="@form" update="@form"/>
                  <ice:commandButton id="partial" process="@form" update="@form" icePartialSubmit="true"/>
                  <ice:menuItem id="menu" process="@form" update="@form"/>
                  <p:commandLink id="existing" process="@this"/>
                </root>
                """));
    }

    @Test
    void preservesCustomEntriesAndRegistersPartialSubmitListener() {
        rewriteRun(spec -> spec.recipe(new ListenerVisitorRecipe()).cycles(2)
                .expectedCyclesThatMakeChanges(2), xml(
                """
                <faces-config>
                  <application>
                    <view-handler>com.icesoft.faces.facelets.D2DFaceletViewHandler</view-handler>
                    <converter>
                      <converter-id>customConverter</converter-id>
                      <converter-class>example.CustomConverter</converter-class>
                    </converter>
                  </application>
                  <lifecycle>
                    <phase-listener>pl.demo.ice.web.SessionFlowPhaseListener</phase-listener>
                    <phase-listener>example.CustomPhaseListener</phase-listener>
                  </lifecycle>
                </faces-config>
                """,
                """
                <faces-config>
                  <application>
                    <view-handler>com.icesoft.faces.facelets.D2DFaceletViewHandler</view-handler>
                    <converter>
                      <converter-id>customConverter</converter-id>
                      <converter-class>example.CustomConverter</converter-class>
                    </converter>
                  </application>
                  <lifecycle>
                    <phase-listener>pl.demo.ice.web.SessionFlowPhaseListener</phase-listener>
                    <phase-listener>example.CustomPhaseListener</phase-listener>
                    <phase-listener>pl.demo.ice.rewrite.PartialSubmitPhaseListener</phase-listener>
                  </lifecycle>
                </faces-config>
                """,
                spec -> spec.path("src/main/webapp/WEB-INF/faces-config.xml")
        ));
    }
}

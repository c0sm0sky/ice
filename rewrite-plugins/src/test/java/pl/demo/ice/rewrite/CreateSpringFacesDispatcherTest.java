package pl.demo.ice.rewrite;

import org.junit.jupiter.api.Test;
import org.openrewrite.test.RewriteTest;

import static org.openrewrite.xml.Assertions.xml;

class CreateSpringFacesDispatcherTest implements RewriteTest {
    private static final String PATH = "src/main/webapp/WEB-INF/dispatcher-servlet.xml";
    private static String expected(String bean, String property) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans xmlns="http://www.springframework.org/schema/beans"
                       xmlns:faces="http://www.springframework.org/schema/faces"
                       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                       xsi:schemaLocation="http://www.springframework.org/schema/beans https://www.springframework.org/schema/beans/spring-beans.xsd http://www.springframework.org/schema/faces https://www.springframework.org/schema/faces/spring-faces.xsd">
                  <faces:resources order="-1"/>
                  %s
                  <bean class="org.springframework.webflow.mvc.servlet.FlowHandlerMapping">
                    <property name="flowRegistry" ref="flowRegistry"/>
                    %s
                    <property name="order" value="0"/>
                  </bean>
                  <bean class="org.springframework.faces.webflow.JsfFlowHandlerAdapter">
                    <property name="flowExecutor" ref="flowExecutor"/>
                    %s
                  </bean>
                </beans>
                """.formatted(bean, property, property);
    }

    @Test void createsDefaultDispatcherWithoutHandler() {
        rewriteRun(spec -> spec.recipe(new CreateSpringFacesDispatcher()), xml(null, expected("", ""), spec -> spec.path(PATH)));
    }

    @Test void createsDispatcherWithConfiguredHandler() {
        CreateSpringFacesDispatcher recipe = new CreateSpringFacesDispatcher();
        recipe.flowUrlHandlerClass = "example.CustomHandler";
        recipe.flowUrlHandlerId = "customHandler";
        rewriteRun(spec -> spec.recipe(recipe), xml(null, expected(
                "<bean id=\"customHandler\" class=\"example.CustomHandler\"/>",
                "<property name=\"flowUrlHandler\" ref=\"customHandler\"/>"), spec -> spec.path(PATH)));
    }

    @Test void preservesExistingDispatcher() {
        rewriteRun(spec -> spec.recipe(new CreateSpringFacesDispatcher()), xml(
                "<beans><bean id=\"custom\" class=\"example.Custom\"/></beans>", spec -> spec.path(PATH)));
    }
}

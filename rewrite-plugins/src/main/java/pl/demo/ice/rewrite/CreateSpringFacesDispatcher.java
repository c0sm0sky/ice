package pl.demo.ice.rewrite;

import org.openrewrite.Recipe;
import org.openrewrite.Option;
import org.openrewrite.xml.CreateXmlFile;
import java.util.List;

/** Creates the standard Spring Faces MVC dispatcher configuration when absent. */
public final class CreateSpringFacesDispatcher extends Recipe {
    @Option(displayName = "Flow URL handler class", description = "Optional application-specific FlowUrlHandler class.", required = false)
    public String flowUrlHandlerClass;
    @Option(displayName = "Flow URL handler bean id", description = "Bean id used for the optional FlowUrlHandler.", required = false)
    public String flowUrlHandlerId;
    @Override public String getDisplayName() { return "Create Spring Faces dispatcher configuration"; }
    @Override public String getDescription() { return "Creates the Spring MVC Web Flow and Faces handler configuration if missing."; }
    @Override public List<Recipe> getRecipeList() {
        String id = flowUrlHandlerId == null ? "flowUrlHandler" : flowUrlHandlerId;
        String bean = flowUrlHandlerClass == null ? "" : "<bean id=\"" + id + "\" class=\"" + flowUrlHandlerClass + "\"/>";
        String property = flowUrlHandlerClass == null ? "" : "<property name=\"flowUrlHandler\" ref=\"" + id + "\"/>";
        return List.of(new CreateXmlFile("src/main/webapp/WEB-INF/dispatcher-servlet.xml", """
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
                """.formatted(bean, property, property), false));
    }
}

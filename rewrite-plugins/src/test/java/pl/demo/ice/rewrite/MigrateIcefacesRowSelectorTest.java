package pl.demo.ice.rewrite;

import org.junit.jupiter.api.Test;
import org.openrewrite.test.RewriteTest;
import org.openrewrite.test.TypeValidation;

import pl.demo.ice.rewrite.components.MigrateIcefacesRowSelector;

import static org.openrewrite.java.Assertions.java;
import static org.openrewrite.xml.Assertions.xml;

class MigrateIcefacesRowSelectorTest implements RewriteTest {
    @Override
    public void defaults(org.openrewrite.test.RecipeSpec spec) {
        spec.recipe(new MigrateIcefacesRowSelector());
    }

    @Test
    void infersTableBeanTypeAndLoginKeyWithoutProjectConfiguration() {
        rewriteRun(spec -> spec.typeValidationOptions(TypeValidation.none()),
                xml("""
                  <p:dataTable id="users" value="#{usersBean.users}" var="user">
                    <p:column><ice:rowSelector/><p:outputText value="#{user.login}"/></p:column>
                  </p:dataTable>
                  """, """
                  <p:dataTable id="users" value="#{usersBean.users}" var="user" selectionMode="single" selection="#{usersBean.usersSelectedRow}" rowKey="#{user.login}">
                    <p:ajax event="rowUnselect" immediate="true"/>
                    <p:ajax event="rowSelect" immediate="true"/>
                    <p:column><p:outputText value="#{user.login}"/></p:column>
                  </p:dataTable>
                  """),
                java("""
                  package example;
                  import java.util.List;
                  public class UsersBean {
                      public List<User> getUsers() { return java.util.Collections.emptyList(); }
                  }
                  """, """
                  package example;
                  import java.util.List;
                  public class UsersBean {
                      public List<User> getUsers() { return java.util.Collections.emptyList(); }
                      private example.User usersSelectedRow;

                      public example.User getUsersSelectedRow() {
                          return usersSelectedRow;
                      }

                      public void setUsersSelectedRow(example.User selected) {
                          this.usersSelectedRow = selected;
                      }
                  }
                  """),
                java("""
                  package example;
                  public class User {
                      private String login;
                      public String getLogin() { return login; }
                  }
                  """));
    }

    @Test
    void resolvesSpringBeanAndPreservesExplicitImmediateFalse() {
        rewriteRun(spec -> spec.typeValidationOptions(TypeValidation.none()),
                xml("""
                  <beans><bean id="usersBean" class="example.UsersBean"/></beans>
                  """, spec -> spec.path("WEB-INF/applicationContext.xml")),
                xml("""
                  <p:dataTable id="users" value="#{usersBean.users}" var="user">
                    <p:column><ice:rowSelector immediate="false"/><p:outputText value="#{user.login}"/></p:column>
                  </p:dataTable>
                  """, """
                  <p:dataTable id="users" value="#{usersBean.users}" var="user" selectionMode="single" selection="#{usersBean.usersSelectedRow}" rowKey="#{user.login}">
                    <p:ajax event="rowUnselect" immediate="false"/>
                    <p:ajax event="rowSelect" immediate="false"/>
                    <p:column><p:outputText value="#{user.login}"/></p:column>
                  </p:dataTable>
                  """),
                java("""
                  package example;
                  import java.util.List;
                  public class UsersBean { public List<User> getUsers() { return java.util.Collections.emptyList(); } }
                  """, """
                  package example;
                  import java.util.List;
                  public class UsersBean { public List<User> getUsers() { return java.util.Collections.emptyList(); }
                      private example.User usersSelectedRow;

                      public example.User getUsersSelectedRow() {
                          return usersSelectedRow;
                      }

                      public void setUsersSelectedRow(example.User selected) {
                          this.usersSelectedRow = selected;
                      } }
                  """),
                java("""
                  package example;
                  public class User { public String getLogin() { return ""; } }
                  """));
    }

    @Test
    void updatesPanelGroupContainingSelectedRowOutput() {
        rewriteRun(spec -> spec.typeValidationOptions(TypeValidation.none()),
                xml("""
                  <h:form>
                    <p:dataTable id="users" value="#{usersBean.users}" var="user">
                      <p:column><ice:rowSelector/><p:outputText value="#{user.login}"/></p:column>
                    </p:dataTable>
                    <h:panelGroup id="selectionFeedback">
                      <h:outputText value="#{usersBean.usersSelectedRow.login}"/>
                    </h:panelGroup>
                  </h:form>
                  """, """
                  <h:form>
                    <p:dataTable id="users" value="#{usersBean.users}" var="user" selectionMode="single" selection="#{usersBean.usersSelectedRow}" rowKey="#{user.login}">
                      <p:ajax event="rowUnselect" immediate="true" update="@form"/>
                      <p:ajax event="rowSelect" immediate="true" update="@form"/>
                      <p:column><p:outputText value="#{user.login}"/></p:column>
                    </p:dataTable>
                    <h:panelGroup id="selectionFeedback">
                      <h:outputText value="#{usersBean.usersSelectedRow.login}"/>
                    </h:panelGroup>
                  </h:form>
                  """),
                java("""
                  package example;
                  import java.util.List;
                  public class UsersBean { public List<User> getUsers() { return java.util.Collections.emptyList(); } }
                  """, """
                  package example;
                  import java.util.List;
                  public class UsersBean { public List<User> getUsers() { return java.util.Collections.emptyList(); }
                      private example.User usersSelectedRow;
                    
                      public example.User getUsersSelectedRow() {
                          return usersSelectedRow;
                      }
                    
                      public void setUsersSelectedRow(example.User selected) {
                          this.usersSelectedRow = selected;
                      } }
                  """),
                java("""
                  package example;
                  public class User { public String getLogin() { return ""; } }
                  """));
    }

    @Test
    void failsWhenSelectorHasListenerOrMultipleSelection() {
        assertMigrationFailure("<ice:rowSelector selectionListener=\"#{usersBean.onSelection}\"/>", "selectionListener");
        assertMigrationFailure("<ice:rowSelector multiple=\"true\"/>", "multiple=true");
    }

    @Test
    void removesListenerThatOnlyMirrorsSelectedRowIntoBean() {
        rewriteRun(spec -> spec.typeValidationOptions(TypeValidation.none()),
                xml("""
                  <p:dataTable id="users" value="#{usersBean.users}" var="user">
                    <p:column><ice:rowSelector selectionListener="#{usersBean.selectUsers}"/><p:outputText value="#{user.login}"/></p:column>
                  </p:dataTable>
                  """, """
                  <p:dataTable id="users" value="#{usersBean.users}" var="user" selectionMode="single" selection="#{usersBean.usersSelectedRow}" rowKey="#{user.login}">
                    <p:ajax event="rowUnselect" immediate="true"/>
                    <p:ajax event="rowSelect" immediate="true"/>
                    <p:column><p:outputText value="#{user.login}"/></p:column>
                  </p:dataTable>
                  """),
                java("""
                  package example;
                  import java.util.List;
                  public class UsersBean {
                      private User usersSelectedRow;
                      public List<User> getUsers() { return java.util.Collections.emptyList(); }
                      public User getUsersSelectedRow() { return usersSelectedRow; }
                      public void setUsersSelectedRow(User selected) { usersSelectedRow = selected; }
                      public void selectUsers(Object event) {
                          try {
                              int row = ((Number) event.getClass().getMethod("getRow").invoke(event)).intValue();
                              boolean selected = Boolean.TRUE.equals(event.getClass().getMethod("isSelected").invoke(event));
                              List<User> users = getUsers();
                              usersSelectedRow = selected && row >= 0 && row < users.size() ? users.get(row) : null;
                          } catch (ReflectiveOperationException exception) {
                              throw new IllegalArgumentException(exception);
                          }
                      }
                  }
                  """),
                java("""
                  package example;
                  public class User { public String getLogin() { return ""; } }
                  """));
    }

    @Test
    void refusesToDropSelectionListenerWithAdditionalBehavior() {
        var error = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> rewriteRun(
                spec -> spec.typeValidationOptions(TypeValidation.none()),
                table("<ice:rowSelector selectionListener=\"#{usersBean.selectUsers}\"/>"),
                java("""
                  package example;
                  import java.util.List;
                  public class UsersBean {
                      private User usersSelectedRow;
                      public List<User> getUsers() { return java.util.Collections.emptyList(); }
                      public User getUsersSelectedRow() { return usersSelectedRow; }
                      public void setUsersSelectedRow(User selected) { usersSelectedRow = selected; }
                      public void selectUsers(Object event) {
                          try {
                              int row = ((Number) event.getClass().getMethod("getRow").invoke(event)).intValue();
                              boolean selected = Boolean.TRUE.equals(event.getClass().getMethod("isSelected").invoke(event));
                              List<User> users = getUsers();
                              usersSelectedRow = selected && row >= 0 && row < users.size() ? users.get(row) : null;
                              auditSelection();
                          } catch (ReflectiveOperationException exception) {
                              throw new IllegalArgumentException(exception);
                          }
                      }
                      private void auditSelection() { }
                  }
                  """),
                java("""
                  package example;
                  public class User { public String getLogin() { return ""; } }
                  """)));
        org.junit.jupiter.api.Assertions.assertTrue(allMessages(error).contains("selectionListener"), allMessages(error));
    }

    @Test
    void failsWhenModelHasNoConventionalOrAnnotatedKey() {
        var error = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> rewriteRun(
                spec -> spec.typeValidationOptions(TypeValidation.none()),
                table("<ice:rowSelector/>"),
                java("""
                  package example;
                  import java.util.List;
                  public class UsersBean { public List<User> getUsers() { return java.util.Collections.emptyList(); } }
                  """),
                java("""
                  package example;
                  public class User { public String getName() { return ""; } }
                  """)));
        org.junit.jupiter.api.Assertions.assertTrue(allMessages(error).contains("stabilnego klucza"), allMessages(error));
    }

    private void assertMigrationFailure(String selector, String diagnostic) {
        var error = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> rewriteRun(
                spec -> spec.typeValidationOptions(TypeValidation.none()),
                table(selector),
                java("""
                  package example;
                  import java.util.List;
                  public class UsersBean { public List<User> getUsers() { return java.util.Collections.emptyList(); } }
                  """),
                java("""
                  package example;
                  public class User { public String getLogin() { return ""; } }
                  """)));
        org.junit.jupiter.api.Assertions.assertTrue(allMessages(error).contains(diagnostic), allMessages(error));
    }

    private static String allMessages(Throwable error) {
        StringBuilder messages = new StringBuilder();
        for (Throwable current = error; current != null; current = current.getCause()) {
            messages.append(current).append('\n');
        }
        return messages.toString();
    }

    private org.openrewrite.test.SourceSpecs table(String selector) {
        return xml("""
          <p:dataTable id="users" value="#{usersBean.users}" var="user">
            <p:column>%s<p:outputText value="#{user.login}"/></p:column>
          </p:dataTable>
          """.formatted(selector));
    }
}

package pl.demo.ice.rewrite;

import jakarta.faces.component.UICommand;
import jakarta.faces.component.UIForm;
import jakarta.faces.component.UISelectOne;
import jakarta.faces.component.behavior.ClientBehavior;
import jakarta.faces.component.UIViewRoot;
import jakarta.faces.component.visit.VisitCallback;
import jakarta.faces.component.visit.VisitContext;
import jakarta.faces.context.ExternalContext;
import jakarta.faces.context.FacesContext;
import jakarta.faces.context.PartialViewContext;
import jakarta.faces.event.PhaseEvent;
import jakarta.faces.event.PhaseId;
import org.junit.jupiter.api.Test;
import pl.demo.ice.rewrite.components.PartialSubmitPhaseListener;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PartialSubmitPhaseListenerTest {
    @Test
    void onlyPartialSubmitExpandsAnAjaxRequest() {
        FacesContext context = mock(FacesContext.class);
        ExternalContext external = mock(ExternalContext.class);
        PartialViewContext partial = mock(PartialViewContext.class);
        UIViewRoot root = mock(UIViewRoot.class);
        UIForm form = mock(UIForm.class);
        UICommand legacy = mock(UICommand.class);
        UICommand existing = mock(UICommand.class);
        VisitContext visitContext = mock(VisitContext.class);
        PhaseEvent event = mock(PhaseEvent.class);
        Map<String, String> request = new HashMap<>();
        List<String> execute = new ArrayList<>(List.of("form:existing"));
        List<String> render = new ArrayList<>(List.of("result"));
        when(event.getPhaseId()).thenReturn(PhaseId.RESTORE_VIEW);
        when(event.getFacesContext()).thenReturn(context);
        when(context.getExternalContext()).thenReturn(external);
        when(external.getRequestParameterMap()).thenReturn(request);
        when(context.getViewRoot()).thenReturn(root);
        when(context.getPartialViewContext()).thenReturn(partial);
        when(partial.getExecuteIds()).thenReturn(execute);
        when(partial.getRenderIds()).thenReturn(render);
        when(legacy.getClientId(context)).thenReturn("form:legacy");
        when(existing.getClientId(context)).thenReturn("form:existing");
        when(form.getClientId(context)).thenReturn("form");
        when(form.getFacetsAndChildren()).thenAnswer(invocation -> java.util.Collections.emptyIterator());
        when(legacy.getParent()).thenReturn(form);
        when(existing.getParent()).thenReturn(form);
        when(legacy.getAttributes()).thenReturn(Map.of("icePartialSubmit", true));
        when(existing.getAttributes()).thenReturn(Map.of());
        when(root.visitTree(any(), any())).thenAnswer(invocation -> {
            VisitCallback callback = invocation.getArgument(1);
            callback.visit(visitContext, legacy);
            callback.visit(visitContext, existing);
            return true;
        });
        try (var factory = mockStatic(VisitContext.class)) {
            factory.when(() -> VisitContext.createVisitContext(context)).thenReturn(visitContext);
            PartialSubmitPhaseListener listener = new PartialSubmitPhaseListener();
            request.put("jakarta.faces.source", "form:existing");
            listener.afterPhase(event);
            assertEquals(List.of("form:existing"), execute);
            assertEquals(List.of("result"), render);
            request.put("jakarta.faces.source", "form:legacy");
            listener.afterPhase(event);
            assertEquals(List.of("form:existing", "form"), execute);
            assertEquals(List.of("result", "form"), render);
            execute.clear();
            render.clear();
            when(legacy.getAttributes()).thenReturn(Map.of("icePartialSubmit", true, "immediate", true));
            listener.afterPhase(event);
            assertEquals(List.of("form"), execute,
                    "ICE partialSubmit processes the enclosing form even when the source is immediate");
            assertEquals(List.of("form"), render);
        }
    }
    @Test
    void preservesExplicitAjaxBehavior() {
        FacesContext context = mock(FacesContext.class);
        ExternalContext external = mock(ExternalContext.class);
        UIViewRoot root = mock(UIViewRoot.class);
        UISelectOne source = mock(UISelectOne.class);
        VisitContext visit = mock(VisitContext.class);
        PhaseEvent event = mock(PhaseEvent.class);
        when(event.getPhaseId()).thenReturn(PhaseId.RESTORE_VIEW);
        when(event.getFacesContext()).thenReturn(context);
        when(context.getExternalContext()).thenReturn(external);
        when(external.getRequestParameterMap()).thenReturn(Map.of("jakarta.faces.source", "f:select"));
        when(context.getViewRoot()).thenReturn(root);
        when(source.getClientId(context)).thenReturn("f:select");
        when(source.getAttributes()).thenReturn(Map.of("icePartialSubmit", true));
        when(source.getClientBehaviors()).thenReturn(Map.of("valueChange", List.of(mock(ClientBehavior.class))));
        when(root.visitTree(any(), any())).thenAnswer(call -> {
            VisitCallback callback = call.getArgument(1);
            callback.visit(visit, source);
            return true;
        });
        try (var factory = mockStatic(VisitContext.class)) {
            factory.when(() -> VisitContext.createVisitContext(context)).thenReturn(visit);
            new PartialSubmitPhaseListener().afterPhase(event);
            verify(context, never()).getPartialViewContext();
        }
    }

    @Test
    void ignoresNonAjaxRequestsAndOtherPhases() {
        FacesContext context = mock(FacesContext.class);
        ExternalContext external = mock(ExternalContext.class);
        PhaseEvent event = mock(PhaseEvent.class);
        when(event.getFacesContext()).thenReturn(context);
        when(context.getExternalContext()).thenReturn(external);
        when(external.getRequestParameterMap()).thenReturn(Map.of());
        when(event.getPhaseId()).thenReturn(PhaseId.RESTORE_VIEW);
        PartialSubmitPhaseListener listener = new PartialSubmitPhaseListener();
        listener.afterPhase(event);
        verify(context, never()).getPartialViewContext();
        when(event.getPhaseId()).thenReturn(PhaseId.APPLY_REQUEST_VALUES);
        listener.afterPhase(event);
        verify(context, never()).getPartialViewContext();
    }
}

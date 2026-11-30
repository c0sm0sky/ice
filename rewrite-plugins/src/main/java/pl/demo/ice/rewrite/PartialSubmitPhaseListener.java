package pl.demo.ice.rewrite;

import jakarta.el.ValueExpression;
import jakarta.faces.component.UICommand;
import jakarta.faces.component.UIComponent;
import jakarta.faces.component.UIForm;
import jakarta.faces.component.UIInput;
import jakarta.faces.component.behavior.ClientBehaviorHolder;
import jakarta.faces.component.visit.VisitContext;
import jakarta.faces.component.visit.VisitResult;
import jakarta.faces.context.FacesContext;
import jakarta.faces.context.PartialViewContext;
import jakarta.faces.event.AbortProcessingException;
import jakarta.faces.event.PhaseEvent;
import jakarta.faces.event.PhaseId;
import jakarta.faces.event.PhaseListener;
import jakarta.faces.event.PreRenderViewEvent;
import jakarta.faces.event.SystemEvent;
import jakarta.faces.event.SystemEventListener;
import org.primefaces.behavior.ajax.AjaxBehavior;

import java.util.IdentityHashMap;
import java.util.Map;

/** Preserve ICEfaces partial-submit validation without narrowing form processing. */
public class PartialSubmitPhaseListener implements PhaseListener {
    private static final String KEY = PartialSubmitPhaseListener.class.getName();
    private record Required(boolean value, ValueExpression expression) {}

    public PhaseId getPhaseId() { return PhaseId.ANY_PHASE; }

    public void afterPhase(PhaseEvent event) {
        if (event.getPhaseId() != PhaseId.RESTORE_VIEW) return;
        FacesContext context = event.getFacesContext();
        String sourceId = context.getExternalContext().getRequestParameterMap().get("jakarta.faces.source");
        if (sourceId == null || context.getViewRoot() == null) return;
        UIComponent[] source = new UIComponent[1];
        context.getViewRoot().visitTree(VisitContext.createVisitContext(context), (visit, component) -> {
            if (sourceId.equals(component.getClientId(context))) {
                source[0] = component;
                return VisitResult.COMPLETE;
            }
            return VisitResult.ACCEPT;
        });
        if (source[0] == null) return;
        boolean partialSubmit = Boolean.parseBoolean(String.valueOf(
                source[0].getAttributes().get("icePartialSubmit")));
        if (!partialSubmit) return;
        UIComponent form = source[0];
        while (form != null && !(form instanceof UIForm)) form = form.getParent();
        if (form == null) return;
        PartialViewContext partial = context.getPartialViewContext();
        partial.getExecuteIds().add(form.getClientId(context));
        partial.getRenderIds().add(form.getClientId(context));
        Map<UIInput, Required> changed = new IdentityHashMap<>();
        disableRequired(form, source[0], changed);
        context.getExternalContext().getRequestMap().put(KEY, changed);
    }

    private void disableRequired(UIComponent component, UIComponent source, Map<UIInput, Required> changed) {
        if (component instanceof UIInput input && component != source && input.isValid()) {
            ValueExpression expression = input.getValueExpression("required");
            if (expression != null || input.isRequired()) {
                changed.put(input, new Required(input.isRequired(), expression));
                if (expression != null) {
                    input.setValueExpression("required", FacesContext.getCurrentInstance().getApplication()
                            .getExpressionFactory().createValueExpression(contextEL(), "#{false}", Boolean.class));
                } else input.setRequired(false);
            }
        }
        component.getFacetsAndChildren().forEachRemaining(child -> disableRequired(child, source, changed));
    }

    private jakarta.el.ELContext contextEL() {
        return FacesContext.getCurrentInstance().getELContext();
    }

    @SuppressWarnings("unchecked")
    public void beforePhase(PhaseEvent event) {
        if (event.getPhaseId() != PhaseId.RENDER_RESPONSE) return;
        FacesContext context = event.getFacesContext();
        if (context.getViewRoot() != null) {
            context.getViewRoot().subscribeToViewEvent(PreRenderViewEvent.class,
                    new SystemEventListener() {
                        public void processEvent(SystemEvent ignored) throws AbortProcessingException {
                            attachAjaxBehaviors(context);
                        }

                        public boolean isListenerForSource(Object source) {
                            return source == context.getViewRoot();
                        }
                    });
        }
        Map<UIInput, Required> changed = (Map<UIInput, Required>) context
                .getExternalContext().getRequestMap().remove(KEY);
        if (changed != null) changed.forEach((input, required) -> {
            if (required.expression() != null) input.setValueExpression("required", required.expression());
            else input.setRequired(required.value());
        });
    }

    private void attachAjaxBehaviors(FacesContext context) {
        if (context.getViewRoot() == null) return;
        context.getViewRoot().visitTree(VisitContext.createVisitContext(context), (visit, component) -> {
            if (!Boolean.parseBoolean(String.valueOf(component.getAttributes().get("icePartialSubmit")))
                    || component instanceof UICommand
                    || !(component instanceof ClientBehaviorHolder holder)) return VisitResult.ACCEPT;
            String event = holder.getDefaultEventName();
            if (event == null || !holder.getEventNames().contains(event)) return VisitResult.ACCEPT;
            if (!holder.getClientBehaviors().getOrDefault(event, java.util.List.of()).isEmpty()) return VisitResult.ACCEPT;
            AjaxBehavior behavior = (AjaxBehavior) context.getApplication().createBehavior(AjaxBehavior.BEHAVIOR_ID);
            behavior.setProcess("@form");
            behavior.setUpdate("@form");
            holder.addClientBehavior(event, behavior);
            return VisitResult.ACCEPT;
        });
    }
}

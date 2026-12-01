package pl.demo.ice.extras;

import pl.demo.ice.service.UserOperations;
import pl.demo.ice.service.UserSummary;

import javax.faces.application.FacesMessage;
import javax.faces.context.FacesContext;
import javax.faces.event.ActionEvent;
import javax.faces.event.PhaseId;
import javax.faces.event.ValueChangeEvent;
import javax.faces.model.SelectItem;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Session state and actions used by the component compatibility page. */
public class ComponentsBean {
    private static final int COVERAGE_PAGE_SIZE = 2;
    private static final List<String> SUGGESTION_OPTIONS = Arrays.asList(
            "admin", "administrator", "anna", "user");

    private UserOperations userService;
    private String coverageLogin;
    private String coveragePassword;
    private Integer coverageNumber;
    private String coverageRegion = "north";
    private String coverageCity = "gdansk";
    private String coverageSelectPhase = "";
    private String coverageRole = "admin";
    private String coverageRadioRole = "admin";
    private String[] coverageRoles = new String[0];
    private String[] coverageCheckedRoles = new String[0];
    private String coverageSuggestion;
    private String coverageLoginFilter;
    private String coverageFirstNameFilter;
    private String coverageLastNameFilter;
    private UserSummary coverageUsersSelectedRow;
    private int coveragePageIndex;
    private String coverageSortColumn = "login";
    private boolean coverageSortAscending = true;
    private boolean coveragePopupVisible;
    private final List<CoverageSeriesRow> coverageSeriesRows = Arrays.asList(
            new CoverageSeriesRow("Pierwszy"), new CoverageSeriesRow("Drugi"));

    public List<CoverageSeriesRow> getCoverageSeriesRows() { return coverageSeriesRows; }

    public static final class CoverageSeriesRow {
        private final String label;
        private String draft = "";
        private String saved = "";

        public CoverageSeriesRow(String label) { this.label = label; }
        public String getLabel() { return label; }
        public String getDraft() { return draft; }
        public void setDraft(String draft) { this.draft = draft; }
        public String getSaved() { return saved; }
        public String save() {
            saved = draft;
            return null;
        }
    }

    private int coverageTabChanges;
    private int coverageTabIndex;

    public String getCoverageTabFeedback() {
        return "Zmiana zakładki: " + (coverageTabIndex + 1) + ", zdarzenia: " + coverageTabChanges;
    }

    public void onCoverageTabChange(com.icesoft.faces.component.paneltabset.TabChangeEvent event) {
        coverageTabIndex = event.getNewTabIndex();
        coverageTabChanges++;
    }

    private String coverageMenuChoice = "Brak wyboru";

    public String getCoverageMenuChoice() { return coverageMenuChoice; }

    public String selectCoverageMenuSummary() {
        coverageMenuChoice = "Wybrano podsumowanie";
        return null;
    }

    public String selectCoverageMenuDetails() {
        coverageMenuChoice = "Wybrano szczegóły";
        return null;
    }

    public String selectCoverageMenuDisabled() {
        coverageMenuChoice = "Wybrano pozycję niedostępną";
        return null;
    }

    public List<com.icesoft.faces.component.menubar.MenuItem> getCoverageDynamicMenu() {
        return Arrays.asList(
                coverageMenuItem("summary", "Podsumowanie", "#{componentsBean.selectCoverageMenuSummary}", false),
                coverageMenuItem("details", "Szczegóły", "#{componentsBean.selectCoverageMenuDetails}", false),
                coverageMenuItem("disabled", "Niedostępna opcja", "#{componentsBean.selectCoverageMenuDisabled}", true));
    }

    private com.icesoft.faces.component.menubar.MenuItem coverageMenuItem(
            String id, String label, String action, boolean disabled) {
        com.icesoft.faces.component.menubar.MenuItem item = new com.icesoft.faces.component.menubar.MenuItem();
        item.setId(id);
        item.setValue(label);
        item.setAction(FacesContext.getCurrentInstance().getApplication().createMethodBinding(action, null));
        item.setDisabled(disabled);
        return item;
    }

    private int coverageBorderClicks;

    public int getCoverageBorderClicks() { return coverageBorderClicks; }

    public String clickCoverageBorder() {
        coverageBorderClicks++;
        return null;
    }

    private int coverageLayoutClicks;

    public int getCoverageLayoutClicks() { return coverageLayoutClicks; }

    public String clickCoverageLayout() {
        coverageLayoutClicks++;
        return null;
    }

    private String coverageStackPanel = "coverageStackSummary";
    private String coverageStackNote;

    public String getCoverageStackPanel() { return coverageStackPanel; }
    public String getCoverageStackNote() { return coverageStackNote; }
    public void setCoverageStackNote(String note) { coverageStackNote = note; }

    public String openCoverageStackDetails() {
        coverageStackPanel = "coverageStackDetails";
        return null;
    }

    public String openCoverageStackSummary() {
        coverageStackPanel = "coverageStackSummary";
        return null;
    }

    public String validateCoverageRequired() {
        FacesContext.getCurrentInstance().addMessage(null,
                new FacesMessage("Pole zostało poprawnie sprawdzone."));
        return null;
    }

    public String applyCoverageUserFilter() {
        coveragePageIndex = 0;
        return null;
    }

    public String clearCoverageUserFilter() {
        coverageLoginFilter = "";
        coverageFirstNameFilter = "";
        coverageLastNameFilter = "";
        coveragePageIndex = 0;
        return null;
    }

    public void changeCoverageRegion(ValueChangeEvent event) {
        if (!PhaseId.INVOKE_APPLICATION.equals(event.getPhaseId())) {
            event.setPhaseId(PhaseId.INVOKE_APPLICATION);
            event.queue();
            return;
        }
        coverageSelectPhase = event.getPhaseId().toString();
        coverageRegion = String.valueOf(event.getNewValue());
        coverageCity = "south".equals(event.getNewValue()) ? "krakow" : "gdansk";
    }

    public List<SelectItem> getCoverageCities() {
        return "south".equals(coverageRegion)
                ? Arrays.asList(new SelectItem("krakow", "Kraków"), new SelectItem("wroclaw", "Wrocław"))
                : Arrays.asList(new SelectItem("gdansk", "Gdańsk"), new SelectItem("torun", "Toruń"));
    }
    public String getCoverageRegion() { return coverageRegion; }
    public void setCoverageRegion(String coverageRegion) { this.coverageRegion = coverageRegion; }
    public String getCoverageCity() { return coverageCity; }
    public void setCoverageCity(String coverageCity) { this.coverageCity = coverageCity; }
    public String getCoverageSelectPhase() { return coverageSelectPhase; }

    public void updateCoverageSuggestions(ValueChangeEvent event) {
        Object value = event.getNewValue();
        coverageSuggestion = value == null ? null : value.toString();
    }

    public List<SelectItem> getCoverageSuggestions() {
        String prefix = coverageSuggestion == null ? "" : coverageSuggestion.trim().toLowerCase(Locale.ROOT);
        List<SelectItem> suggestions = new ArrayList<SelectItem>();
        for (String option : SUGGESTION_OPTIONS) {
            if (prefix.isEmpty() || option.startsWith(prefix)) suggestions.add(new SelectItem(option, option));
        }
        return suggestions;
    }

    public List<UserSummary> getCoverageUsers() {
        List<UserSummary> users = getFilteredCoverageUsers();
        return users;
    }

    public void selectCoverageUser(Object event) {
        try {
            int row = ((Number) event.getClass().getMethod("getRow").invoke(event)).intValue();
            boolean selected = Boolean.TRUE.equals(event.getClass().getMethod("isSelected").invoke(event));
            List<UserSummary> users = getCoverageUsers();
            coverageUsersSelectedRow = selected && row >= 0 && row < users.size() ? users.get(row) : null;
        } catch (ReflectiveOperationException exception) {
            throw new IllegalArgumentException("Nieobsługiwane zdarzenie wyboru wiersza", exception);
        }
    }

    private List<UserSummary> getFilteredCoverageUsers() {
        String loginFilter = normalizeFilter(coverageLoginFilter);
        String firstNameFilter = normalizeFilter(coverageFirstNameFilter);
        String lastNameFilter = normalizeFilter(coverageLastNameFilter);
        List<UserSummary> results = new ArrayList<UserSummary>();
        for (UserSummary user : userService.findAll()) {
            if (containsIgnoreCase(user.getLogin(), loginFilter)
                    && containsIgnoreCase(user.getImie(), firstNameFilter)
                    && containsIgnoreCase(user.getNazwisko(), lastNameFilter)) {
                results.add(user);
            }
        }
        final String column = coverageSortColumn == null ? "login" : coverageSortColumn;
        Collections.sort(results, new Comparator<UserSummary>() {
            @Override
            public int compare(UserSummary left, UserSummary right) {
                return sortValue(left, column).compareTo(sortValue(right, column));
            }
        });
        if (!coverageSortAscending) Collections.reverse(results);
        return results;
    }

    public int getCoveragePageSize() { return COVERAGE_PAGE_SIZE; }
    public int getCoverageFirstRow() { return coveragePageIndex * COVERAGE_PAGE_SIZE; }
    public void setCoverageFirstRow(int firstRow) {
        coveragePageIndex = Math.max(0, firstRow) / COVERAGE_PAGE_SIZE;
    }
    private static String normalizeFilter(String filter) {
        return filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean containsIgnoreCase(String value, String filter) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(filter);
    }

    private static String sortValue(UserSummary user, String column) {
        String value = "imie".equals(column) ? user.getImie()
                : "nazwisko".equals(column) ? user.getNazwisko() : user.getLogin();
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    public void showCoveragePopup(ActionEvent event) { coveragePopupVisible = true; }
    public void hideCoveragePopup(ActionEvent event) { coveragePopupVisible = false; }

    public void setUserService(UserOperations userService) { this.userService = userService; }
    public String getCoverageLogin() { return coverageLogin; }
    public void setCoverageLogin(String coverageLogin) { this.coverageLogin = coverageLogin; }
    public String getCoveragePassword() { return coveragePassword; }
    public void setCoveragePassword(String coveragePassword) { this.coveragePassword = coveragePassword; }
    public Integer getCoverageNumber() { return coverageNumber; }
    public void setCoverageNumber(Integer coverageNumber) { this.coverageNumber = coverageNumber; }
    public String getCoverageRole() { return coverageRole; }
    public void setCoverageRole(String coverageRole) { this.coverageRole = coverageRole; }
    public String getCoverageRadioRole() { return coverageRadioRole; }
    public void setCoverageRadioRole(String coverageRadioRole) { this.coverageRadioRole = coverageRadioRole; }
    public String[] getCoverageRoles() { return coverageRoles; }
    public void setCoverageRoles(String[] coverageRoles) { this.coverageRoles = coverageRoles; }
    public String[] getCoverageCheckedRoles() { return coverageCheckedRoles; }
    public void setCoverageCheckedRoles(String[] coverageCheckedRoles) { this.coverageCheckedRoles = coverageCheckedRoles; }
    public String getCoverageSuggestion() { return coverageSuggestion; }
    public void setCoverageSuggestion(String coverageSuggestion) { this.coverageSuggestion = coverageSuggestion; }
    public String getCoverageLoginFilter() { return coverageLoginFilter; }
    public void setCoverageLoginFilter(String coverageLoginFilter) { this.coverageLoginFilter = coverageLoginFilter; }
    public String getCoverageFirstNameFilter() { return coverageFirstNameFilter; }
    public void setCoverageFirstNameFilter(String coverageFirstNameFilter) { this.coverageFirstNameFilter = coverageFirstNameFilter; }
    public String getCoverageLastNameFilter() { return coverageLastNameFilter; }
    public void setCoverageLastNameFilter(String coverageLastNameFilter) { this.coverageLastNameFilter = coverageLastNameFilter; }
    public String getCoverageSortColumn() { return coverageSortColumn; }
    public UserSummary getCoverageUsersSelectedRow() { return coverageUsersSelectedRow; }
    public void setCoverageUsersSelectedRow(UserSummary selectedRow) { this.coverageUsersSelectedRow = selectedRow; }
    public String getCoverageSelectionFeedbackText() {
        return coverageUsersSelectedRow == null
                ? "Nie wybrano wiersza"
                : "Wybrano wiersz: " + coverageUsersSelectedRow.getLogin();
    }
    public void setCoverageSortColumn(String coverageSortColumn) { this.coverageSortColumn = coverageSortColumn; }
    public boolean isCoverageSortAscending() { return coverageSortAscending; }
    public void setCoverageSortAscending(boolean coverageSortAscending) {
        this.coverageSortAscending = coverageSortAscending;
    }
    public boolean isCoveragePopupVisible() { return coveragePopupVisible; }
}

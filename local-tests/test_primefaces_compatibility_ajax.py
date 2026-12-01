#!/usr/bin/env python3
"""Browser-test the migrated PrimeFaces version of the ICE compatibility fixture."""

import argparse
import pathlib
import sys
from urllib.parse import parse_qs, urljoin, urlsplit
from compatibility_contract import ACTION_SELECTORS

try:
    from playwright.sync_api import expect, sync_playwright
except ImportError:
    print("Install Playwright and Chromium: python -m pip install playwright && python -m playwright install chromium",
          file=sys.stderr)
    raise SystemExit(2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://127.0.0.1:8180/prime/")
    parser.add_argument("--username", default="admin")
    parser.add_argument("--password", default="admin")
    args = parser.parse_args()
    base_url = args.url.rstrip("/") + "/"
    failures = []

    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(headless=True)
        page = browser.new_page()
        page.set_default_timeout(10_000)
        page_errors = []
        page.on("pageerror", lambda error: page_errors.append(str(error)))

        def check(condition, label, details=""):
            if condition:
                print(f"PASS {label}")
            else:
                failures.append(label)
                print(f"FAIL {label}: {details or 'assertion failed'}", file=sys.stderr)

        def ajax(label, locator, expected_text=None):
            try:
                source = locator.get_attribute("id")
            except Exception as error:
                raise RuntimeError(f"{label}: action element is unavailable") from error

            def is_partial(response):
                request = response.request
                if request.method != "POST" or request.headers.get("faces-request", "").lower() != "partial/ajax":
                    return False
                fields = parse_qs(request.post_data or "")
                return fields.get("jakarta.faces.source", fields.get("javax.faces.source", [])) == [source]

            with page.expect_response(is_partial, timeout=10_000) as response_info:
                locator.click()
            response = response_info.value
            try:
                body = response.text()
                body_error = ""
            except Exception as exception:
                body = ""
                body_error = str(exception)
            page.wait_for_load_state("domcontentloaded")
            if expected_text is not None:
                page.wait_for_function(
                    "text => document.body.innerText.includes(text)", arg=expected_text, timeout=10_000
                )
            visible = page.locator("body").inner_text()
            ok = response.status == 200 and "xml" in response.headers.get("content-type", "").lower()
            body_is_partial = "<partial-response" in body
            body_unavailable_after_navigation = "navigated away from" in body_error
            ok = ok and (body_is_partial or body_unavailable_after_navigation)
            if expected_text is not None:
                ok = ok and expected_text in visible
            ok = ok and "Error processing request" not in visible and "Server Internal Error" not in visible
            details = (f"HTTP {response.status}; type={response.headers.get('content-type')}; "
                       f"request={response.request.url}; response={response.url}; "
                       f"body={body[:180]!r}; body_error={body_error!r}; page={visible[:180]!r}")
            check(ok, label, details)
            current = urlsplit(page.url)
            check(current.path.rstrip("/") == urlsplit(base_url).path.rstrip("/")
                  and not current.query and not current.fragment,
                  label + " keeps clean application URL", page.url)

        def select_partial(locator, value, source):
            page.evaluate("""() => {
                window.__partialCompleted = false;
                jQuery(document).one('pfAjaxComplete', () => { window.__partialCompleted = true; });
            }""")
            with page.expect_response(lambda response: response.request.method == "POST"
                                      and response.request.headers.get("faces-request", "").lower() == "partial/ajax"
                                      and parse_qs(response.request.post_data or "").get("jakarta.faces.source") == [source]) as response:
                locator.select_option(value)
            page.wait_for_function("() => window.__partialCompleted === true")
            return response.value

        def sort_ajax(label, header):
            table_id = header.get_attribute("id").rsplit(":", 1)[0]

            def is_sort_response(response):
                request = response.request
                if request.method != "POST" or request.headers.get("faces-request", "").lower() != "partial/ajax":
                    return False
                fields = parse_qs(request.post_data or "")
                return fields.get("jakarta.faces.source", fields.get("javax.faces.source", [])) == [table_id] \
                    and fields.get(table_id + "_sorting") == ["true"]

            with page.expect_response(is_sort_response, timeout=10_000) as response_info:
                header.click(position={"x": 18, "y": 8})
            response = response_info.value
            body = response.text()
            check(response.status == 200 and "<partial-response" in body,
                  label, f"HTTP {response.status}; {body[:220]!r}")
            page.wait_for_timeout(250)

        def paginate_ajax(label, control):
            table_id = "mainForm:coverageUsersTable"
            page.evaluate("""() => {
                window.__paginationCompleted = false;
                jQuery(document).one('pfAjaxComplete', () => { window.__paginationCompleted = true; });
            }""")

            def is_page_response(response):
                request = response.request
                if request.method != "POST" or request.headers.get("faces-request", "").lower() != "partial/ajax":
                    return False
                fields = parse_qs(request.post_data or "")
                return fields.get("jakarta.faces.source", fields.get("javax.faces.source", [])) == [table_id]

            with page.expect_response(is_page_response, timeout=10_000) as response_info:
                control.click()
            response = response_info.value
            page.wait_for_function("() => window.__paginationCompleted === true")
            body = response.text()
            visible = page.locator("body").inner_text()
            check(response.status == 200 and "<partial-response" in body
                  and "Error processing request" not in visible
                  and "Server Internal Error" not in visible,
                  label, f"HTTP {response.status}; {body[:220]!r}")
            current = urlsplit(page.url)
            check(current.path.rstrip("/") == urlsplit(base_url).path.rstrip("/")
                  and not current.query and not current.fragment,
                  label + " keeps clean application URL", page.url)
            return parse_qs(response.request.post_data or "")

        def check_link_style(selector, label):
            link = page.locator(selector).first
            styled = link.count() == 1 and link.evaluate("""e => {
                const s = getComputedStyle(e);
                return s.color === 'rgb(255, 255, 255)' && s.backgroundImage.includes('linear-gradient');
            }""")
            check(styled, label + " has shared button style")

        def select_report_owner(locator, label):
            target = locator.locator("option").filter(has_text=label).get_attribute("value")
            if locator.input_value() == target:
                return
            source = locator.get_attribute("id").replace("_input", "")

            def owner_change(response):
                request = response.request
                if request.method != "POST" or request.headers.get("faces-request", "").lower() != "partial/ajax":
                    return False
                fields = parse_qs(request.post_data or "")
                return fields.get("jakarta.faces.source", fields.get("javax.faces.source", [])) == [source]

            with page.expect_response(owner_change, timeout=10_000):
                locator.select_option(value=target)

        def check_navigation_layout():
            for selector, title in ((ACTION_SELECTORS["open_coverage"], "Komponenty"),
                                    (ACTION_SELECTORS["open_report"], "Dodatkowy flow")):
                link = page.locator(selector)
                group = link.locator("xpath=ancestor::div[contains(concat(' ', normalize-space(@class), ' '), ' navigation-group ')]")
                heading = group.locator("h2")
                ok = (group.count() == 1 and heading.count() == 1 and heading.inner_text() == title
                      and link.bounding_box()["y"] >= heading.bounding_box()["y"] + heading.bounding_box()["height"])
                check(ok, title + " link below matching heading")
            check(page.evaluate(r"""() => [...document.styleSheets].some(s => s.href && /ice\.css(?:[?]|$)/.test(s.href))
                  && getComputedStyle(document.body).fontFamily.includes('Inter')"""),
                  "shared stylesheet and typography applied")

        def check_flow_style(label):
            card = page.locator(".flow-card")
            styled = card.count() == 1 and card.evaluate(
                "e => { const s = getComputedStyle(e); return s.backgroundColor === 'rgb(255, 255, 255)' "
                "&& s.borderRadius === '12px' && s.boxShadow !== 'none' && parseFloat(s.padding) >= 20; }"
            )
            check(styled, label, "flow card has no expected shared-card styles")

        def open_secondary_flow():
            ajax("launch report flow AJAX", page.locator(ACTION_SELECTORS["open_report"]), "Run report")

        def goto_coverage():
            if page.locator("#mainForm\\:loginField").count():
                return
            if not page.locator(ACTION_SELECTORS["open_coverage"]).count():
                page.goto(base_url, wait_until="domcontentloaded")
            ajax("open compatibility panel AJAX", page.locator(ACTION_SELECTORS["open_coverage"]),
                 "Pola formularza")

        try:
            response = page.goto(base_url, wait_until="domcontentloaded")
            check(response.status == 200 and "Zaloguj się" in page.locator("body").inner_text(),
                  "login page loads")
            assets = page.locator("link[href], script[src]").evaluate_all(
                "nodes => nodes.map(n => n.href || n.src).filter(u => u.startsWith(location.origin))"
            )
            for asset in dict.fromkeys(assets):
                check(page.request.get(asset).status == 200, f"asset loads: {asset}")

            check_link_style(ACTION_SELECTORS["login"], "login link")
            page.locator(ACTION_SELECTORS["login_user"]).fill("invalid-user")
            page.locator(ACTION_SELECTORS["login_password"]).fill("wrong-password")
            ajax("invalid login AJAX", page.locator(ACTION_SELECTORS["login"]), "Nieprawidłowy login lub hasło.")
            page.locator(ACTION_SELECTORS["login_user"]).fill(args.username)
            page.locator(ACTION_SELECTORS["login_password"]).fill(args.password)
            ajax("valid login AJAX", page.locator(ACTION_SELECTORS["login"]), "Użytkownicy")
            check(page.url == base_url, "main URL stays at application root", page.url)

            check_navigation_layout()
            check_link_style(ACTION_SELECTORS["open_coverage"], "components link")
            check_link_style(ACTION_SELECTORS["open_report"], "report link")
            check_link_style(ACTION_SELECTORS["edit_user"], "edit link")
            check_link_style(ACTION_SELECTORS["logout"], "logout link")

            ajax("edit AJAX", page.locator(ACTION_SELECTORS["edit_user"]).first, "Edycja użytkownika")
            ajax("cancel AJAX", page.locator(ACTION_SELECTORS["cancel_user_edit"]), "Użytkownicy")
            ajax("reopen edit AJAX", page.locator(ACTION_SELECTORS["edit_user"]).first, "Edycja użytkownika")
            page.locator(ACTION_SELECTORS["edit_user_password"]).fill(args.password)
            ajax("save AJAX", page.locator(ACTION_SELECTORS["save_user"]), "Użytkownicy")
            ajax("logout AJAX", page.locator(ACTION_SELECTORS["logout"]), "Zaloguj się")
            page.locator(ACTION_SELECTORS["login_user"]).fill(args.username)
            page.locator(ACTION_SELECTORS["login_password"]).fill(args.password)
            ajax("login after logout AJAX", page.locator(ACTION_SELECTORS["login"]), "Użytkownicy")
            page.reload(wait_until="domcontentloaded")
            check("Użytkownicy" in page.locator("body").inner_text(), "authenticated refresh keeps session")
            table_box = page.locator(".user-table").bounding_box()
            links_box = page.locator(".user-actions").bounding_box()
            check(table_box is not None and links_box is not None
                  and links_box["y"] >= table_box["y"] + table_box["height"],
                  "report and component links appear below the user table")
            check(page.locator("body").evaluate("e => getComputedStyle(e).backgroundColor")
                  == "rgb(245, 247, 251)", "application stylesheet is applied")

            goto_coverage()
            check(page.url == base_url, "component page stays in the current flow session", page.url)
            check(page.locator("#mainForm\\:loginField").count() > 0,
                  "coverage view renders in the current flow")
            check("Error processing request" not in page.locator("body").inner_text(),
                  "authenticated coverage link renders")
            series_rows = page.locator(".compatibility-series-row")
            check(series_rows.count() == 2, "panelSeries renders both rows")
            for index, value in enumerate(("tekst pierwszy", "tekst drugi")):
                series_rows.nth(index).locator('input[type="text"]').fill(value)
            ajax("panelSeries saves the second row over AJAX",
                 series_rows.nth(1).locator('[id$="seriesSave"]'), "Zapisano: tekst drugi")
            saved = series_rows.locator(".compatibility-series-saved")
            check([value.strip() for value in saved.all_inner_texts()] == ["Zapisano:", "Zapisano: tekst drugi"],
                  "panelSeries action updates only its own row")
            ajax("panelSeries saves the first row over AJAX",
                 series_rows.nth(0).locator('[id$="seriesSave"]'), "Zapisano: tekst pierwszy")
            check([value.strip() for value in saved.all_inner_texts()] == [
                "Zapisano: tekst pierwszy", "Zapisano: tekst drugi"], "panelSeries preserves each saved row")
            dynamic_menu = page.locator('[id="mainForm:coverageDynamicMenu"]')
            dynamic_feedback = page.locator('[id="mainForm:coverageMenuChoice"]')
            expect(dynamic_feedback).to_have_text("Brak wyboru")
            for label, feedback_text in (("Podsumowanie", "Wybrano podsumowanie"),
                                         ("Szczegóły", "Wybrano szczegóły")):
                with page.expect_response(lambda response: response.request.method == "POST"
                                          and response.request.headers.get("faces-request", "").lower() == "partial/ajax") as menu_response:
                    dynamic_menu.get_by_text(label, exact=True).click()
                check(menu_response.value.status == 200, "dynamic menu action uses AJAX")
                expect(dynamic_feedback).to_have_text(feedback_text)
            dynamic_menu.get_by_text("Niedostępna opcja", exact=True).click(force=True)
            page.wait_for_timeout(200)
            expect(dynamic_feedback).to_have_text("Wybrano szczegóły")
            current = urlsplit(page.url)
            check(not current.query and not current.fragment, "dynamic menu keeps a clean URL")
            check_link_style(ACTION_SELECTORS["coverage_back"], "back link")
            for label, selector in (
                ("text input", "#mainForm\\:loginField"),
                ("password input", "#mainForm\\:passwordField"),
                ("select menu", "#mainForm\\:roleField_input"),
                ("multi-select", "select[multiple]"),
                ("radio group", ".compatibility-choice input[type=radio]"),
                ("file upload", "#mainForm\\:fileField_input"),
                ("rich text editor", "#mainForm\\:richTextField_editor"),
                ("calendar", "#mainForm\\:dateField_input"),
                ("autocomplete", "#mainForm\\:suggestionField_input"),
                ("menu bar", ".ui-menubar"),
                ("context menu", "#mainForm\\:coverageContextMenu"),
                ("tab view", ".ui-tabs"),
                ("data table", ".compatibility-table"),
                ("progress bar", ".ui-progressbar"),
                ("confirmation dialog", "#mainForm\\:coverageConfirmation"),
                ("popup dialog", "#mainForm\\:coveragePopup"),
                ("tooltip", "#mainForm\\:coverageTooltip"),
                ("divider", ".compatibility-divider"),
            ):
                check(page.locator(selector).count() > 0, f"component renders: {label}")

            header_filters = all(page.locator(ACTION_SELECTORS[key]).evaluate("""input => {
                const header = input.closest('.compatibility-column-header');
                const style = header && getComputedStyle(header);
                return !!header && !!header.closest('th') && style.display === 'flex'
                    && style.flexDirection === 'column';
            }""") for key in ("coverage_login_filter", "coverage_first_name_filter", "coverage_last_name_filter"))
            check(header_filters, "column filters are stacked in their headers")

            def table_logins():
                return [row.locator("td").nth(0).inner_text().strip()
                        for row in page.locator("div.compatibility-table tbody tr").all()]

            logins_before_sort = table_logins()
            sort_ajax("sort table by first name AJAX",
                      page.locator("div.compatibility-table th").filter(has_text="Imię").first)
            sorted_logins = table_logins()
            active_sort = page.locator("div.compatibility-table th").filter(has_text="Imię").get_attribute("aria-sort")
            check(len(logins_before_sort) == 2 and len(sorted_logins) == 2
                  and active_sort in ("ascending", "descending"),
                  "table sorts rows by first name", repr(sorted_logins))

            table_id = "mainForm:coverageUsersTable"
            selection_feedback = page.locator('[id$="coverageSelectionFeedbackText"]')
            initial_selection_feedback = selection_feedback.inner_text()
            first_selected_row = page.locator(
                f'#mainForm\\:coverageUsersTable tbody tr[data-rk="{sorted_logins[0]}"]')
            replacement_row = page.locator(
                f'#mainForm\\:coverageUsersTable tbody tr[data-rk="{sorted_logins[1]}"]')
            page.evaluate("""() => {
                window.__rowSelectionCompleted = false;
                jQuery(document).one('pfAjaxComplete', () => { window.__rowSelectionCompleted = true; });
            }""")
            with page.expect_response(lambda response: response.request.method == "POST"
                                      and response.request.headers.get("faces-request", "").lower() == "partial/ajax"
                                      and parse_qs(response.request.post_data or "").get("jakarta.faces.source") == [table_id]):
                first_selected_row.click()
            page.wait_for_function("() => window.__rowSelectionCompleted === true")
            first_row_selected = first_selected_row.get_attribute("aria-selected") == "true"
            first_selection_feedback = selection_feedback.inner_text().strip()
            page.evaluate("""() => {
                window.__rowSelectionCompleted = false;
                jQuery(document).one('pfAjaxComplete', () => { window.__rowSelectionCompleted = true; });
            }""")
            with page.expect_response(lambda response: response.request.method == "POST"
                                      and response.request.headers.get("faces-request", "").lower() == "partial/ajax"
                                      and parse_qs(response.request.post_data or "").get("jakarta.faces.source") == [table_id]):
                replacement_row.click()
            page.wait_for_function("() => window.__rowSelectionCompleted === true")
            check(first_row_selected and first_selected_row.get_attribute("aria-selected") == "false"
                  and replacement_row.get_attribute("aria-selected") == "true"
                  and "Nie wybrano wiersza" in initial_selection_feedback
                  and first_selection_feedback == f"Wybrano wiersz: {sorted_logins[0]}"
                  and selection_feedback.inner_text().strip() == f"Wybrano wiersz: {sorted_logins[1]}",
                  "row selection is single and a new row replaces the previous selection",
                  repr({"initial_feedback": initial_selection_feedback,
                        "first": first_selected_row.get_attribute("aria-selected"),
                        "replacement": replacement_row.get_attribute("aria-selected"),
                        "first_feedback": first_selection_feedback,
                        "selection_binding": selection_feedback.inner_text()}))

            check(page.locator('#mainForm\\:requiredField').input_value() == "", "required field remains empty during table actions")
            first_page = sorted_logins
            paginator = page.locator('#mainForm\\:coverageUsersTable_paginator_bottom')
            check(paginator.is_visible(), "PrimeFaces table paginator renders")
            page_request = paginate_ajax("next table page AJAX", paginator.locator(".ui-paginator-next"))
            second_page = table_logins()
            check(first_page + second_page == ["admin", "bob", "alice"],
                  "table sorts all rows by first name across pages",
                  repr({"first": first_page, "second": second_page,
                        "offset": page_request.get("mainForm:coverageUsersTable_first"),
                        "request": page_request}))
            paginate_ajax("previous table page AJAX", paginator.locator(".ui-paginator-prev"))

            page.locator(ACTION_SELECTORS["coverage_login_filter"]).fill("alice")
            ajax("filter table AJAX", page.locator(ACTION_SELECTORS["coverage_filter"]))
            check(table_logins() == ["alice"], "table filter keeps matching user")
            check(selection_feedback.inner_text().strip()
                  == f"Wybrano wiersz: {sorted_logins[1]}",
                  "selection outputText reads the selected row from the bean",
                  selection_feedback.inner_text())
            ajax("clear login filter", page.locator(ACTION_SELECTORS["coverage_clear_filter"]))
            expected_login = table_logins()[0]
            first_name = page.locator("div.compatibility-table tbody tr td").nth(1).inner_text().strip()
            page.locator(ACTION_SELECTORS["coverage_first_name_filter"]).fill(first_name)
            ajax("filter table by first name", page.locator(ACTION_SELECTORS["coverage_filter"]))
            check(table_logins() == [expected_login], "first-name column filter returns matching user", repr(table_logins()))
            ajax("clear first-name filter", page.locator(ACTION_SELECTORS["coverage_clear_filter"]))
            expected_login = table_logins()[0]
            last_name = page.locator("div.compatibility-table tbody tr td").nth(2).inner_text().strip()
            page.locator(ACTION_SELECTORS["coverage_last_name_filter"]).fill(last_name)
            ajax("filter table by surname", page.locator(ACTION_SELECTORS["coverage_filter"]))
            check(table_logins() == [expected_login], "surname column filter returns matching user", repr(table_logins()))
            ajax("clear table filter AJAX", page.locator(ACTION_SELECTORS["coverage_clear_filter"]))
            check(len(table_logins()) == 2, "clearing table filters restores first page")

            roles = page.locator('select[id="mainForm:coverageRoles"]')
            check(roles.is_visible() and roles.bounding_box()["width"] >= 150,
                  "multi-select is visible and wide enough")
            roles.select_option(["admin", "user"])
            check(roles.evaluate("e => [...e.options].filter(o => o.selected).map(o => o.value)") == ["admin", "user"],
                  "multi-select accepts both roles")
            validate = page.locator('[id="mainForm:coverageValidate"]')
            ajax("empty required field validation", validate)
            check("Pole wymagane nie może być puste." in page.locator("body").inner_text()
                  and "Pole zostało poprawnie sprawdzone." not in page.locator("body").inner_text(),
                  "empty required field prevents action")
            message = page.get_by_text("Pole wymagane nie może być puste.", exact=False).last
            check(message.evaluate("el => getComputedStyle(el).color") == "rgb(191, 80, 96)",
                  "validation message is red in compatibility panel")
            row_after_validation = page.locator(
                f'#mainForm\\:coverageUsersTable tbody tr[data-rk="{sorted_logins[0]}"]')
            page.evaluate("""() => {
                window.__rowSelectionCompleted = false;
                jQuery(document).one('pfAjaxComplete', () => { window.__rowSelectionCompleted = true; });
            }""")
            with page.expect_response(lambda response: response.request.method == "POST"
                                      and response.request.headers.get("faces-request", "").lower() == "partial/ajax"
                                      and parse_qs(response.request.post_data or "").get("jakarta.faces.source") == [table_id]):
                row_after_validation.click()
            page.wait_for_function("() => window.__rowSelectionCompleted === true")
            check(row_after_validation.get_attribute("aria-selected") == "true",
                  "PrimeFaces row selection works after required validation error")
            region = page.locator('[id="mainForm:coverageRegion_input"]')
            city = page.locator('[id="mainForm:coverageCity_input"]')
            select_partial(region, "south", "mainForm:coverageRegion")
            region_label = page.locator('[id="mainForm:coverageRegion_label"]')
            city_label = page.locator('[id="mainForm:coverageCity_label"]')
            check(city.locator("option").evaluate_all("items => items.map(item => item.value)") == ["krakow", "wroclaw"]
                  and region.input_value() == "south" and region_label.inner_text() == "Południe"
                  and city.input_value() == "krakow" and city_label.inner_text() == "Kraków"
                  and "INVOKE_APPLICATION" in page.locator('[id="mainForm:coverageSelectPhase"]').inner_text(),
                  "dependent city updates after required validation error",
                  f"region={region.input_value()!r}/{region_label.inner_text()!r}; city={city.input_value()!r}/{city_label.inner_text()!r}; phase={page.locator('[id=\"mainForm:coverageSelectPhase\"]').inner_text()!r}; messages={page.locator('body').inner_text()[-350:]!r}")
            city_label.click()
            city_options = page.locator('#mainForm\\:coverageCity_panel .ui-selectonemenu-item')
            check(city_options.evaluate_all("items => items.map(item => item.innerText.trim())") == ["Kraków", "Wrocław"],
                  "city menu shows refreshed options after required validation error")
            page.keyboard.press("Escape")
            page.locator(ACTION_SELECTORS["coverage_login_filter"]).fill("alice")
            ajax("filter with validation error", page.locator(ACTION_SELECTORS["coverage_filter"]))
            check(table_logins() == ["alice"], "table filtering works after validation error")
            ajax("clear filter with validation error", page.locator(ACTION_SELECTORS["coverage_clear_filter"]))
            check(len(table_logins()) == 2, "clearing filters works after validation error")
            first_page_after_error = table_logins()
            paginate_ajax("paginate with validation error", paginator.locator(".ui-paginator-next"))
            second_page_after_error = table_logins()
            check(len(first_page_after_error) == 2 and len(second_page_after_error) == 1
                  and first_page_after_error != second_page_after_error,
                  "pagination changes table rows after required field validation error",
                  repr((first_page_after_error, second_page_after_error)))
            page.locator('[id="mainForm:requiredField"]').fill("wymagane")
            ajax("valid required field submission", validate)
            check("Pole zostało poprawnie sprawdzone." in page.locator("body").inner_text(),
                  "filled required field permits action")
            check(roles.evaluate("e => [...e.options].filter(o => o.selected).map(o => o.value)") == ["admin", "user"],
                  "multi-select values survive valid submission")

            select_partial(region, "north", "mainForm:coverageRegion")
            number = page.locator('[id="mainForm:coverageNumber"]')
            number.fill("99")
            role_response = select_partial(page.locator('[id="mainForm:roleField_input"]'), "user", "mainForm:roleField")
            check(role_response.status == 200, "partial submit with invalid unrelated field AJAX")
            check(number.input_value() == "99" and "Wybrana rola: admin" in page.locator('[id="mainForm:roleStatus"]').inner_text(),
                  "invalid unrelated field blocks partial submit as in ICEfaces")
            region = page.locator('[id="mainForm:coverageRegion_input"]')
            city = page.locator('[id="mainForm:coverageCity_input"]')
            select_partial(region, "south", "mainForm:coverageRegion")
            region_label = page.locator('[id="mainForm:coverageRegion_label"]')
            city_label = page.locator('[id="mainForm:coverageCity_label"]')
            check(number.input_value() == "99"
                  and city.locator("option").evaluate_all("items => items.map(item => item.value)") == ["gdansk", "torun"]
                  and region.input_value() == "south" and region_label.inner_text() == "Południe"
                  and city.input_value() == "gdansk" and city_label.inner_text() == "Gdańsk"
                  and "INVOKE_APPLICATION" in page.locator('[id="mainForm:coverageSelectPhase"]').inner_text(),
                  "invalid number prevents dependent city update as in ICEfaces",
                  f"number={number.input_value()!r}; region={region.input_value()!r}/{region_label.inner_text()!r}; city={city.input_value()!r}/{city_label.inner_text()!r}; options={city.locator('option').evaluate_all('items => items.map(item => item.value)')!r}; phase={page.locator('[id=\"mainForm:coverageSelectPhase\"]').inner_text()!r}")
            number.fill("5")

            page.locator("#mainForm\\:loginField").fill("coverage-test")
            page.locator("#mainForm\\:passwordField").fill("coverage-secret")
            page.locator("#mainForm\\:requiredField").fill("wymagane")
            role_input = page.locator("#mainForm\\:roleField_input")
            if role_input.input_value() != "admin":
                select_partial(role_input, "admin", "mainForm:roleField")
                check("Wybrana rola: admin" in page.locator("#mainForm\\:roleStatus").inner_text(),
                      "role returns to admin after correcting number",
                      f"widget={role_input.input_value()!r}; status={page.locator('#mainForm\\:roleStatus').inner_text()!r}; number={number.input_value()!r}; messages={page.locator('body').inner_text()[-250:]!r}")
            select_partial(role_input, "user", "mainForm:roleField")
            check("Wybrana rola: user" in page.locator("#mainForm\\:roleStatus").inner_text(),
                  "role changes to user after correcting number",
                  f"widget={role_input.input_value()!r}; status={page.locator('#mainForm\\:roleStatus').inner_text()!r}; number={number.input_value()!r}; messages={page.locator('body').inner_text()[-250:]!r}")
            check(page.locator("#mainForm\\:roleField_input").input_value() == "user"
                  and "Wybrana rola: user" in page.locator("#mainForm\\:roleStatus").inner_text(),
                  "role selection refreshes dependent output")
            region = page.locator('[id="mainForm:coverageRegion_input"]')
            city = page.locator('[id="mainForm:coverageCity_input"]')
            for value, expected in (("south", ["krakow", "wroclaw"]), ("north", ["gdansk", "torun"])):
                with page.expect_response(lambda response: response.request.method == "POST"
                                          and response.request.headers.get("faces-request", "").lower() == "partial/ajax"
                                          and parse_qs(response.request.post_data or "").get("jakarta.faces.source") == ["mainForm:coverageRegion"]) as region_response:
                    region.select_option(value)
                check(region_response.value.status == 200, "region change AJAX")
                page.wait_for_timeout(300)
                check(city.locator("option").evaluate_all("items => items.map(item => item.value)") == expected
                      and city.input_value() == expected[0]
                      and "INVOKE_APPLICATION" in page.locator('[id="mainForm:coverageSelectPhase"]').inner_text(),
                      "region listener refreshes dependent city in invoke application", value)

            role_checks = page.locator('.compatibility-choice input[type="checkbox"]')
            role_boxes = page.locator('.compatibility-choice .ui-chkbox-box')
            role_boxes.nth(0).click()
            role_boxes.nth(1).click()
            page.locator('.compatibility-choice input[type="radio"][value="admin"]').check()
            check(page.locator("#mainForm\\:roleField_input").input_value() == "user"
                  and role_checks.count() == 2 and all(role_checks.nth(i).is_checked() for i in range(2))
                  and page.locator('.compatibility-choice input[type="radio"][value="admin"]').is_checked(),
                  "form controls accept selections")

            page.locator("#mainForm\\:roleField_input").select_option("admin")
            page.wait_for_function("document.querySelector('[id=\"mainForm:roleStatus\"]')?.textContent.includes('admin')")
            check("Wybrana rola: admin" in page.locator("#mainForm\\:roleStatus").inner_text(),
                  "role selection refreshes dependent output")

            suggestion = page.locator("#mainForm\\:suggestionField_input")
            suggestion.fill("")
            suggestion.click()
            suggestion.press_sequentially("adm", delay=100)
            suggestion_rows = page.locator("#mainForm\\:suggestionField_panel .ui-autocomplete-item")
            try:
                suggestion_rows.first.wait_for(state="visible", timeout=2500)
                check(suggestion_rows.all_inner_texts() == ["admin", "administrator"],
                      "autocomplete filters matching suggestions")
                suggestion_rows.nth(1).click()
                check(suggestion.input_value() == "administrator", "autocomplete selects a suggestion")
            except Exception as error:
                check(False, "autocomplete filters and selects suggestions", str(error).splitlines()[0])

            editor = page.locator("#mainForm\\:richTextField_editor .ql-editor")
            editor.fill("PrimeFaces editor test")
            check("PrimeFaces editor test" in editor.inner_text(), "rich text editor accepts text")
            file_input = page.locator("#mainForm\\:fileField_input")
            file_input.set_input_files({"name": "primefaces-upload.txt", "mimeType": "text/plain",
                                        "buffer": b"PrimeFaces upload test"})
            check("primefaces-upload.txt" in page.locator("#mainForm\\:fileField").inner_text(),
                  "file upload queues a file")
            with page.expect_response(
                lambda response: response.request.method == "POST"
                and response.request.headers.get("faces-request", "").lower() == "partial/ajax"
                and response.url.startswith(base_url),
                timeout=10_000,
            ) as upload_response:
                page.locator("#mainForm\\:fileField button.ui-fileupload-upload").click()
            upload_result = upload_response.value
            check(upload_result.status == 200 and "<partial-response" in upload_result.text(),
                  "file upload AJAX completes", f"HTTP {upload_result.status}")

            date_input = page.locator("#mainForm\\:dateField_input")
            original_date = date_input.input_value()
            date_input.click()
            page.locator("#mainForm\\:dateField_panel .ui-datepicker-calendar a").filter(has_text="15").first.click()
            check(date_input.input_value() != original_date, "calendar selects a date")

            tabs = page.locator(".ui-tabs-nav li")
            tab_feedback = page.locator('[id$="coverageTabFeedback"]')
            expect(tab_feedback).to_have_text("Zmiana zakładki: 1, zdarzenia: 0")
            tabs.nth(1).click()
            expect(page.get_by_text("Druga zakładka ICEfaces", exact=True)).to_be_visible()
            expect(tab_feedback).to_have_text("Zmiana zakładki: 2, zdarzenia: 1")
            tabs.nth(0).click()
            expect(page.get_by_text("Zakładka ICEfaces", exact=True)).to_be_visible()
            expect(tab_feedback).to_have_text("Zmiana zakładki: 1, zdarzenia: 2")
            current = urlsplit(page.url)
            check(not current.query and not current.fragment, "tab change keeps a clean URL")

            confirm_link = page.locator(ACTION_SELECTORS["coverage_confirm"])
            confirm_link.click()
            confirm = page.locator("#mainForm\\:coverageConfirmation")
            page.wait_for_timeout(250)
            check(confirm.is_visible(), "confirmation opens")
            if confirm.is_visible():
                cancel = confirm.get_by_role("button", name="Nie")
                cancel.click()
                check(not confirm.is_visible(), "confirmation cancel closes")
                confirm_link.click()
                confirm.get_by_role("button", name="Tak").click()
                check(not confirm.is_visible(), "confirmation accept closes")

            ajax("open popup AJAX", page.locator(ACTION_SELECTORS["coverage_popup_open"]), "Okno ICEfaces")
            dialog = page.locator("#mainForm\\:coveragePopup")
            check(dialog.is_visible(), "popup opens")
            if dialog.is_visible():
                close_link = page.locator(ACTION_SELECTORS["coverage_popup_close"])
                if close_link.count():
                    ajax("close popup AJAX", close_link)
                    check(not dialog.is_visible(), "popup closes")
                else:
                    check(False, "popup exposes its AJAX close action", "converted dialog body has no close link")
                    close_button = dialog.locator(".ui-dialog-titlebar-close")
                    if close_button.count():
                        close_button.click()
                        check(not dialog.is_visible(), "popup closes with PrimeFaces titlebar control")

            stack_summary = page.locator('[id$=":coverageStackSummary"]')
            stack_details = page.locator('[id$=":coverageStackDetails"]')
            expect(stack_summary).to_be_visible()
            expect(stack_details).to_be_hidden()
            ajax("panelStack opens despite required field in hidden panel",
                 page.get_by_role("link", name="Otwórz szczegóły stosu"), "Szczegóły stosu")
            expect(stack_details).to_be_visible()
            expect(stack_summary).to_be_hidden()
            close_stack = page.get_by_role("link", name="Wróć do podsumowania stosu")
            ajax("panelStack validates required field in active panel", close_stack, "Uzupełnij notatkę stosu.")
            expect(stack_details).to_be_visible()
            expect(stack_summary).to_be_hidden()
            page.locator('[id$=":coverageStackNote"]').fill("Notatka zapisana")
            ajax("panelStack returns after active validation passes", close_stack, "Podsumowanie stosu")
            expect(stack_summary).to_be_visible()
            expect(stack_details).to_be_hidden()

            layout = page.locator('[id$=":coverageLayoutFlow"]').bounding_box()
            first_block = page.locator('[id$=":coverageLayoutFirst"]').bounding_box()
            second_block = page.locator('[id$=":coverageLayoutSecond"]').bounding_box()
            check(all((layout, first_block, second_block))
                  and abs((first_block["x"] - layout["x"]) - 9) < 2
                  and abs((first_block["y"] - layout["y"]) - 9) < 2
                  and abs((second_block["x"] - first_block["x"]) - 28) < 2
                  and abs((second_block["y"] - first_block["y"]) - 56) < 2,
                  "panelLayout preserves explicit offsets")
            positioned_rows = page.locator(".compatibility-positioned-row")
            expect(positioned_rows).to_have_text(["Pozycja: Pierwszy", "Pozycja: Drugi"])
            check(positioned_rows.nth(0).bounding_box()["y"] < positioned_rows.nth(1).bounding_box()["y"],
                  "disabled panelPositioned keeps items in list order")
            ajax("panelLayout inner link uses AJAX", page.get_by_role("link", name="Akcja układu"),
                 "Kliknięcia układu: 1")

            north, west, center, east, south = (
                page.locator(f'[id$=":coverageBorder{region}"]').bounding_box()
                for region in ("North", "West", "Center", "East", "South")
            )
            check(all((north, west, center, east, south))
                  and west["x"] < center["x"] < east["x"]
                  and north["y"] < min(west["y"], center["y"], east["y"])
                  and max(west["y"], center["y"], east["y"]) < south["y"],
                  "panelBorder positions all five regions")
            ajax("panelBorder inner link uses AJAX", page.get_by_role("link", name="Akcja panelu"),
                 "Kliknięcia panelu: 1")

            collapsible_header = page.get_by_text("Panel rozwijany", exact=True)
            collapsible_content = page.get_by_text("Treść panelu rozwijanego", exact=True)
            expect(collapsible_header).to_be_visible()
            expect(collapsible_content).to_be_hidden()
            collapsible_header.click()
            expect(collapsible_content).to_be_visible()
            collapsible_header.click()
            expect(collapsible_content).to_be_hidden()
            current = urlsplit(page.url)
            check(not current.query and not current.fragment, "panelCollapsible keeps a clean URL")

            tooltip_target = page.locator(".compatibility-tooltip-target")
            tooltip_target.hover()
            page.wait_for_timeout(650)
            tooltip_content = page.get_by_text("Informacje o użytkowniku", exact=True)
            tooltip_box = tooltip_content.bounding_box() if tooltip_content.count() else None
            tooltip_in_view = (tooltip_box is not None and tooltip_box["y"] + tooltip_box["height"] > 0
                               and tooltip_box["y"] < page.viewport_size["height"])
            check(tooltip_content.count() > 0 and tooltip_content.is_visible() and tooltip_in_view,
                  "tooltip appears on hover")
            page.mouse.move(5, 5)
            page.wait_for_timeout(150)

            context_target = page.locator(".compatibility-context-target")
            context_target.click(button="right")
            context_menu = page.locator("#mainForm\\:coverageContextMenu")
            check(context_menu.is_visible(), "context menu opens on right-click")
            if context_menu.is_visible():
                menu_link = page.locator(ACTION_SELECTORS["coverage_context_return"])
                if menu_link.count():
                    try:
                        ajax("context menu link returns to users AJAX", menu_link, "Użytkownicy")
                    except Exception:
                        check(False, "context menu link returns to users", page.url)
                        page.goto(base_url, wait_until="domcontentloaded")
                else:
                    check(False, "context menu contains return link")
                    page.goto(base_url, wait_until="domcontentloaded")
            else:
                goto_coverage()

            goto_coverage()
            try:
                menu_return = page.locator(ACTION_SELECTORS["coverage_menu_return"])
                ajax("menu link returns to users AJAX", menu_return, "Użytkownicy")
            except Exception as error:
                check(False, "menu link returns to users", str(error).splitlines()[0])
                page.goto(base_url, wait_until="domcontentloaded")
            users_view = (page.locator(ACTION_SELECTORS["open_report"]).count() == 1
                          and page.locator(ACTION_SELECTORS["open_coverage"]).count() == 1
                          and page.locator(ACTION_SELECTORS["coverage_back"]).count() == 0)
            check(users_view, "menu return renders the users view")
            if users_view:
                page.reload(wait_until="domcontentloaded")
                users_links_after_refresh = (page.locator(ACTION_SELECTORS["open_report"]).count() == 1
                                             and page.locator(ACTION_SELECTORS["open_coverage"]).count() == 1)
                check(users_links_after_refresh, "users links survive refresh after menu return")
                ajax("report link opens after menu return", page.locator(ACTION_SELECTORS["open_report"]),
                     "Run report")
                ajax("report flow returns after menu return", page.locator(ACTION_SELECTORS["cancel_report"]),
                     "Użytkownicy")
                ajax("components link works after menu return", page.locator(ACTION_SELECTORS["open_coverage"]),
                     "Pola formularza")
                ajax("menu return works after report flow", page.locator(ACTION_SELECTORS["coverage_menu_return"]),
                     "Użytkownicy")
            goto_coverage()
            divider = page.locator(".compatibility-divider")
            divider.scroll_into_view_if_needed()
            first_pane = divider.locator(".ui-splitter-panel").first
            if first_pane.count():
                divider_box = divider.bounding_box()
                original_width = first_pane.bounding_box()["width"]
                page.mouse.move(divider_box["x"] + divider_box["width"] / 2,
                                divider_box["y"] + divider_box["height"] / 2)
                page.mouse.down()
                page.mouse.move(divider_box["x"] + 70, divider_box["y"] + divider_box["height"] / 2, steps=6)
                page.mouse.up()
                check(abs(first_pane.bounding_box()["width"] - original_width) > 10,
                      "divider can be resized")
            else:
                check(False, "divider has two resizable panes", "converted PrimeFaces divider has no pane markup")

            goto_coverage()
            page.keyboard.press("Escape")
            ajax("coverage back link returns to users AJAX", page.locator(ACTION_SELECTORS["coverage_back"]),
                 "Użytkownicy")
            try:
                page.wait_for_timeout(250)
                check("Użytkownicy" in page.locator("body").inner_text(), "coverage back link returns to users")
            except Exception:
                check(False, "coverage back link returns to users", page.url)
                page.goto(base_url, wait_until="domcontentloaded")

            open_secondary_flow()
            check_flow_style("report flow is styled")
            check_link_style(ACTION_SELECTORS["run_report"], "run report link")
            check_link_style(ACTION_SELECTORS["save_note"], "save note link")
            owner_choice = page.locator("select").nth(0)
            report_choice = page.locator("select").nth(1)
            note_draft = page.locator('textarea[id$=":noteDraft"]')
            draft_text = "Niezapisany szkic podczas zmiany właściciela"
            note_draft.fill(draft_text)
            previous_report_values = report_choice.locator("option").evaluate_all(
                "options => options.map(option => option.value)"
            )
            select_report_owner(owner_choice, "alice")
            page.wait_for_function("""previous => {
                const select = document.querySelector('select[id$=\\":reportChoice_input\\"]');
                return select && [...select.options].map(option => option.value).join('|') !== previous.join('|');
            }""", arg=previous_report_values)
            check(note_draft.input_value() == draft_text,
                  "owner AJAX preserves unsaved textarea draft")
            refreshed_report_values = report_choice.locator("option").evaluate_all(
                "options => options.map(option => option.value)"
            )
            check(len(refreshed_report_values) > 1
                  and refreshed_report_values != previous_report_values
                  and report_choice.input_value() in refreshed_report_values,
                  "owner AJAX refreshes and selects that owner's reports",
                  f"values={refreshed_report_values}, selected={report_choice.input_value()}")
            page.wait_for_function("() => [...document.querySelectorAll('.flow-status')].some(e => e.textContent.trim() === 'Właściciel: alice')")
            check(page.locator(".flow-status").filter(has_text="Właściciel: alice").count() == 1,
                  "owner label updates to alice")
            select_report_owner(owner_choice, "bob")
            page.wait_for_function("() => [...document.querySelectorAll('.flow-status')].some(e => e.textContent.trim() === 'Właściciel: bob')")
            check(page.locator(".flow-status").filter(has_text="Właściciel: bob").count() == 1,
                  "owner label updates to bob")
            select_report_owner(owner_choice, "admin — Admin Systemu")
            page.wait_for_function("() => [...document.querySelectorAll('.flow-status')].some(e => e.textContent.trim() === 'Właściciel: admin')")
            check(page.locator(".flow-status").filter(has_text="Właściciel: admin").count() == 1,
                  "owner label updates to admin")
            check(note_draft.input_value() == draft_text,
                  "second owner AJAX preserves unsaved textarea draft")
            note_text = "Notatka zapisana przez flow"
            note_draft.fill(note_text)
            ajax("save note through flow AJAX", page.locator(ACTION_SELECTORS["save_note"]), note_text)
            check(note_text in page.locator("body").inner_text(), "saved note remains after flow action")
            unsaved_note = "Niezapisana zmiana notatki"
            note_draft.fill(unsaved_note)
            ajax("run report AJAX", page.locator(ACTION_SELECTORS["run_report"]), "Raport użytkowników")
            check_flow_style("report result is styled")
            check_link_style(ACTION_SELECTORS["download_report"], "download report link")
            check_link_style(ACTION_SELECTORS["finish_report"], "finish report link")
            report_table = page.locator(".flow-report-table")
            report_text = report_table.inner_text()
            check(report_table.locator("tbody tr").count() > 0 and "admin" in report_text
                  and note_text in page.locator("body").inner_text(), "report displays database rows and note")
            check(unsaved_note not in page.locator("body").inner_text(),
                  "running report does not save note draft")
            with page.expect_download(timeout=10_000) as download_info:
                page.locator(ACTION_SELECTORS["download_report"]).click()
            download = download_info.value
            csv_content = pathlib.Path(download.path()).read_text(encoding="utf-8-sig")
            check(download.suggested_filename == "raport-uzytkownikow.csv", "report download has filename")
            check('"admin"' in csv_content and "Admin" in csv_content, "downloaded CSV contains report data")
            check(f'Notatka,"{note_text}"' in csv_content and unsaved_note not in csv_content,
                  "downloaded CSV contains saved note instead of draft")
            ajax("return to report selection AJAX", page.locator(ACTION_SELECTORS["back_to_report_list"]), "Run report")
            check("Dostępne raporty" in page.locator("body").inner_text()
                  and "admin" in page.locator("body").inner_text().lower(),
                  "report selection returns with database entries and owner")
            owner_choice = page.locator("select").nth(0)
            select_report_owner(owner_choice, "admin — Admin Systemu")
            report_choice = page.locator("select").nth(1)
            report_choice.select_option(label="Profil użytkownika")
            ajax("run user profile AJAX", page.locator(ACTION_SELECTORS["run_report"]), "Rekordy raportu")
            check(page.locator(".flow-report-table tbody tr").count() == 1
                  and "admin" in page.locator(".flow-report-table").inner_text(),
                  "profile report shows its owner's row")
            with page.expect_download(timeout=10_000) as profile_download:
                page.locator(ACTION_SELECTORS["download_report"]).click()
            profile_csv = pathlib.Path(profile_download.value.path()).read_text(encoding="utf-8-sig")
            profile_headers = [header.inner_text().strip() for header in page.locator(".flow-report-table thead th").all()]
            check('"admin"' in profile_csv and "Admin" in profile_csv
                  and f'Notatka,"{note_text}"' in profile_csv and ",".join(profile_headers) in profile_csv
                  and "Notatka" not in profile_headers,
                  "profile CSV matches table headers, owner data and note")
            ajax("return from profile to report selection AJAX", page.locator(ACTION_SELECTORS["back_to_report_list"]),
                 "Run report")
            select_report_owner(page.locator("select").nth(0), "admin — Admin Systemu")
            page.locator("select").nth(1).select_option(label="Raporty użytkownika")
            ajax("run user's reports AJAX", page.locator(ACTION_SELECTORS["run_report"]),
                 "Raporty przypisane użytkownikowi: admin")
            assigned_rows = page.locator(".flow-report-table tbody tr")
            check(assigned_rows.count() == 2 and "Profil użytkownika" in assigned_rows.nth(0).inner_text(),
                  "user report shows only reports assigned to that user")
            with page.expect_download(timeout=10_000) as assigned_download:
                page.locator(ACTION_SELECTORS["download_report"]).click()
            assigned_csv = pathlib.Path(assigned_download.value.path()).read_text(encoding="utf-8-sig")
            assigned_headers = [header.inner_text().strip() for header in page.locator(".flow-report-table thead th").all()]
            check("Profil użytkownika" in assigned_csv and "Raporty użytkownika" in assigned_csv
                  and f'Notatka,"{note_text}"' in assigned_csv
                  and ",".join(assigned_headers) in assigned_csv and "Notatka" not in assigned_headers,
                  "assigned-report CSV matches table headers, rows and note")
            ajax("return from user reports to report selection AJAX", page.locator(ACTION_SELECTORS["back_to_report_list"]),
                 "Run report")
            select_report_owner(page.locator("select").nth(0), "admin — Admin Systemu")
            page.locator("select").nth(1).select_option(label="Profil użytkownika")
            ajax("reopen report from report list AJAX", page.locator(ACTION_SELECTORS["run_report"]), "Raport użytkowników")
            ajax("finish report AJAX", page.locator(ACTION_SELECTORS["finish_report"]), "Użytkownicy")

            page.goto(base_url, wait_until="domcontentloaded")
            open_secondary_flow()
            check(note_text in page.locator("body").inner_text(), "saved note survives new flow in session")
            ajax("report exception AJAX", page.locator(ACTION_SELECTORS["fail_report"]), "Raport niedostępny")
            check_flow_style("report error is styled")
            ajax("return from report error", page.locator(ACTION_SELECTORS["return_from_report_error"]), "Użytkownicy")

            page.goto(base_url, wait_until="domcontentloaded")
            open_secondary_flow()
            ajax("unavailable report skip AJAX", page.locator(ACTION_SELECTORS["skip_report"]),
                 "Użytkownicy")
            page.goto(base_url, wait_until="domcontentloaded")
            open_secondary_flow()
            ajax("cancel report AJAX", page.locator(ACTION_SELECTORS["cancel_report"]), "Użytkownicy")

            goto_coverage()
            status = page.locator('[id="mainForm:coverageConnectionStatus"]')
            ready, pending, failed = (
                status.locator('[id$="_default"]:visible, [id$="_success"]:visible'),
                status.locator('[id$="_start"]'),
                status.locator('[id$="_error"]')
            )
            expect(ready).to_be_visible()
            expect(ready).to_have_text("Gotowy")
            expect(pending).to_be_hidden()
            expect(failed).to_be_hidden()

            held_requests = []

            def hold_status_request(route):
                request = route.request
                fields = parse_qs(request.post_data or "") if request.method == "POST" else {}
                if fields.get("jakarta.faces.source") == ["mainForm:coverageConnectionAction"]:
                    held_requests.append(route)
                else:
                    route.fallback()

            page.route("**/*", hold_status_request)
            status_action = page.get_by_role("link", name="Sprawdź połączenie")
            for fail in (False, True):
                status_action.click()
                expect(pending).to_be_visible()
                expect(pending).to_have_text("Oczekiwanie na odpowiedź")
                expect(ready).to_be_hidden()
                check(len(held_requests) == 1, "connection status follows the intercepted AJAX request")
                request = held_requests.pop()
                if fail:
                    request.abort("connectionreset")
                    expect(failed).to_be_visible()
                    expect(failed).to_have_text("Błąd połączenia")
                else:
                    request.continue_()
                    expect(ready).to_be_visible()
                    expect(ready).to_have_text("Gotowy")
                expect(pending).to_be_hidden()
            check(True, "connection status shows ready, pending and request failure")
            check(not page_errors, "browser has no JavaScript errors", "; ".join(page_errors))
        except Exception as error:
            failures.append("test execution")
            print(f"FAIL test execution: {type(error).__name__}: {error}", file=sys.stderr)
        finally:
            browser.close()

    if failures:
        print(f"FAILED {len(failures)} check(s): {', '.join(failures)}", file=sys.stderr)
        return 1
    print("PASS all PrimeFaces compatibility AJAX checks")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

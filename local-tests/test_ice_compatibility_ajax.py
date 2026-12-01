#!/usr/bin/env python3
"""Browser-test ICEfaces AJAX actions against a running WildFly fixture."""

import argparse
import pathlib
import sys
import uuid
from urllib.parse import parse_qs, urljoin, urlsplit
from compatibility_contract import ACTION_SELECTORS

try:
    from playwright.sync_api import expect, sync_playwright
except ImportError:
    print("Install Playwright and Chromium: python -m pip install playwright && python -m playwright install chromium", file=sys.stderr)
    raise SystemExit(2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://127.0.0.1:8080/ice/")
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

        def select_region(region, value, expected):
            page.evaluate("""() => {
                window.__regionUpdates = 0;
                window.__regionObserver?.disconnect();
                window.__regionObserver = new MutationObserver(() => window.__regionUpdates++);
                window.__regionObserver.observe(document.getElementById('mainForm'),
                    {childList: true, subtree: true, attributes: true, characterData: true});
            }""")
            with page.expect_response(lambda response: response.request.method == "POST"
                                      and "/block/send-receive-updates" in response.url
                                      and parse_qs(response.request.post_data or "").get("ice.event.target") == ["mainForm:coverageRegion"]) as response:
                region.select_option(value)
            check(response.value.status == 200, "region change AJAX")
            page.wait_for_function("() => window.__regionUpdates > 0")
            page.evaluate("() => window.__regionObserver.disconnect()")
            if expected is not None:
                page.wait_for_function("""expected => {
                const city = document.getElementById('mainForm:coverageCity');
                return city && [...city.options].map(option => option.value).join(',') === expected.join(',');
            }""", arg=expected)

        def ajax(label, locator, expected_text=None):
            control_id = locator.get_attribute("id")

            def is_action_response(response):
                if response.request.method != "POST" or "/block/send-receive-updates" not in response.url:
                    return False
                fields = parse_qs(response.request.post_data or "")
                event_targets = fields.get("ice.event.target", [])
                accepted_targets = [control_id]
                if control_id and control_id.endswith(":link"):
                    accepted_targets.append(control_id[:-5] + ":out")
                return any(target in accepted_targets for target in event_targets)

            with page.expect_response(
                is_action_response,
                timeout=10_000,
            ) as response_info:
                locator.click()
            response = response_info.value
            page.wait_for_timeout(150)
            try:
                body = response.text()
            except Exception:
                # Flow end states can navigate to their configured view before Playwright reads the body.
                body = ""
            content_type = response.headers.get("content-type", "")
            visible = page.locator("body").inner_text()
            updates_received = "<updates>" in body or (not body and expected_text is not None
                                                       and expected_text in visible)
            ok = response.status == 200 and "text/xml" in content_type and updates_received
            if expected_text is not None:
                ok = ok and expected_text in visible
            ok = ok and "Conversion Error" not in visible and "Server Internal Error" not in visible
            check(ok, label, f"HTTP {response.status}, {content_type}; {visible[:220]!r}")
            current = urlsplit(page.url)
            check(current.path.rstrip("/") == urlsplit(base_url).path.rstrip("/")
                  and not current.query and not current.fragment,
                  label + " keeps clean application URL", page.url)

        def check_link_style(selector, label):
            link = page.locator(selector).first
            styled = link.count() == 1 and link.evaluate("""e => {
                const s = getComputedStyle(e);
                return s.color === 'rgb(255, 255, 255)' && s.backgroundImage.includes('linear-gradient');
            }""")
            check(styled, label + " has shared button style")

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

        def open_report(label="open report flow"):
            ajax(label, page.locator(ACTION_SELECTORS["open_report"]), "Run report")

        def goto_coverage():
            if page.locator("#mainForm\\:loginField").count():
                return
            ajax("open compatibility panel AJAX", page.locator(ACTION_SELECTORS["open_coverage"]),
                 "Pola formularza")
            check(urlsplit(page.url).path.rstrip("/") == urlsplit(base_url).path.rstrip("/"),
                  "component page stays in the current flow session", page.url)

        try:
            response = page.goto(base_url, wait_until="domcontentloaded")
            page.wait_for_timeout(300)
            check(response.status == 200 and "Zaloguj się" in page.locator("body").inner_text(),
                  "login page loads", f"HTTP {response.status}; {page.url}; {page.locator('body').inner_text()[:220]!r}")

            assets = page.locator("link[href], script[src]").evaluate_all(
                "nodes => nodes.map(n => n.href || n.src).filter(u => u.startsWith(location.origin))"
            )
            for asset in dict.fromkeys(assets):
                asset_response = page.request.get(asset)
                check(asset_response.status == 200, f"asset loads: {asset}")

            check_link_style(ACTION_SELECTORS["login"], "login link")
            page.locator(ACTION_SELECTORS["login_user"]).fill("invalid-user")
            page.locator(ACTION_SELECTORS["login_password"]).fill("wrong-password")
            ajax("invalid login", page.locator(ACTION_SELECTORS["login"]),
                        "Nieprawidłowy login lub hasło.")

            page.locator(ACTION_SELECTORS["login_user"]).fill(args.username)
            page.locator(ACTION_SELECTORS["login_password"]).fill(args.password)
            ajax("valid login", page.locator(ACTION_SELECTORS["login"]), "Użytkownicy")
            check(urlsplit(page.url).path.rstrip("/") == urlsplit(base_url).path.rstrip("/"),
                  "main URL stays at application root", page.url)

            check_navigation_layout()
            check_link_style(ACTION_SELECTORS["open_coverage"], "components link")
            check_link_style(ACTION_SELECTORS["open_report"], "report link")
            check_link_style(ACTION_SELECTORS["edit_user"], "edit link")
            check_link_style(ACTION_SELECTORS["logout"], "logout link")

            ajax("edit user", page.locator(ACTION_SELECTORS["edit_user"]).first, "Edycja użytkownika")
            ajax("cancel edit", page.locator(ACTION_SELECTORS["cancel_user_edit"]), "Użytkownicy")
            ajax("reopen edit", page.locator(ACTION_SELECTORS["edit_user"]).first, "Edycja użytkownika")
            page.locator(ACTION_SELECTORS["edit_user_password"]).fill(args.password)
            ajax("save user", page.locator(ACTION_SELECTORS["save_user"]), "Użytkownicy")
            ajax("logout", page.locator(ACTION_SELECTORS["logout"]), "Zaloguj się")

            page.locator(ACTION_SELECTORS["login_user"]).fill(args.username)
            page.locator(ACTION_SELECTORS["login_password"]).fill(args.password)
            ajax("login after logout", page.locator(ACTION_SELECTORS["login"]), "Użytkownicy")
            page.reload(wait_until="domcontentloaded")
            check("Użytkownicy" in page.locator("body").inner_text(), "authenticated refresh keeps session")

            goto_coverage()
            page.wait_for_timeout(250)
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
                                          and "/block/send-receive-updates" in response.url) as menu_response:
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
                ("text input", '[id="mainForm:loginField"]'),
                ("secret input", '[id="mainForm:passwordField"]'),
                ("select menu", '[id="mainForm:roleField"]'),
                ("multi-select", "select[multiple]"),
                ("radio group", 'input[type="radio"]'),
                ("file upload frame", 'iframe[id="mainForm:fileField:uploadFrame"]'),
                ("rich text editor", 'iframe[id="mainForm:richTextField___Frame"]'),
                ("calendar", "table.iceSelInpDate"),
                ("suggestion input", '[id="mainForm:suggestionField"]'),
                ("menu bar", ".iceMnuBar"),
                ("context menu", ".iceMnuPopVrt"),
                ("tab set", "table.icePnlTbSet"),
                ("data table", "table.iceDatTbl"),
                ("progress indicator", "table.iceOutProg"),
                ("confirmation panel", ".icePnlCnf"),
                ("popup", ".icePnlPop"),
                ("tooltip", ".icePnlTlTip"),
                ("divider", ".icePnlDvr"),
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
                        for row in page.locator("table.iceDatTbl tr[class*='iceDatTblRow']").all()]

            logins_before_sort = table_logins()
            ajax("sort table by first name AJAX",
                 page.locator("table.iceDatTbl a.iceCmdSrtHdr span").filter(has_text="Imię").first)
            sorted_logins = table_logins()
            active_sort = page.locator("table.iceDatTbl a.iceCmdSrtHdr").filter(has_text="Imię")
            has_sort_arrow = active_sort.locator(".iceCmdSrtHdrAsc, .iceCmdSrtHdrDesc").count() > 0
            check(len(logins_before_sort) == 2 and len(sorted_logins) == 2 and has_sort_arrow,
                  "table sorts rows by first name", repr(sorted_logins))

            selector_rows = page.locator("table.iceDatTbl tr[class*='iceDatTblRow']")
            feedback = page.locator('[id$="coverageSelectionFeedbackText"]')
            check(feedback.inner_text().strip() == "Nie wybrano wiersza",
                  "empty selection is shown below the ICEfaces table", feedback.inner_text())
            selected_row = selector_rows.nth(0)
            selected_login = selected_row.locator("td").nth(0).inner_text().strip()
            selected_class_before = selected_row.get_attribute("class")
            with page.expect_response(lambda response: response.request.method == "POST"
                                      and "/block/send-receive-updates" in response.url) as selection_response:
                selected_row.click()
            selected_class_after = selected_row.get_attribute("class")
            check(selection_response.value.status == 200 and selected_class_after != selected_class_before,
                  "rowSelector selects the clicked row in single-selection mode",
                  repr({"before": selected_class_before, "after": selected_class_after}))
            check(feedback.inner_text().strip() == "Wybrano wiersz: " + selected_login,
                  "ICE selection immediately replaces the empty-selection outputText", feedback.inner_text())
            check(page.locator('[id="mainForm:requiredField"]').input_value() == "", "required field remains empty during table actions")
            first_page = sorted_logins
            paginator = page.locator('[id="mainForm:coveragePaginator"]')
            ajax("next table page AJAX", paginator.get_by_text("Następna", exact=True))
            second_page = table_logins()
            check(first_page + second_page == ["admin", "bob", "alice"],
                  "table sorts all rows by first name across pages", repr(first_page + second_page))
            ajax("previous table page AJAX", paginator.get_by_text("Poprzednia", exact=True))

            page.locator(ACTION_SELECTORS["coverage_login_filter"]).fill("alice")
            ajax("filter table AJAX", page.locator(ACTION_SELECTORS["coverage_filter"]))
            check(table_logins() == ["alice"], "table filter keeps matching user")
            check(feedback.inner_text().strip()
                  == "Wybrano wiersz: " + selected_login,
                  "selection outputText reads the selected row from the bean",
                  feedback.inner_text())
            ajax("clear login filter", page.locator(ACTION_SELECTORS["coverage_clear_filter"]))
            expected_login = table_logins()[0]
            first_name = page.locator("table.iceDatTbl tr[class*='iceDatTblRow'] td").nth(1).inner_text().strip()
            page.locator(ACTION_SELECTORS["coverage_first_name_filter"]).fill(first_name)
            ajax("filter table by first name", page.locator(ACTION_SELECTORS["coverage_filter"]))
            check(table_logins() == [expected_login], "first-name column filter returns matching user", repr(table_logins()))
            ajax("clear first-name filter", page.locator(ACTION_SELECTORS["coverage_clear_filter"]))
            expected_login = table_logins()[0]
            last_name = page.locator("table.iceDatTbl tr[class*='iceDatTblRow'] td").nth(2).inner_text().strip()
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
            check("Value is required." in page.locator("body").inner_text()
                  and "Pole zostało poprawnie sprawdzone." not in page.locator("body").inner_text(),
                  "empty required field prevents action")
            message = page.get_by_text("Value is required.", exact=False).last
            check(message.evaluate("el => getComputedStyle(el).color") == "rgb(191, 80, 96)",
                  "validation message is red in compatibility panel")
            row_after_validation = page.locator("table.iceDatTbl tr[class*='iceDatTblRow']").nth(0)
            row_class_before_validation_click = row_after_validation.get_attribute("class")
            with page.expect_response(lambda response: response.request.method == "POST"
                                      and "/block/send-receive-updates" in response.url) as row_after_validation_response:
                row_after_validation.click()
            check(row_after_validation_response.value.status == 200
                  and row_after_validation.get_attribute("class") != row_class_before_validation_click,
                  "rowSelector remains usable after required validation error",
                  repr({"before": row_class_before_validation_click,
                        "after": row_after_validation.get_attribute("class")}))
            region = page.locator('[id="mainForm:coverageRegion"]')
            city = page.locator('[id="mainForm:coverageCity"]')
            select_region(region, "south", ["krakow", "wroclaw"])
            check(city.locator("option").evaluate_all("items => items.map(item => item.value)") == ["krakow", "wroclaw"]
                  and city.input_value() == "krakow",
                  "dependent city updates after required validation error")
            page.locator(ACTION_SELECTORS["coverage_login_filter"]).fill("alice")
            ajax("filter with validation error", page.locator(ACTION_SELECTORS["coverage_filter"]))
            check(table_logins() == ["alice"], "table filtering works after validation error")
            ajax("clear filter with validation error", page.locator(ACTION_SELECTORS["coverage_clear_filter"]))
            check(len(table_logins()) == 2, "clearing filters works after validation error")
            first_page_after_error = table_logins()
            ajax("paginate with validation error", paginator.get_by_text("Następna", exact=True))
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

            select_region(region, "north", ["gdansk", "torun"])
            number = page.locator('[id="mainForm:coverageNumber"]')
            number.fill("99")
            page.locator('[id="mainForm:roleField"]').select_option("user")
            ajax("partial submit with invalid unrelated field", page.locator('[id="mainForm:roleField"]'))
            page.wait_for_timeout(300)
            check(number.input_value() == "99" and "Wybrana rola: admin" in page.locator('[id="mainForm:roleStatus"]').inner_text(),
                  "invalid unrelated field blocks partial submit as in ICEfaces")
            region = page.locator('[id="mainForm:coverageRegion"]')
            city = page.locator('[id="mainForm:coverageCity"]')
            select_region(region, "south", None)
            check(number.input_value() == "99"
                  and city.locator("option").evaluate_all("items => items.map(item => item.value)") == ["gdansk", "torun"]
                  and city.input_value() == "gdansk"
                  and "INVOKE_APPLICATION" in page.locator('[id="mainForm:coverageSelectPhase"]').inner_text(),
                  "invalid number prevents dependent city update",
                  f"region={region.input_value()!r}; city={city.input_value()!r}; options={city.locator('option').evaluate_all('items => items.map(item => item.value)')!r}; phase={page.locator('[id=\"mainForm:coverageSelectPhase\"]').inner_text()!r}; messages={page.locator('body').inner_text()[-250:]!r}")
            number.fill("5")

            page.locator('[id="mainForm:loginField"]').fill("coverage-test")
            page.locator('[id="mainForm:passwordField"]').fill("coverage-secret")
            page.locator('[id="mainForm:requiredField"]').fill("wymagane")
            page.locator('[id="mainForm:roleField"]').select_option("user")
            ajax("select role AJAX", page.locator('[id="mainForm:roleField"]'))
            page.wait_for_function("document.querySelector('[id=\"mainForm:roleStatus\"]')?.textContent.includes('user')")
            check(page.locator('[id="mainForm:roleField"]').input_value() == "user"
                  and "Wybrana rola: user" in page.locator('[id="mainForm:roleStatus"]').inner_text(),
                  "role selection refreshes dependent output")
            region = page.locator('[id="mainForm:coverageRegion"]')
            city = page.locator('[id="mainForm:coverageCity"]')
            for value, expected in (("south", ["krakow", "wroclaw"]), ("north", ["gdansk", "torun"])):
                region.select_option(value)
                ajax("region change AJAX", region)
                check(city.locator("option").evaluate_all("items => items.map(item => item.value)") == expected
                      and city.input_value() == expected[0]
                      and "INVOKE_APPLICATION" in page.locator('[id="mainForm:coverageSelectPhase"]').inner_text(),
                      "region listener refreshes dependent city in invoke application", value)

            role_checks = page.locator('.compatibility-choice input[type="checkbox"]')
            role_checks.nth(0).check()
            role_checks.nth(1).check()
            page.locator('input[type="radio"][value="admin"]').check()
            page.locator('[id="mainForm:suggestionField"]').fill("")
            check(role_checks.count() == 2 and all(role_checks.nth(i).is_checked() for i in range(2))
                  and page.locator('input[type="radio"][value="admin"]').is_checked(),
                  "form controls accept selections",
                  f"checkboxes={role_checks.count()} checked="
                  f"{[role_checks.nth(i).is_checked() for i in range(role_checks.count())]}, "
                  f"radio={page.locator('input[type=\"radio\"][value=\"admin\"]').is_checked()}")

            suggestion = page.locator('[id="mainForm:suggestionField"]')
            suggestion.click()
            suggestion.press_sequentially("adm", delay=100)
            suggestion_rows = page.locator("#mainForm\\:suggestionField_div .iceSelInpTxtRow")
            suggestion_rows.first.wait_for(state="visible")
            check(suggestion_rows.all_inner_texts() == ["admin", "administrator"],
                  "autocomplete filters matching suggestions")
            suggestion_rows.nth(1).click()
            check(suggestion.input_value() == "administrator", "autocomplete selects a suggestion")

            upload_frame = page.frame(name="mainForm:fileField:uploadFrame")
            upload_name = "icefaces-upload-" + uuid.uuid4().hex + ".txt"
            upload_frame.locator('input[type="file"]').set_input_files({
                "name": upload_name,
                "mimeType": "text/plain",
                "buffer": b"ICEfaces upload component check",
            })
            with page.expect_response(
                lambda response: response.request.method == "POST" and response.url.endswith("/uploadHtml"),
                timeout=10_000,
            ) as upload_response:
                upload_frame.locator('input[type="submit"]').click()
            check(upload_response.value.status == 200, "file upload accepts a file",
                  f"HTTP {upload_response.value.status}")

            editor = next(frame for frame in page.frames
                          if frame.parent_frame and "fckeditor.html" in frame.parent_frame.url
                          and frame.evaluate("() => document.designMode") == "on")
            editor.locator("body").click()
            page.keyboard.type("Editor test")
            check("Editor test" in editor.locator("body").inner_text(), "rich text editor accepts text")

            original_date = page.locator('[id="mainForm:dateField"]').input_value()
            page.locator('a[id^="mainForm:dateField_c_"]').filter(has_text="15").first.click()
            page.wait_for_timeout(150)
            check(page.locator('[id="mainForm:dateField"]').input_value() != original_date,
                  "calendar selects a date")
            tabs = page.locator("a.icePnlTbLblLnk")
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

            page.locator(ACTION_SELECTORS["coverage_confirm"]).click()
            confirmation = page.locator(".icePnlCnf")
            check(confirmation.is_visible(), "confirmation opens")
            page.locator('input[id$="-cancel"]').click()
            page.wait_for_timeout(100)
            check(not confirmation.is_visible(), "confirmation cancel closes")
            page.locator(ACTION_SELECTORS["coverage_confirm"]).click()
            page.wait_for_timeout(100)
            page.locator('input[id$="-accept"]').click()
            page.wait_for_timeout(100)
            check(not confirmation.is_visible(), "confirmation accept closes")

            ajax("open popup AJAX", page.locator(ACTION_SELECTORS["coverage_popup_open"]), "Przykładowe okno ICEfaces")
            ajax("close popup AJAX", page.locator(ACTION_SELECTORS["coverage_popup_close"]))
            stack_summary = page.locator('[id$=":coverageStackSummary"]')
            stack_details = page.locator('[id$=":coverageStackDetails"]')
            expect(stack_summary).to_be_visible()
            expect(stack_details).to_be_hidden()
            ajax("panelStack opens despite required field in hidden panel",
                 page.get_by_role("link", name="Otwórz szczegóły stosu"), "Szczegóły stosu")
            expect(stack_details).to_be_visible()
            expect(stack_summary).to_be_hidden()
            close_stack = page.get_by_role("link", name="Wróć do podsumowania stosu")
            ajax("panelStack validates required field in active panel", close_stack, '"coverageStackNote": Value is required.')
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
            check("Informacje o użytkowniku" in page.locator(".icePnlTlTip").inner_text(),
                  "tooltip appears on hover")
            page.mouse.move(5, 5)
            page.wait_for_timeout(150)
            check(not page.locator(".icePnlTlTip").is_visible(), "tooltip hides on mouseout")

            context_target = page.locator(".compatibility-context-target")
            context_target.click(button="right")
            context_menu = page.locator(".iceMnuPopVrtTopSubMenu")
            check(context_menu.is_visible(), "context menu opens on right-click")
            page.locator(ACTION_SELECTORS["coverage_context_close"]).click()
            page.wait_for_timeout(100)
            check(not context_menu.is_visible(), "context menu closes")
            context_target.click(button="right")
            ajax("context menu link returns to users AJAX",
                 page.locator(ACTION_SELECTORS["coverage_context_return"]), "Użytkownicy")
            goto_coverage()

            divider = page.locator(".icePnlDvrSpt")
            divider.scroll_into_view_if_needed()
            divider_box = divider.bounding_box()
            first_pane = page.locator(".compatibility-dividerFst")
            original_width = first_pane.evaluate("element => element.style.width")
            page.mouse.move(divider_box["x"] + divider_box["width"] / 2,
                            divider_box["y"] + divider_box["height"] / 2)
            page.mouse.down()
            page.mouse.move(divider_box["x"] + 70, divider_box["y"] + divider_box["height"] / 2, steps=6)
            page.mouse.up()
            check(first_pane.evaluate("element => element.style.width") != original_width,
                  "divider can be resized")

            ajax("menu link returns to users AJAX",
                 page.locator(ACTION_SELECTORS["coverage_menu_return"]), "Użytkownicy")
            goto_coverage()
            ajax("coverage back link returns to users AJAX",
                 page.locator(ACTION_SELECTORS["coverage_back"]), "Użytkownicy")

            open_report()
            check_flow_style("report flow is styled")
            check_link_style(ACTION_SELECTORS["run_report"], "run report link")
            check_link_style(ACTION_SELECTORS["save_note"], "save note link")

            owner_choice = page.locator('select[id$=":reportOwner"]')
            for login in ("alice", "bob", "admin", "alice", "admin"):
                option = owner_choice.locator("option").filter(has_text=login).first
                owner_choice.select_option(value=option.get_attribute("value"))
                page.wait_for_function("login => [...document.querySelectorAll('.flow-status')].some(e => e.textContent.trim() === 'Właściciel: ' + login)", arg=login)
                check(page.locator(".flow-status").filter(has_text="Właściciel: " + login).count() == 1,
                      "ICE owner label updates to " + login)

            note_text = "Notatka zapisana przez flow"
            page.locator('textarea[id$=":noteDraft"]').fill(note_text)
            ajax("save note through flow", page.locator(ACTION_SELECTORS["save_note"]), note_text)
            check(note_text in page.locator("body").inner_text(), "saved note remains after flow action")
            unsaved_note = "Niezapisana zmiana notatki"
            page.locator('textarea[id$=":noteDraft"]').fill(unsaved_note)

            ajax("run report", page.locator(ACTION_SELECTORS["run_report"]), "Raport użytkowników")
            check_flow_style("report result is styled")
            check_link_style(ACTION_SELECTORS["download_report"], "download report link")
            check_link_style(ACTION_SELECTORS["finish_report"], "finish report link")
            report_rows = page.locator(".flow-report-table tbody tr")
            report_text = page.locator(".flow-report-table").inner_text()
            check(report_rows.count() > 0 and "admin" in report_text,
                  "report displays database users", repr(report_text[:300]))
            check(note_text in page.locator("body").inner_text(), "report displays saved note")
            check(unsaved_note not in page.locator("body").inner_text(),
                  "running report does not save note draft")
            with page.expect_download(timeout=10_000) as report_download:
                page.locator(ACTION_SELECTORS["download_report"]).click()
            download = report_download.value
            csv_content = pathlib.Path(download.path()).read_text(encoding="utf-8-sig")
            check(download.suggested_filename == "raport-uzytkownikow.csv", "ICEfaces report download has filename")
            check('"admin"' in csv_content and "Admin" in csv_content, "downloaded CSV contains report data")
            check(f'Notatka,"{note_text}"' in csv_content and unsaved_note not in csv_content,
                  "downloaded CSV contains saved note instead of draft")
            ajax("return to report selection", page.locator(ACTION_SELECTORS["back_to_report_list"]), "Run report")
            check("Dostępne raporty" in page.locator("body").inner_text()
                  and "admin" in page.locator("body").inner_text().lower(),
                  "report selection returns with database entries and owner")
            owner_choice = page.locator('select[id$=":reportOwner"]')
            owner_choice.select_option(label="admin — Admin Systemu")
            report_choice = page.locator('select[id$=":reportChoice"]')
            report_choice.select_option(label="Profil użytkownika")
            ajax("run user profile", page.locator(ACTION_SELECTORS["run_report"]), "Rekordy raportu")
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
            ajax("return from profile to report selection", page.locator(ACTION_SELECTORS["back_to_report_list"]), "Run report")
            page.locator('select[id$=":reportOwner"]').select_option(label="admin — Admin Systemu")
            report_choice = page.locator('select[id$=":reportChoice"]')
            report_choice.select_option(label="Raporty użytkownika")
            ajax("run user's reports", page.locator(ACTION_SELECTORS["run_report"]), "Raporty przypisane użytkownikowi: admin")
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
            ajax("return from user reports to report selection", page.locator(ACTION_SELECTORS["back_to_report_list"]), "Run report")
            page.locator('select[id$=":reportOwner"]').select_option(label="admin — Admin Systemu")
            page.locator('select[id$=":reportChoice"]').select_option(label="Profil użytkownika")
            ajax("reopen report from report list", page.locator(ACTION_SELECTORS["run_report"]), "Raport użytkowników")
            ajax("finish report", page.locator(ACTION_SELECTORS["finish_report"]),
                        "Użytkownicy")
            page.goto(base_url, wait_until="domcontentloaded")
            open_report("reopen report flow")
            reopened_text = page.locator("body").inner_text()
            check(note_text in reopened_text, "saved note survives a new flow execution in session")
            ajax("report exception", page.locator(ACTION_SELECTORS["fail_report"]),
                        "Raport niedostępny")
            check_flow_style("report error is styled")
            ajax("return from report error", page.locator(ACTION_SELECTORS["return_from_report_error"]),
                        "Użytkownicy")
            page.goto(base_url, wait_until="domcontentloaded")
            open_report("open flow for unavailable report branch")
            ajax("unavailable report decision returns to users",
                        page.locator(ACTION_SELECTORS["skip_report"]), "Użytkownicy")
            page.goto(base_url, wait_until="domcontentloaded")
            open_report("open flow for cancel branch")
            ajax("cancel report returns to users", page.locator(ACTION_SELECTORS["cancel_report"]),
                        "Użytkownicy")

            goto_coverage()
            status = page.locator('[id="mainForm:coverageConnectionStatus"]')
            ready, pending, failed = (
                status.locator('[id$=":connection-idle"]'),
                status.locator('[id$=":connection-working"]'),
                status.locator('[id$=":connection-lost"]')
            )
            expect(ready).to_be_visible()
            expect(ready).to_have_text("Gotowy")
            expect(pending).to_be_hidden()
            expect(failed).to_be_hidden()

            held_requests = []

            def hold_status_request(route):
                request = route.request
                fields = parse_qs(request.post_data or "") if request.method == "POST" else {}
                if fields.get("ice.event.target") == ["mainForm:coverageConnectionAction"]:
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
    print("PASS all ICEfaces AJAX checks")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

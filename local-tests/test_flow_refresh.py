#!/usr/bin/env python3
"""Check that reloading the application root restores the current report and component views."""
import argparse
from urllib.parse import urlsplit
from playwright.sync_api import sync_playwright
from compatibility_contract import ACTION_SELECTORS as S

DEFAULT_URLS = (
    'http://127.0.0.1:8080/ice/',
    'http://127.0.0.1:8180/prime/',
)


def check_flow_refresh(browser, url):
    base = url.rstrip('/') + '/'
    context = browser.new_context()
    page = context.new_page()
    page.set_default_timeout(10000)
    try:
        def reload_view(selector, label):
            page.reload(wait_until='domcontentloaded')
            page.locator(selector).first.wait_for(state='visible')
            current, expected = urlsplit(page.url), urlsplit(base)
            assert current.path.rstrip('/') == expected.path.rstrip('/') and not current.query and not current.fragment, page.url
            print('PASS ' + label, flush=True)

        page.goto(base, wait_until='domcontentloaded')
        page.locator(S['login_user']).fill('admin')
        page.locator(S['login_password']).fill('admin')
        page.locator(S['login']).click()
        page.locator(S['open_report']).wait_for()
        page.locator(S['open_coverage']).click()
        page.locator(S['coverage_back']).wait_for()
        reload_view(S['coverage_back'], 'component view survives refresh')
        page.locator(S['coverage_back']).click()
        page.locator(S['open_report']).wait_for()
        page.locator(S['open_report']).click()
        page.locator(S['save_note']).wait_for()
        page.locator('textarea[id$=":noteDraft"]').fill('Notatka po odświeżeniu')
        page.locator(S['save_note']).click()
        page.get_by_text('Notatka zapisana: Notatka po odświeżeniu', exact=True).wait_for()
        # Both tabs share the Web Flow key stored in the HTTP session. Opening
        # the second tab at the application root must restore that report flow.
        second_tab = page.context.new_page()
        second_tab.set_default_timeout(10000)
        second_tab.goto(base, wait_until='domcontentloaded')
        second_tab.locator(S['run_report']).wait_for(state='visible')
        current, expected = urlsplit(second_tab.url), urlsplit(base)
        assert current.path.rstrip('/') == expected.path.rstrip('/') and not current.query and not current.fragment, second_tab.url
        print('PASS second tab restores session report flow', flush=True)
        second_tab.close()
        reload_view(S['run_report'], 'report form survives refresh')
        assert 'Notatka po odświeżeniu' in page.locator('body').inner_text()
        page.locator(S['run_report']).click()
        page.locator(S['finish_report']).wait_for()
        reload_view(S['finish_report'], 'report result survives refresh')
        assert 'admin' in page.locator('.flow-report-table').inner_text()
        assert 'Notatka po odświeżeniu' in page.locator('body').inner_text()
        page.locator(S['finish_report']).click()
        page.locator(S['open_report']).wait_for()
        page.locator(S['open_report']).click()
        page.locator(S['fail_report']).wait_for()
        page.locator(S['fail_report']).click()
        page.locator(S['return_from_report_error']).wait_for()
        reload_view(S['return_from_report_error'], 'report error survives refresh')
        page.locator(S['return_from_report_error']).click()
        page.locator(S['open_report']).wait_for()
        print('PASS flow actions after refresh', flush=True)
    finally:
        context.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--url', action='append', dest='urls',
                        help='Test only this URL; may be repeated. Defaults to both local deployments.')
    args = parser.parse_args()
    urls = args.urls or DEFAULT_URLS
    failures = []
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        try:
            for url in urls:
                print(f'== Flow refresh: {url} ==', flush=True)
                try:
                    check_flow_refresh(browser, url)
                except Exception as error:
                    failures.append(url)
                    print(f'FAIL flow refresh at {url}: {type(error).__name__}: {error}', flush=True)
        finally:
            browser.close()
    if failures:
        raise SystemExit(1)
    print('PASS flow refresh for all configured URLs', flush=True)


if __name__ == '__main__':
    main()

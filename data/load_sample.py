#!/usr/bin/env python3
"""Sample General Ledger data for company MAIN: cost centres, periods and journals in every state.

Everything goes through the services as the dev users (password = user name), so the real rules apply. Along the way
it also tries things that must be refused. Run once, on a database with the chart of accounts and no journals.
Posted journals cannot be removed: to start again, restore a backup.
"""
import json
import sys
import urllib.error
import urllib.request
import uuid

BASE = "http://127.0.0.1:8400/api"
SETUP = "/s/ledgersetup/companies/MAIN"
TOKENS = {}
CHECKS = []


def send(method, address, body=None, user=None):
    headers = {"Content-Type": "application/json", "X-Request-Key": str(uuid.uuid4())}
    if user:
        headers["Authorization"] = "Bearer " + TOKENS[user]
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(BASE + address, data, headers, method=method)
    try:
        with urllib.request.urlopen(request) as answer:
            return answer.status, json.load(answer)
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read() or b"{}")


def ok(method, address, body=None, user=None):
    status, answer = send(method, address, body, user)
    if status != 200:
        sys.exit(f"{method} {address} as {user}: {status} {answer.get('message', answer)}")
    return answer


def refused(what, method, address, body=None, user=None, expected=409):
    status, answer = send(method, address, body, user)
    CHECKS.append((status == expected, what, status, answer.get("message", "")))
    if status == 200:
        sys.exit(f"NOT refused: {what}")


def setup(method, address, body=None):
    return ok(method, SETUP + address, body, "kristianto")


def line(account, debit=0, credit=0, centre=None):
    return {"account": account, "debit": debit, "credit": credit, "costCentre": centre}


def pair(debit, credit, amount, centre=None):
    return [line(debit, debit=amount, centre=centre), line(credit, credit=amount)]


def draft(date, description, lines):
    return ok("POST", "/s/journal/journals", {"company": "MAIN", "date": date, "description": description,
                                      "lines": lines}, "accountant")["id"]


def act(journal, action, user, body=None):
    return ok("POST", f"/s/journal/journals/{journal}/{action}", body or {}, user)


def post(date, description, lines):
    journal = draft(date, description, lines)
    act(journal, "submit", "accountant")
    if act(journal, "approve", "approver")["status"] == "awaiting_second":
        act(journal, "approve", "kristianto")
    return journal


def main():
    for user in ("kristianto", "accountant", "approver"):
        TOKENS[user] = ok("POST", "/auth/login", {"username": user, "password": user})["token"]
    if ok("GET", "/s/journal/journals?company=MAIN", user="accountant"):
        sys.exit("there are journals already; nothing done")

    for code, name in [("ADM", "Administration"), ("SLS", "Sales"), ("WHS", "Warehouse"), ("MKT", "Marketing"),
                       ("OLD", "Closed branch")]:
        setup("POST", "/cost-centres", {"code": code, "name": name})
    refused("a cost centre code used twice (AC-36)", "POST", SETUP + "/cost-centres",
            {"code": "ADM", "name": "x"}, "kristianto")
    setup("POST", "/cost-centres/OLD/deactivate", {"reason": "Sample data: branch closed"})
    refused("a line with an inactive cost centre (AC-37)", "POST", "/s/journal/journals",
            {"company": "MAIN", "date": "2026-01-05", "description": "x", "lines": pair("5600", "1120", 1, "OLD")}, "accountant")

    refused("a period after a gap is checked once one exists: month 13", "POST",
            SETUP + "/periods/2026/13/open", {}, "kristianto", 400)
    setup("POST", "/periods/2026/1/open")
    refused("March opened while January is the latest (AC-21)", "POST", SETUP + "/periods/2026/3/open",
            {}, "kristianto")
    for month in range(2, 12):
        setup("POST", f"/periods/2026/{month}/open")

    refused("posting to an account that has accounts under it", "POST", "/s/journal/journals",
            {"company": "MAIN", "date": "2026-01-05", "description": "x", "lines": pair("1100", "3100", 1)}, "accountant")

    post("2026-01-02", "Share capital paid in", pair("1120", "3100", 2_000_000_000))
    post("2026-01-06", "Bank loan received", pair("1120", "2400", 600_000_000))
    post("2026-01-09", "Warehouse equipment and delivery van", pair("1510", "1120", 360_000_000))
    post("2026-01-12", "Petty cash float", pair("1110", "1120", 10_000_000))

    sales = [420, 455, 510, 480, 560, 610, 590, 640, 700, 735]  # millions, January to October
    owed_by_customers = owed_to_suppliers = 0
    last_sale = None
    for month, millions in enumerate(sales, start=1):
        day = lambda d: f"2026-{month:02d}-{d:02d}"
        sold = millions * 1_000_000
        cost = sold * 62 // 100
        bought = sold * 65 // 100
        input_vat, output_vat = bought * 11 // 100, sold * 11 // 100
        post(day(3), f"Goods bought, month {month}", [
            line("1400", debit=bought, centre="WHS"), line("1320", debit=input_vat),
            line("2100", credit=bought + input_vat)])
        if owed_to_suppliers:
            post(day(8), f"Suppliers paid for month {month - 1}", pair("2100", "1120", owed_to_suppliers))
        if owed_by_customers:
            post(day(12), f"Customers paid for month {month - 1}", pair("1120", "1200", owed_by_customers))
        last_sale = post(day(20), f"Sales, month {month}", [
            line("1200", debit=sold + output_vat), line("4100", credit=sold, centre="SLS"),
            line("2210", credit=output_vat)])
        post(day(21), f"Cost of goods sold, month {month}", pair("5100", "1400", cost, "WHS"))
        post(day(25), f"Salaries, month {month}", [
            line("5200", debit=45_000_000, centre="ADM"), line("5200", debit=38_000_000, centre="SLS"),
            line("5200", debit=27_000_000, centre="WHS"), line("1120", credit=110_000_000)])
        post(day(26), f"Rent and utilities, month {month}", pair("5300", "1120", 32_000_000, "ADM"))
        post(day(27), f"Marketing, month {month}", pair("5500", "1120", sold * 3 // 100, "MKT"))
        post(day(28), f"Depreciation, month {month}", pair("5700", "1590", 6_000_000, "WHS"))
        owed_by_customers, owed_to_suppliers = sold + output_vat, bought + input_vat

    refused("February closed before January (RULE-16)", "POST", SETUP + "/periods/2026/2/close", {},
            "kristianto")
    for month in range(1, 10):
        setup("POST", f"/periods/2026/{month}/close")

    # One journal waiting in October, so October cannot close.
    waiting = draft("2026-10-31", "October accrued electricity", pair("5300", "2300", 14_500_000, "ADM"))
    act(waiting, "submit", "accountant")
    refused("October closed with a journal awaiting approval (AC-22)", "POST",
            SETUP + "/periods/2026/10/close", {}, "kristianto")
    refused("August reopened while September is closed too (AC-23)", "POST",
            SETUP + "/periods/2026/8/reopen", {"reason": "x"}, "kristianto")
    setup("POST", "/periods/2026/9/reopen", {"reason": "Sample data: a late September correction"})
    setup("POST", "/periods/2026/9/close")

    closed = draft("2026-09-30", "Late September bank charge", pair("5800", "1120", 250_000, "ADM"))
    refused("submission into a closed period (AC-41)", "POST", f"/s/journal/journals/{closed}/submit", {},
            "accountant")

    # November: journals in every state.
    post("2026-11-03", "Goods bought, November", [
        line("1400", debit=470_000_000, centre="WHS"), line("1320", debit=51_700_000),
        line("2100", credit=521_700_000)])
    post("2026-11-09", "Customers paid for October", pair("1120", "1200", owed_by_customers))

    reversal = act(last_sale, "reverse", "accountant",
                   {"date": "2026-11-10", "description": "Reversal of October sales", "reason": "Wrong amount"})["id"]
    act(reversal, "submit", "accountant")
    if act(reversal, "approve", "approver")["status"] == "awaiting_second":
        act(reversal, "approve", "kristianto")
    post("2026-11-11", "October sales, corrected", [
        line("1200", debit=799_200_000), line("4100", credit=720_000_000, centre="SLS"),
        line("2210", credit=79_200_000)])

    first = draft("2026-11-24", "November salaries", pair("5200", "1120", 112_000_000, "ADM"))
    act(first, "submit", "accountant")

    second = draft("2026-11-25", "Payment to main supplier", pair("2100", "1120", 521_700_000))
    act(second, "submit", "accountant")
    act(second, "approve", "approver")
    refused("the second approval given by the approver", "POST", f"/s/journal/journals/{second}/approve", {},
            "approver", 403)

    rejected = draft("2026-11-18", "Office chairs", pair("5600", "1120", 18_750_000, "ADM"))
    act(rejected, "submit", "accountant")
    act(rejected, "reject", "approver", {"reason": "Attach the supplier invoice"})

    withdrawn = draft("2026-11-19", "Freight to Surabaya", pair("5400", "1120", 9_300_000, "WHS"))
    act(withdrawn, "submit", "accountant")
    act(withdrawn, "withdraw", "accountant", {"reason": "Amount to be confirmed"})

    draft("2026-11-26", "Year-end promotion deposit", pair("5500", "1120", 25_000_000, "MKT"))
    draft("2026-11-27", "Unbalanced entry still being prepared",
          [line("5900", debit=1_000_000), line("1110", credit=900_000)])
    removed = draft("2026-11-17", "Entered twice by mistake", pair("5600", "1110", 450_000, "ADM"))
    act(removed, "remove", "accountant", {"reason": "Duplicate"})

    # Rules on accounts that now have entries. All must be refused, so nothing changes.
    version = {a["code"]: a["row_version"] for a in ok("GET", SETUP + "/accounts", user="kristianto")}
    refused("type of an account with posted lines (AC-19)", "PUT", SETUP + "/accounts/1120",
            {"rowVersion": version["1120"], "type": "liability"}, "kristianto")
    refused("an account put under one with posted lines (RULE-09)", "POST", SETUP + "/accounts",
            {"code": "1121", "name": "x", "type": "asset", "parent": "1120"}, "kristianto")
    refused("deactivating an account with a balance (AC-20)", "POST", SETUP + "/accounts/1120/deactivate",
            {"reason": "x"}, "kristianto")
    refused("deactivating an account a draft uses (RULE-13)", "POST", SETUP + "/accounts/5900/deactivate",
            {"reason": "x"}, "kristianto")
    refused("deactivating an account with active accounts under it", "POST",
            SETUP + "/accounts/1100/deactivate", {"reason": "x"}, "kristianto")

    for user in TOKENS:
        ok("POST", "/auth/logout", {}, user)
    for passed, what, status, message in CHECKS:
        print(f"{'ok  ' if passed else 'FAIL'} {status} {what}: {message}")


if __name__ == "__main__":
    main()

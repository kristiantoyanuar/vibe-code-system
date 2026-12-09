#!/usr/bin/env python3
"""Load data/chart-of-accounts.csv through the ledgersetup service, signed in as a finance manager.

Run in your own terminal: it asks for the password. They go into company MAIN. Accounts already there are left alone, so it can be run again.
"""
import csv
import getpass
import json
import pathlib
import sys
import urllib.error
import urllib.request

BASE = "http://127.0.0.1:8400/api"
ACCOUNTS = "/s/ledgersetup/companies/MAIN/accounts"
CHART = pathlib.Path(__file__).with_name("chart-of-accounts.csv")


def call(address, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = None if body is None else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(BASE + address, data, headers)) as answer:
            return json.load(answer)
    except urllib.error.HTTPError as error:
        text = error.read().decode(errors="replace")
        try:
            text = json.loads(text).get("message", text)
        except ValueError:
            pass
        sys.exit(f"{address}: {error.code} {text}")


def main():
    username = input("User [kristianto]: ").strip() or "kristianto"
    password = getpass.getpass("Password (the temporary one the first time): ")
    signed_in = call("/auth/login", {"username": username, "password": password})
    token = signed_in["token"]

    if signed_in["mustChangePassword"]:
        new = getpass.getpass("Choose your own password (10 characters or more): ")
        if getpass.getpass("Again: ") != new:
            sys.exit("the two passwords differ")
        call("/auth/password", {"currentPassword": password, "newPassword": new}, token)
        print("Password changed.")

    with CHART.open(newline="") as file:
        rows = list(csv.DictReader(file))
    there = {account["code"] for account in call(ACCOUNTS, token=token)}
    missing = [row for row in rows if row["code"] not in there]
    if not missing:
        print("All accounts are already there.")
        return

    for row in missing:
        print(f"  {row['code']}  {row['name']}  ({row['type']})")
    print("Accounts cannot be deleted and codes cannot be changed.")
    if input(f"Create these {len(missing)} accounts? Type yes: ").strip() != "yes":
        sys.exit("nothing created")

    # The file lists every parent before its children.
    for row in missing:
        call(ACCOUNTS,
             {"code": row["code"], "name": row["name"], "type": row["type"], "parent": row["parent"] or None,
              "cashFlowClass": row["cash_flow_class"] or None}, token)
    print(f"Created {len(missing)} accounts.")
    call("/auth/logout", {}, token)


if __name__ == "__main__":
    main()

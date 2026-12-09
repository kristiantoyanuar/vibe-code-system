# General Ledger data model (release R1), version 4

Applied on 28 November 2026 as migration 3, `r1_companies_currency_limit`. The real tables are the data model;
this file records what changed from `gl-data-model-v3.md` and why. Gaps and decisions: `r1-data-model-gaps.md`.
Backup from before: `backups/platform-*-before-r1-data-model.sql`.

## New tables

| Table | Holds | For |
|---|---|---|
| `group_setting` | One row: base_currency. A trigger locks it after the first posted journal | FR-154, RULE-71, RULE-73 |
| `company` | code, legal_name, tax_number, fiscal_start_month, year_named_by | FR-116, FR-117, FR-155 |
| `exchange_rate` | base_currency, currency, rate_date, rate. Add-only | FR-16, RULE-37 |
| `approval_limit_request` | A requested increase: amount, reason, requester, outcome, decider. A decided row is fixed | FR-23, FR-318, FR-319 |

## Changed tables

- `company_id` on `account`, `cost_centre`, `fiscal_year`, `period`, `journal`, `approval_limit` and
  `audit_entry` (empty there for group changes). It cannot be changed on accounts, cost centres or journals.
- Codes of accounts and cost centres are unique per company. Parent accounts and reversed journals must be in the
  same company; a trigger holds journal lines to it too.
- `fiscal_year` key (company, year). `period` key (company, year, period_no), with start_date and end_date.
  period_no counts from the company's start month. Journal numbers are unique per company and fiscal year.
- `account`: cash_flow_class (cash, operating, investing, financing), required for asset, liability and equity.
  currency has no fixed default.
- `journal_line`: currency, foreign_amount, rate, all set or all empty. debit and credit stay in the base currency.

## The existing data

It is now company `MAIN`, "First company (to be renamed)", tax number `-`. The cash flow classes are a first
proposal: 1100, 1110, 1120 cash; 1500, 1510 investing; 2400, 3000, 3100, 3200 financing; every other balance sheet
account operating, including 1590 accumulated depreciation. An accountant should check them.

The check after the change left: journals 2026/97 and 98 (1 rupiah and its reversal), one removed draft, an `XTS`
test rate of 2.5 dated 1 November, and one rejected limit request.

## Not done

- Roles are not given per company, so NFR-18 and RULE-48 are not met. This and access approval, history of user
  changes and `SYSTEM_ADMIN` are platform changes.
- No user holds `SYSTEM_ADMIN`, so companies and the base currency cannot be changed until one does.
- Year-end close, the lists of cost centres and periods, the reports and change history were built later the same day
  (`ledgersetup`, `reports`). There is no list of exchange rates.
- No requirement says what an account's own currency restricts. Any line currency is accepted on any account.

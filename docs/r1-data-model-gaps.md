# R1 data model gap analysis

28 November 2026. Compares the R1 requirements (66 items: 11 business, 44 functional, 11 non-functional, with
their rules and acceptance criteria) with the live database as it was before migration 3.

**Later the same day:** the section 1 gaps were built (`gl-data-model-v4.md`). Section 2, the platform's users and
roles, is still open.

## Summary

The General Ledger tables (`gl-data-model-v3.md`) were designed for one company, IDR only and the calendar year,
with users managed outside. R1 now asks for several companies, a chosen base currency and fiscal year start,
foreign currency lines, cash flow classes and access control inside the system. The journal, approval and
history structure still fits.

## 1. Gaps in the application tables (schema `app`)

| # | Gap | Needed by | Change |
|---|---|---|---|
| 1 | No company | BR-20, FR-116, FR-117, RULE-47, NFR-18 | New `company`: code (unique), legal_name, tax_number, row_version |
| 2 | No group settings | FR-154, RULE-71, RULE-73 | New one-row table holding base_currency, locked after the first posting |
| 3 | No fiscal year choice | FR-155, RULE-74, Q-80, AC-174 | `company`: fiscal_start_month, year_named_by (start or end) |
| 4 | Fiscal year, period and numbering are group-wide | Q-60, RULE-10 | `fiscal_year` key (company, year); `period` key (company, year, period_no 1 to 12), no longer the calendar month; `journal` gets company_id and unique (company, fiscal_year, journal_no) |
| 5 | Cost centres are global | FR-26, FR-36, AC-36 | `cost_centre.company_id`; code unique per company |
| 6 | Chart has no company | FR-01, FR-24, RULE-12 | `account.company_id`, required; code unique per company. The shared chart and mapping are added in R7 |
| 7 | Lines could cross companies | RULE-47 | A line's account and cost centre must belong to the journal's company. Needs a trigger or composite keys |
| 8 | No cash flow class | RULE-77, AC-194, FR-42 | `account.cash_flow_class`: cash, operating, investing, financing; required for asset, liability and equity. 37 accounts to fill |
| 9 | No foreign currency on lines | BR-02, FR-04, RULE-15 | `journal_line`: currency, foreign_amount, rate; `exchange_rate` table (never overwritten, RULE-37). v3 had put this in R3 |
| 10 | Currency fixed to IDR | FR-01, RULE-73 | `account.currency` has no fixed 'IDR' default; it takes the base currency |
| 11 | Approval limit is group-wide | FR-23, Q-60 | `approval_limit.company_id` |
| 12 | Raising the limit needs no second person | FR-23 | The limit needs a requested, approved or rejected state, with who and when. Lowering applies at once |
| 13 | History has no company | FR-22, NFR-18 | `audit_entry.company_id` (empty for group changes), or one company's auditor sees another's history |

## 2. Gaps in the platform tables (users and roles)

These are Flyway changes to the platform, not migrations through the MCP tools.

| Gap | Needed by |
|---|---|
| `sec_user_role` is only (user, role): no company, reason or end date | FR-49, FR-50, Q-64, RULE-48, AC-193 |
| Service code gets a flat list of roles, so it cannot tell which company a role is for | NFR-18, AC-136, AC-137 |
| No access change request (role grant, password reset) with approve and reject | FR-135, FR-136, RULE-54, AC-149 |
| No history of user and role changes or of failed sign-ins | NFR-01, BR-08, BR-09, AC-143 |
| Built-in role is `ADMIN`; requirements use `SYSTEM_ADMIN`, which holds no other role | RULE-55, AC-152, AC-153 |
| Role permissions exist only as requirement links, not as data the running system checks | FR-145 |
| No first-time setup of two administrators | RULE-56 |
| No record that a restore was done (draft requirement) | FR-55 |

## 3. Fits as it is

- Draft, submit, approve, reject, withdraw, reverse: `journal`, `journal_line`, `journal_editor`, `journal_step`
  (apart from the new company and currency columns).
- Year-end close: `fiscal_year.closed_at`, `closed_by`.
- Immutability, one reversal, exact money, atomic posting, duplicate requests: existing constraints, triggers and
  `request_key`.
- Reports (FR-18 to FR-21, FR-42): computed from posted lines, no new tables apart from item 8.
- Concurrent changes (NFR-14, draft): `row_version`; new tables need it too.

## 4. Decisions (28 November 2026)

R1 requirements that depended on later releases, as the user decided them. The requirements are updated.

| # | Decision |
|---|---|
| A | Recording exchange rates (FR-16) moved to R1. There is still no function to view them |
| B | New R1 functions FR-318 and FR-319 approve or reject a limit increase |
| C | Second factor is wholly R2 |
| D | Each company keeps its own chart in R1. The shared group chart, selection and mapping come in R7 |
| E | Cost centre only in R1; dimensions come in R7 |
| F | Role permission changes and their approval come in R7 |
| G | Close checks for bank reconciliation, depreciation and subledgers cannot pass in R1 |
| H | The control account marker is added in R2 |

So R1 needs no second factor storage and no permission change requests (section 2).

## 5. Suggested order

1. Company, group settings, and company on ledger tables (items 1 to 7, 11, 13).
2. Cash flow class and foreign currency (items 8 to 10).
3. Company-scoped roles and access approval in the platform (section 2). Company separation (NFR-18) is not met
   until this is done.

For the existing data (105 journals, 96 posted): triggers refuse updates to posted journals and history rows.
Adding a column with a constant default does not fire them, so the data can move into a first company. Reloading
the sample data is the other choice. Both services (`journal`, `ledgersetup`) have to change with the tables.

## 6. Build state

18 of the 47 R1 functions have implementation links, none is marked complete. Several (FR-01, FR-04, FR-23,
FR-24, FR-26) changed on 28 November, after the tables were designed.

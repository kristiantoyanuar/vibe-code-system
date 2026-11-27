# General Ledger: Requirements Development Plan

**Status:** draft for review. Entered into super-engineer on 26 November 2026. Questions 1 to 9 are agreed with the suggested answers, so "post journal" is dropped. Acceptance criteria for journal entry, approval and reversal, and four new questions (Q-10 to Q-13), are drafts. super-engineer is the current record; sections 3 and 6 below show the original proposal.
**Date:** 26 November 2026
**Purpose:** a complex sample business application to test super-engineer's requirement tools, and later its data model and process documents.

Everything below is a proposal until you agree it.

## 1. Goal and scope

A general ledger that records double-entry journals under approval control, closes accounting periods and produces financial statements.

**In scope**
- Chart of accounts
- Manual journals with approval, posting and reversal
- Accounting periods and period close
- Multi-currency journals and period-end revaluation
- Trial balance, balance sheet, income statement and account ledger
- Audit trail

**Out of scope for now**
- Accounts payable and receivable, fixed assets, payroll, inventory
- Tax filing and bank reconciliation
- Consolidation and intercompany elimination
- Budgeting
- Importing journals from other systems

## 2. Roles (proposed)

| Role | Main responsibility |
| --- | --- |
| GL_ACCOUNTANT | Prepares and submits journals |
| GL_APPROVER | Approves or rejects journals |
| FINANCE_MANAGER | Maintains the chart of accounts, closes periods |
| AUDITOR | Reads everything, changes nothing |

## 3. Business requirements and functions (proposed)

Each function is one action, so it can become its own functional requirement.

| Business requirement | Functional requirements |
| --- | --- |
| Maintain a controlled chart of accounts | Create account, change account, deactivate account |
| Record journals accurately | Create draft journal, edit draft journal, delete draft journal, submit journal |
| Approve journals before they affect balances | Approve journal, reject journal, post journal |
| Correct errors without altering history | Reverse posted journal |
| Control accounting periods | Open period, close period, reopen period, run year-end close |
| Handle foreign currency | Record exchange rate, revalue foreign balances |
| Report the financial position | View trial balance, view balance sheet, view income statement, view account ledger |
| Provide an audit trail | View change history |

## 4. Key business rules (proposed)

1. A journal's total debit equals its total credit in the base currency.
2. A journal has at least two lines, and each line is either a debit or a credit, greater than zero.
3. Journals post only to active accounts at the lowest level of the chart.
4. Journals post only into an open period.
5. A posted journal is never changed or deleted. It is corrected by a reversing journal.
6. The person who prepared a journal cannot approve it.
7. Journals above an amount limit need a second approval by the finance manager.
8. A period cannot close while it holds journals awaiting approval or posting.
9. An account with a balance or posted lines cannot be deleted, and its type cannot change.
10. Journal numbers are unique and sequential within a fiscal year.
11. Money is stored as exact decimals, never floating point.

## 5. Non-functional requirements (proposed)

- Every change records who, when and why.
- Posting is atomic: all lines post or none do.
- Submitting the same request twice does not create two postings.
- Two users cannot post into a period while it is being closed.

Performance targets are left out, matching the project decision that performance is not a priority for now.

## 6. Open questions

These become `question` items that block the related requirements.

| # | Question | Suggested answer |
| --- | --- | --- |
| 1 | One legal entity or several? | One |
| 2 | What is the base currency? | IDR |
| 3 | Which accounting standard sets the report layout? | A simple generic layout |
| 4 | What is the amount limit for a second approval? | Configurable, starting at IDR 500,000,000 |
| 5 | Are cost centres or other analysis dimensions needed? | Cost centre only, optional |
| 6 | Is the fiscal year the calendar year, with monthly periods? | Yes |
| 7 | Is posting automatic after final approval, or a separate action? | Automatic |
| 8 | Who may reopen a closed period, and until when? | Finance manager, until year-end close |
| 9 | May one person hold several roles? | Yes, but rule 6 still applies |

If question 7 is answered "automatic", the "post journal" function is dropped.

## 7. Increments

Each increment is saved as draft, reviewed by you, then marked agreed.

| Step | Content | Done when |
| --- | --- | --- |
| 1 | Answer the open questions | Each has an agreed answer |
| 2 | Roles and chart of accounts | Items, links and permissions agreed |
| 3 | Journal entry, approval, posting and reversal | Same, plus acceptance criteria for rules 1 to 7 |
| 4 | Periods and close | Same |
| 5 | Multi-currency | Same |
| 6 | Reports and audit | Same |
| 7 | Data model document | Covers every agreed functional requirement |
| 8 | BPMN documents for journal approval and period close | Stored in super-engineer |

## 8. How items are recorded

| This plan | super-engineer |
| --- | --- |
| Roles | `role` items |
| Business requirements | `business_requirement` |
| Functions | `functional_requirement`, linked with `refines` |
| Business rules | `business_rule`, linked with `constrains` |
| Examples that prove a function | `acceptance_criterion`, linked with `verifies` |
| Open questions | `question`, linked with `blocks` |
| Permissions | `can` and `cannot` links with conditions |

Quality checks for each increment:
- Every functional requirement refines a business requirement.
- Every functional requirement has at least one `can` link and one acceptance criterion.
- No agreed requirement is still blocked by an open question.

## 9. What this test should reveal about the platform

Possible gaps to watch for, not yet confirmed:
- A rule that applies to many functions needs one `constrains` link for each.
- Rule 6 depends on who prepared the record, and link conditions appear to be free text only.
- Amount-based approval levels may not fit `can` and `cannot` links well.
- The BRD document, role matrix and baselines are not built yet.
- Data model and BPMN text are stored only, so nothing can be run or tested end to end.

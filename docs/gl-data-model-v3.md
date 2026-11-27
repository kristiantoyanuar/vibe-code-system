# General Ledger data model (release R1), version 3

Applied to the database on 27 November 2026 as migration 1, `gl_r1_tables`. The real tables are the data model; this file records why they look this way.

Added when applied: `journal_editor` rows cannot be changed or deleted; a journal awaiting approval or posted has `submission_round` above 0; actor columns are varchar(100).

## Changes from version 2

- `journal`: submitter and process run columns (FR-07).
- `journal_step` replaces `journal_decision`. It holds the step history, decisions and withdrawals (FR-08, FR-09, FR-28).
- `journal_editor` now includes submitters (RULE-06, FR-28).
- `request_key` also covers reject and withdraw.
- `audit_entry`: withdrawing needs a typed reason (NFR-01).
- Submit, approve and withdraw checks updated (RULE-04, RULE-06, RULE-14).

PostgreSQL. Money is numeric(20,2), never floating point (RULE-11). Every table has `id bigint identity primary key` unless a key is stated. `actor` columns hold the user id supplied by sign-in; users and roles are managed outside the General Ledger (Q-16). Times are timestamptz.

## 1. Relationships

account 1--* account (parent)
account 1--* journal_line *--1 journal
cost_centre 1--* journal_line (optional)
journal 1--* journal_line
journal 1--* journal_editor
journal 1--* journal_step
journal 0..1--* journal (reverses)
fiscal_year 1--* period
fiscal_year 1--* journal (posted journals, for numbering)

## 2. Tables

### account (FR-01, 02, 03, 24)
| Column | Type | Rule |
|---|---|---|
| code | varchar(20) | not null, unique |
| name | varchar(200) | not null |
| type | varchar(10) | asset, liability, equity, income, expense |
| parent_id | bigint | references account, optional |
| currency | char(3) | not null, default 'IDR'. R1 accepts IDR only |
| active | boolean | not null, default true |
| row_version | int | optimistic lock |

### cost_centre (FR-26, 27)
| Column | Type | Rule |
|---|---|---|
| code | varchar(20) | not null, unique |
| name | varchar(200) | not null |
| active | boolean | not null, default true |
| row_version | int | optimistic lock |

### fiscal_year (key: year)
| Column | Type | Rule |
|---|---|---|
| year | int | primary key, calendar year |
| last_journal_no | int | not null, default 0 (RULE-10) |
| closed_at, closed_by | timestamptz, actor | empty until year-end close, release R2 (FR-15) |

### period (FR-12, 13, 14; key: year, month)
| Column | Type | Rule |
|---|---|---|
| year | int | references fiscal_year |
| month | int | 1 to 12 |
| status | varchar(6) | open, closed |
| row_version | int | optimistic lock |

A period has a row only once it has been opened.

### journal (FR-04 to 09, 11, 25, 28)
| Column | Type | Rule |
|---|---|---|
| journal_date | date | not null |
| description | varchar(500) | not null |
| status | varchar(16) | draft, awaiting_first, awaiting_second, posted, removed |
| submission_round | int | not null, default 0; goes up on each submission |
| submitted_by, submitted_at | actor, timestamptz | the latest submission |
| process_name | varchar(60) | the process that handles it |
| process_version | int | the version it started on |
| process_run_id | varchar(36) | the run of the latest submission |
| limit_applied | numeric(20,2) | limit in force at first approval (RULE-07) |
| fiscal_year | int | set when posted, references fiscal_year |
| journal_no | int | set when posted; unique (fiscal_year, journal_no) |
| posted_at | timestamptz | set when posted |
| reverses_id | bigint | references journal, optional (FR-11) |
| created_by, created_at | actor, timestamptz | not null |
| row_version | int | optimistic lock |

Checks:
- status = posted exactly when fiscal_year, journal_no and posted_at are set.
- submitted_by, submitted_at, process_name, process_version and process_run_id are all empty when submission_round = 0, and all set otherwise.

Unique (reverses_id) where status in (awaiting_first, awaiting_second, posted) (RULE-18).

### journal_line
| Column | Type | Rule |
|---|---|---|
| journal_id | bigint | references journal |
| line_no | int | unique within journal |
| account_id | bigint | references account |
| cost_centre_id | bigint | references cost_centre, optional |
| debit | numeric(20,2) | not null, default 0 |
| credit | numeric(20,2) | not null, default 0 |

Amounts are in IDR. A draft may hold invalid amounts; they are refused at submission (AC-10).
Lines of a journal with reverses_id are created by the reversal and cannot be changed, added or removed (RULE-20).
Release R3 adds optional currency, foreign_amount and rate columns, and an exchange_rate table. Nothing existing changes.

### journal_editor (RULE-06, FR-28; key: journal_id, actor)
Everyone who created, edited or submitted the journal. None of them may approve it. Only they may withdraw it.

### journal_step (FR-08, 09, 28)
One row is added when a step starts waiting, and it is filled in once when the step ends.

| Column | Type | Rule |
|---|---|---|
| journal_id | bigint | references journal |
| submission_round | int | the submission this step belongs to |
| step | int | 1 or 2 |
| waiting_since | timestamptz | not null |
| outcome | varchar(9) | empty while waiting, then approved, rejected, withdrawn |
| actor, ended_at | actor, timestamptz | set together with outcome |
| reason | varchar(500) | required when rejected or withdrawn |

Unique (journal_id, submission_round, step). Unique (journal_id, submission_round, actor), so one person cannot give both approvals.
A finished row cannot be changed, and no row can be deleted; database triggers refuse both.
Rejection or withdrawal returns the journal to draft; the next submission starts a new round, so earlier approvals no longer count.

### approval_limit (FR-23)
| Column | Type | Rule |
|---|---|---|
| amount | numeric(20,2) | not null, zero or more |
| actor, set_at | actor, timestamptz | not null |

Rows are only added. The latest is in force. Starts with 500,000,000.

### audit_entry (FR-22, NFR-01, BR-08)
| Column | Type | Rule |
|---|---|---|
| change_id | uuid | groups the entries of one action |
| actor, at | actor, timestamptz | not null |
| reason | varchar(500) | not null. Typed by the user to reject, withdraw, delete, reverse, deactivate, reopen a period or change the limit; otherwise the action name (Q-15) |
| entity, entity_id | varchar(30), varchar(40) | what changed |
| field, old_value, new_value | varchar(60), text, text | the change |

Rows are only added; update and delete are refused by the database.

### request_key (NFR-03; key: key)
| Column | Type | Rule |
|---|---|---|
| key | uuid | sent by the caller with each submit, approve, reject, withdraw or reverse |
| actor, action, journal_id, created_at | | a repeated key returns the first result and does nothing |

## 3. Behaviour the model relies on

- Submit, approve, reject and withdraw each lock the journal row first, so only one of them wins.
- Submit checks: the period of journal_date is open (its row locked for share, so it cannot close during the submission), two or more lines, each one side above zero, debits equal credits, accounts active and without children, cost centres active. It adds the submitter to journal_editor, raises submission_round, starts the process run and adds the row for step 1.
- Approval checks: period of journal_date is open, accounts still active and without children, cost centres still active, actor not in journal_editor.
- Withdraw: only an accountant in journal_editor, with a reason, before final approval. It ends the waiting step as withdrawn and returns the journal to draft.
- Posting is one transaction (NFR-02): lock the period row for share, lock the fiscal_year row, take the next number, set the journal to posted, write audit entries.
- Closing a period locks its row for update, so it cannot overlap submission or posting (NFR-04).
- Database triggers refuse changes to a posted journal and its lines (RULE-05).
- Balances, trial balance and account ledger are computed from posted lines. No balance table.
- Removing a draft sets status removed; the row stays.
- Indexes: journal (status, journal_date), journal_line (journal_id), journal_line (account_id).

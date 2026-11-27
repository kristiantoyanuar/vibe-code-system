# Running processes: design

27 November 2026. **Agreed. Build steps 0 to 2 are done; step 2 awaits your review.** Installed in the box.
Based on the tests in `bpmn-deployment-experiment.md`. Journal approval (FR-07, FR-08, FR-09) is the example.

## 1. The main idea

- A **process** says in which order things happen and who is waited for.
- **Java code** does the actual work and enforces the rules.

A process can be changed while the application runs. Rules that must never be broken stay in Java, so a
changed process cannot switch them off.

## 2. Journal approval process

```
journal submitted
  |
[ first approval ]
  |-- rejected ---------------------> (return to draft)
  |-- approved, no second needed ---> (post journal)
  |-- approved, second needed
        |
      [ second approval ]
        |-- rejected ---------------> (return to draft)
        |-- approved ---------------> (post journal)
```

`[ ]` waits for a person. `( )` is a Java action.

| Part | Name in the process | Meaning |
| --- | --- | --- |
| Waiting step | `first-approval`, `second-approval` | Waits for a person |
| Action | `PostJournal` | Gives the number and posts (FR-08, Q-07) |
| Action | `ReturnToDraft` | Rejected journal goes back to draft (Q-11) |
| Value | `decision` | `"approved"` or `"rejected"` |
| Value | `secondNeeded` | true or false |

Fork conditions: `decision = "rejected"` and `secondNeeded = true`.

- The process **starts at submit**. Drafts are ordinary create, edit and delete with no process.
- Each submission starts a **new** process run. This matches `submission_round` in the data model.
- A rejected journal ends its run. Submitting again starts a new run on the newest active version.
- The application works out `secondNeeded` at the first approval, from the limit in force then (RULE-07,
  AC-32), and stores that limit in `limit_applied`.
- A reversing journal uses the same process (Q-12).

## 3. What stays in Java

| Rule | Checked by |
| --- | --- |
| Valid lines and balance (RULE-01, FR-07) | Submit |
| Who may approve or reject, no self-approval (RULE-06), two different people (AC-33) | Approve and reject |
| Open period (RULE-04), valid accounts | Approve and `PostJournal` |
| Required approvals exist (RULE-07) | **`PostJournal` itself** |
| Posted journals never change (RULE-05) | Database triggers |
| No duplicate posting (NFR-03) | Request key and journal lock |

`PostJournal` checks the recorded approvals again. If someone saved a process that skips approval, posting
would still be refused.

## 4. Life of a process version

```
save  ->  checked  ->  stored  ->  loaded  ->  used by new submissions
```

**Decided: a saved version is used at once.** There is no separate activate step.

- `process_save` checks the text, stores it as the next number and loads it. If a check fails, nothing is saved.
- The newest version is the one new submissions use.
- Runs already waiting stay on the version they started with.
- To go back, save the older text again. It becomes a new number.
- A note saying why is required. Saved versions cannot be edited or deleted.
- Claude shows the change and asks you before saving, because saving changes what runs.

This is an exception to the rule in `PLAN.md` that AI-proposed changes never modify an active definition
directly. The save checks (section 5) and the checks inside Java actions (section 3) are the protection.

## 5. Checks when saving

**Built** (`ProcessReader.java`). The application reads only what is listed below, checks it, and writes its own
copy for jBPM. The author's text never reaches the engine.

| Rule | Detail |
| --- | --- |
| Allowed elements | One `startEvent`, `userTask` (waiting step), `task` (action), `exclusiveGateway`, `endEvent`, `sequenceFlow`, `documentation`. Diagram layout is accepted and ignored |
| Refused | Anything else: scripts, entry actions, data mappings, timers, events, loops on a step, sub-processes, parallel gateways, `DOCTYPE` |
| Known to the application | Process name, waiting step ids, action names, value names (`ProcessContract.java`). For now only `journal-approval` |
| Lines | A start, step or end has one line in and out as fitting. A gateway forks (1 in, 2 out) or joins (2 or more in, 1 out) |
| Forks | One line has a condition, the other is named in `default=`. So every case has exactly one way on |
| Paths | Everything is reachable, an end is reachable from everywhere, and a loop must contain a waiting step |
| Settled | Every path passes `PostJournal` or `ReturnToDraft` before an end, and nothing but an end follows them |
| Note | Required |

The application writes the process id (the saved name) and the version number. Data declarations are optional
in the saved text; the application supplies them. An example is
`backend/src/test/resources/journal-approval.bpmn`.

Not checked: that a value such as `secondNeeded` has been supplied before a fork asks about it. If it has not,
the action fails with an error and nothing is saved.

## 6. Condition reader

**Decided:** our own small reader. Built: `backend/src/main/java/dev/superengineer/platform/Condition.java`, test
`ConditionCheck.java` (how to run it is at the top of that file).

```
condition  = or
or         = and { "or" and }
and        = not { "and" not }
not        = [ "not" ] ( "(" or ")" | comparison )
comparison = name ( "=" | "!=" | "<" | "<=" | ">" | ">=" ) ( name | number | "text" | true | false )
```

No function calls, no arithmetic, no loops. Unknown names and mismatched types are refused at save. Money is
compared as exact decimals.

## 7. Loading

- On save the application loads the version and adds it to its list. No restart.
- At startup it loads the newest version and every version that still has waiting runs.
- If one version cannot be loaded, the application still starts. That process is reported as broken in health,
  and its approvals are refused with a clear message.

## 8. One approval, start to finish

All in **one transaction**:

1. Check the request key. A repeated request returns the first result and does nothing.
2. Lock the journal row. A second approver waits here.
3. Check the step is still waiting, and that this person may act.
4. Record the decision.
5. Tell the engine. It follows the fork and runs `PostJournal` if due.
6. **Ask the engine whether there was an error.** If so, undo everything.
7. Write the audit entry.

Because of step 6, a failed run is never stored. The journal stays where it was and the action can be repeated.

## 9. Who is the user

The box has no sign-in, and Q-16 puts users and roles outside the General Ledger. For now the caller sends a
test user with its roles, and the screen has a user switcher. This is **not security** and the box must not be
reachable from other machines.

The application keeps who may approve in its own checks. jBPM's own task list is not used.

## 10. What changes in storage

| Where | Change |
| --- | --- |
| Platform | Saved versions protected from edit and delete |
| `journal` | Process name, version and run id of the current submission |
| Data model `main` | Needs a new version for these columns |

## 11. Limits of this design

- A change to **order or conditions** needs no restart. A **new action** or a **new value** does.
- Adding a third approval step is **not** only a process change: the journal status values and
  `journal_decision.step` (1 or 2) in the accepted data model would also have to change.
- No timers or reminders. Not needed by the current requirements, and not tested.

## 12. Build steps

You review after each one.

| Step | Built | Your check |
| --- | --- | --- |
| 0 | Library downloads fixed | The box builds again |
| 1 | Condition reader | Good conditions work, others are refused |
| 2 | Save checks | A broken or unsafe process is refused |
| 3 | Loading at save and startup | Save version 2 without restart, then restart |
| 4 | Journal tables, submit, approve, reject, post | Approve journals, including two people at once |
| 5 | A simple screen | Do it yourself in the browser |

## 13. Decided by you (27 November 2026)

1. A saved version is used at once.
2. Our own condition reader.
3. FR-09 stays as written: only the GL approver rejects. This includes a journal waiting for second approval,
   so a finance manager who does not agree asks a GL approver to reject it.

## Not yet tested

Setting the process id from the saved name, refusing the unsafe BPMN parts, real journal tables, request keys,
and a version that fails to load at startup.

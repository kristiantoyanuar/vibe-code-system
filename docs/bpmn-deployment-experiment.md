# How BPMN reaches the running engine: experiment

27 November 2026. Status: **decided by the user on 27 November 2026: load at run time.** Not built yet. Nothing in the box was changed.

## Question

The box compiles BPMN into the application when the image is built. Can a new or changed process go live
without that, and what happens to work already waiting in the old version?

## Answer

Yes, it can. jBPM 10.2.0 can load BPMN text while running, using only libraries already in the box. The platform
has to take over some of the work the build step normally does.

## What was tried

A small journal approval process (first approval, second approval above a limit, rejection, a posting step),
run in throwaway containers with its own PostgreSQL. Each action ran in a fresh Java process, so every step
also tested a restart. Code: `docs/experiments/bpmn-runtime/`.

## Results

| Check | Result |
| --- | --- |
| Load BPMN text at run time | Works (`BpmnProcess`), about 0.2 s |
| Waiting journals survive a restart | Yes, kept in PostgreSQL |
| Approve, two approvals, reject | All correct, after one addition (next row) |
| Gateway conditions | **Did not work as loaded**, in Java or MVEL. The platform must make each condition executable itself (about 30 lines) |
| Calling application code from a step | Works: a named step called a Java handler |
| Change the process while a journal waits | A journal stays with its version. Version 2 does not see version 1 journals, so every version with waiting work must stay loaded |
| Change content but keep the version number | Waiting journals **silently follow the new content**. The platform must give every save a new number |
| Typo in a condition | Not noticed at load. The journal fails when it reaches the gateway and is stored in an error state |
| Retry that failed journal with a corrected definition | Works |
| Condition that calls Java (`System.getProperty`, MVEL) | **It ran.** With MVEL, whoever can save a process can run any code in the box |

## What this means

If we load at run time, the platform needs:

1. A registry that loads every saved version and routes each journal to its own.
2. Version numbers set by the platform, not by the author.
3. A restricted expression language for conditions. FEEL was a candidate; see step 1 checks below (not safe as it is).
4. Checks when a process is saved (unknown names in conditions, unknown step names), so mistakes do not wait
   until run time.
5. Only named application steps in BPMN. No script tasks (script tasks were not tested).

## Options

| | Load at run time | Rebuild and restart |
| --- | --- | --- |
| New or changed process | No restart | Image rebuild and restart |
| Conditions | We make them executable | The build does it |
| Mistakes found | Our own checks, otherwise at run time | Expected at build time (not tested) |
| Old versions with waiting work | Registry keeps them loaded | Each version must stay in the build (not tested) |
| Maintenance | More of our own wiring | The normal way for this setup |

**Recommendation:** load at run time. It fits the goal of changing an application while it runs. The cost is
that we own the wiring and the safety checks.

One data point for rebuild: compiling the backend with this process added took about 6 s with libraries
already downloaded. A full box rebuild and restart was not timed.

## Not tested

- Inside the Spring Boot application.
- Posting and process state in one database transaction (NFR-02). This should be the next check.
- jBPM's own task list and "who may approve". A stand-in handler was used for approval steps.
- Timers, parallel paths, sub-processes, two people acting at once.

## Side effect: the box's download cache was emptied (fixed the same day)

A `docker build --no-cache-filter ""` command emptied Docker's Maven cache while Maven Central was refusing the
network's public IPv4 address as an open proxy (HTTP 403, https://central.sonatype.org/faq/403-open-proxy/).
The libraries were downloaded again over a phone hotspot, and `backend/` and `mcp-server/` build offline. A copy
is in `backups/` (see `backups/restore-maven-cache.md`). The refused address on the usual network has not been
investigated.

## Step 1 checks (27 November 2026)

Run after the decision, in throwaway containers with the libraries from the box image.
Code: `Tx.java` and `Feel.java` in `docs/experiments/bpmn-runtime/`.

### Do posting and the process state save together?

Tested with Spring's transaction manager (not a full Spring Boot application), the posting step writing to a
stand-in journal table.

| Case | Result |
| --- | --- |
| Normal approval | Journal posted and process finished in the same database transaction |
| Failure after the engine finished, before commit | Both rolled back |
| Process killed after the posting was written | Both rolled back |
| Posting step fails, caller does not check the engine | **Journal posted while the process is in error.** The engine catches the failure and the call returns normally |
| Posting step fails, caller checks the engine and fails the call | Both rolled back, approval can be repeated |
| Two approvals at once on the final step, no lock (overlap forced) | **Posted twice in 20 of 20 runs.** The engine's version check did not cover a finishing process |
| Two approvals at once on a step that does not finish the process, no lock | One refused by the engine (20 of 20) |
| Two approvals at once, journal row locked first (`for update`) | One succeeds, one refused (40 of 40) |

Rules for the build:
1. One transaction per action, covering the application tables and the engine.
2. Lock the business record before reading the process, then check the step is still waiting.
3. After every engine call, check for an engine error and fail the transaction.

### Can FEEL be used for conditions?

**Not as it is.**

| Case | Result |
| --- | --- |
| Comparisons, exact decimal money | Correct |
| Unknown name (`amout`), broken syntax | Reported when compiled with declared variables |
| Wrong types (`decision > 5`), not a yes/no result | Not reported |
| Wrong condition at run time | Returns nothing instead of failing |
| External Java function | **Runs Java.** It read and cleared a system setting |
| Very long loop | Used up all memory (`OutOfMemoryError`) |

**Proposal:** a small condition language of our own: variable names, fixed values, `=`, `!=`, `<`, `<=`, `>`,
`>=`, `and`, `or`, `not`, brackets. No function calls and no loops, so it cannot run anything else. Names and
types are checked when the process is saved.

## Adding a version while the program stays running (27 November 2026)

`Demo.java`: one Java program (not Spring Boot) takes BPMN text over HTTP. Conditions used MVEL for the test only.
It loaded version 1, started journal J1, loaded version 2 (adds a manager review) without a restart, and started
J2. J1 finished on version 1 without the review; J2 went through the review on version 2. Both versions have the
same process id and ran side by side in the same operating system process.

Still not tested: inside the Spring Boot application, and reloading all needed versions from the database at
startup in one step.

## Inside the Spring Boot application (27 November 2026)

A copy of the box image with two test classes added to the real application (`spring/` in the experiment
folder), run with an empty database. BPMN was saved with the normal definitions API.

| Check | Result |
| --- | --- |
| Application starts next to the existing jBPM setup | Yes, health reports the engine UP |
| Load a saved process while running, then a second version | Works, both run side by side |
| Version number set by the platform (the file still said 1 for version 2) | Works |
| Posting step fails, or a later step fails, inside `@Transactional` | Everything rolled back, approval can be repeated |
| Two approvals at once, journal row locked | One succeeds, one gets 409. 11 races, none posted twice |
| Restart | All saved versions loaded again at startup; waiting journals finished on their version |

Needed for this: `JDBCProcessInstances` was given a `TransactionAwareDataSourceProxy`, so the engine joins the
application's transaction.

Still not tested: timers, jBPM's task list and "who may approve", real journal tables, the condition reader (the
test used MVEL, which is unsafe), loading while many journals are being processed.

**Conclusion:** loading at run time works in this application. No result so far argues against it.

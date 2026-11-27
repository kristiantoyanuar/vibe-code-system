# Swapping Java code without restart: experiment

27 November 2026. Status: **tried; built the same day as services, see `services.md`.** The experiment itself did not change the box.

## Question

Can services, REST APIs, process actions and outside-system connectors be replaced while the application runs,
without OSGi?

## Answer

Yes. Each module version gets its own class loader, Spring context and request dispatcher, all children of the
application's. New requests go to the new version, and the old one is closed when its last request leaves.

Code: `experiments/module-reload/` (`run.sh` runs it in throwaway containers; the platform side is
`host/ModuleHost.java`, about 200 lines). It runs inside the real application, with the real process registry.

## Results

| Check | Result |
| --- | --- |
| REST API, service with transactions, process actions, outside call from a module | Work |
| Failure after posting inside a module | Journal and engine state both undone |
| Request running during a swap | Finishes on the old version, including its process action |
| Journal waiting since version 1 | Posted by version 2 |
| Version that fails to start, or does not compile | Refused, the old one keeps serving |
| 40 swaps under load (77,838 requests, 5,965 approvals) | No failure, no mixed versions |
| Time to load a version | 76 ms idle; under load median 215 ms, worst 311 ms |
| Slowest request | 63 ms before swapping, 73 ms during |
| First compile of the module | 745 ms |

## Memory

| Java setting | Old versions still held after 200 swaps |
| --- | --- |
| Default | All (242 including earlier tests). About 110 KB of class space each |
| `-XX:SoftRefLRUPolicyMSPerMB=0` | None (2 versions held: the current one and one more) |

So they are held by caches that Java empties only when it needs the memory. With a few deployments a day this does
not matter.

Careless module code does leak, with either setting. Each of these kept its old version in memory:

- an `HttpClient` that is never closed
- a thread that is never stopped
- a `ThreadLocal` value left on a request thread

The platform can detect this (a weak reference to each class loader) and report it.

## What building it needs

- **A compiler in the box.** The image has a Java runtime only. Compiling module source sent through MCP needs a
  JDK (a larger image).
- A defined interface between platform and modules (the experiment's `Api.java` is a sketch).
- Module versions saved in the database and loaded at startup, as processes are.
- Process actions and `ProcessContract` supplied by the module instead of fixed in the platform.
- Rules for database changes: add first, remove later, because old and new code overlap.

## Limits

Module code can do anything the application can. Reviewing it is the protection.

## Not tested

More than one module, modules calling each other, a module bringing its own libraries, unplugging, a restart,
scheduled or background work in a module.

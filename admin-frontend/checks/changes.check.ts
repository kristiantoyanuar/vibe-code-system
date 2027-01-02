// Checks the dates of src/changeRules.ts. A plain program, like coverage.check.ts:
//   node admin-frontend/checks/changes.check.ts
import { diff } from "../src/diff.ts";
import { at, byDay, byObject, dayLabel, lines, timeLabel, valueKind, words } from "../src/changeRules.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

same(at("2027-01-02 14:43:22.232069+07").toISOString(), "2027-01-02T07:43:22.232Z", "PostgreSQL hour offset");

// Local times, so the check gives the same answer in every time zone.
const time = (month: number, day: number, hour: number, minute: number, year = 2027) => new Date(year, month - 1, day, hour, minute);
const now = time(1, 1, 14, 35);

same(at("2027-01-01 14:32:00.123456+00").toISOString(), "2027-01-01T14:32:00.123Z", "database time");
same(timeLabel(now, now), "just now", "now");
same(timeLabel(time(1, 1, 14, 36), now), "just now", "a clock slightly ahead");
same(timeLabel(time(1, 1, 14, 34), now), "1 min ago", "one minute");
same(timeLabel(time(1, 1, 14, 32), now), "3 mins ago", "minutes");
same(timeLabel(time(1, 1, 13, 35), now), "1 hour ago", "one hour");
same(timeLabel(time(1, 1, 11, 5), now), "3 hours ago", "hours");
same(timeLabel(time(12, 31, 17, 48, 2026), now), "17:48", "yesterday");
same(timeLabel(time(12, 31, 23, 58, 2026), time(1, 1, 0, 1)), "3 mins ago", "across midnight");
same(dayLabel(time(1, 1, 9, 0), now), "Today · Friday, 1 January", "today");
same(dayLabel(time(12, 31, 9, 0, 2026), now).startsWith("Yesterday · "), true, "yesterday across the year");
same(dayLabel(time(12, 30, 9, 0, 2026), now).includes("2026"), true, "another year is said");
const local = (d: Date) => ({ created_at: d.toISOString() });
same(byDay([local(time(1, 1, 10, 0)), local(time(1, 1, 9, 0)), local(time(12, 31, 9, 0, 2026))], now).map((d) => d.changes.length),
  [2, 1], "grouped by day");

const e = (entity: string, code: string, field: string, old_value: string | null, new_value: string | null, title: string | null = null) =>
  ({ entity, code, title, field, old_value, new_value });
const brief = (entries: ReturnType<typeof e>[]) =>
  byObject(entries).map((o) => [o.first.code, o.action, o.title, o.status, o.fields.map((f) => f.field)]);

same(brief([e("item", "FR-09", "type", null, "functional_requirement", "Reverse"), e("item", "FR-08", "status", "draft", "agreed", "Post"),
  e("item", "FR-09", "title", null, "Reverse", "Reverse"), e("item", "FR-09", "status", null, "draft", "Reverse")]),
  [["FR-09", "created", "Reverse", "draft", ["type"]], ["FR-08", "changed", "Post", null, ["status"]]], "items gathered, in order met");
same(brief([e("item", "FR-1", "title", null, "Old name", "New name"), e("item", "FR-1", "type", null, "x", "New name")])[0][4],
  ["title", "type"], "a title that has changed since is still shown");
same(brief([e("link", "A depends_on B", "status", null, "agreed")]), [["A depends_on B", "created", null, "agreed", []]], "new link");
same(brief([e("link", "A depends_on B", "status", "draft", "agreed")])[0][1], "changed", "agreed link");
same(brief([e("service", "gl", "service", null, "created"), e("service", "gl", "Post.java", null, "x")]),
  [["gl", "created", null, null, ["Post.java"]]], "new service");
same(brief([e("screen", "s", "screen", "never deployed", null)])[0][1], "removed", "removed screen");
same(brief([e("menu", "m", "menu", "Journals", "removed")]), [["m", "removed", "Journals", null, []]], "removed menu entry");
same(brief([e("menu", "m", "position", "4", "2")])[0][1], "changed", "moved menu entry");
same(brief([e("doc", "p", "title", null, "Posting"), e("doc", "p", "page.md", null, "text")]),
  [["p", "created", "Posting", null, ["page.md"]]], "new guide page");
same(brief([e("doc", "p", "page", "present", "removed")])[0][1], "removed", "removed guide page");
same(brief([e("release", "R1", "name", "One", "First")])[0][1], "changed", "renamed release");

same(lines(byObject([e("item", "FR-9", "type", null, "x"), e("item", "FR-9", "description", null, "d"), e("item", "FR-9", "module", null, "GL"),
  e("item", "FR-8", "status", "draft", "agreed"), e("item", "FR-8", "priority", "should", "must"), e("menu", "m", "menu", null, "created")])),
  4, "a new object is one line");

const marked = (a: string, b: string) => words(a, b).map((w) => [w.kind, w.text]);
same(marked("approved by a manager. Then posted.", "approved by a finance supervisor. Then posted."),
  [["same", "approved by a "], ["del", "manager. "], ["add", "finance supervisor. "], ["same", "Then posted."]], "changed words");
same(marked("Posted by the clerk", "Posted by the clerk daily"), [["same", "Posted by the clerk"], ["add", "daily"]].map(([k, t], n) => [k, n ? t : "Posted by the clerk "]), "words added at the end");
same(marked("one two three", "four five six"), [["del", "one two three "], ["add", "four five six"]], "a rewrite is shown whole");
same(diff("a\nb\nc", "a\nx\nc").map((l) => `${l.kind} ${l.text}`), ["same a", "del b", "add x", "same c"], "lines still compared");
const value = (field: string, old_value: string | null, new_value: string | null, entry: number | null = null) =>
  valueKind({ ...e("item", "FR-1", field, old_value, new_value), entry });
same([value("status", "draft", "agreed"), value("review_flag", null, "why"), value("Post.java", "1 lines", "2 lines", 7),
  value("description", "a", "b"), value("title", "x", "y".repeat(61)), value("position", "4", "2")],
  ["tags", "flag", "file", "text", "text", "short"], "kinds of value");

console.log(`${checked} checks, ${failed} failed`);
if (failed) process.exit(1);

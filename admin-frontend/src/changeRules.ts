// How changes are dated, grouped and compared on screen. Free of React, so checks/changes.check.ts can run it with node.

import { compare, type Line } from "./diff.ts";

/** The time the database gave, such as "2027-01-01 14:32:00.12+00". */
export const at = (value: string) => new Date(value.replace(" ", "T").replace(/([+-]\d{2})$/, "$1:00"));

const sameDay = (a: Date, b: Date) => a.toDateString() === b.toDateString();
const plural = (n: number, unit: string) => `${n} ${unit}${n === 1 ? "" : "s"} ago`;

/** "Today · Friday, 1 January"; the year is said when it is not this one. */
export function dayLabel(time: Date, now: Date): string {
  const date = time.toLocaleDateString("en-GB", {
    day: "numeric", month: "long", year: time.getFullYear() === now.getFullYear() ? undefined : "numeric",
  });
  const name = `${time.toLocaleDateString("en-GB", { weekday: "long" })}, ${date}`;
  const yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1);
  if (sameDay(time, now)) return `Today · ${name}`;
  return sameDay(time, yesterday) ? `Yesterday · ${name}` : name;
}

/** How long ago for today; on an older day the clock time, as the day is in the heading above. */
export function timeLabel(time: Date, now: Date): string {
  const minutes = Math.floor((now.getTime() - time.getTime()) / 60000);
  if (minutes < 1) return "just now";
  if (minutes < 60) return plural(minutes, "min");
  if (sameDay(time, now)) return plural(Math.floor(minutes / 60), "hour");
  return time.toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" });
}

/** Items already in day order, cut where the day changes. */
export function byDay<T extends { created_at: string }>(changes: T[], now: Date): { day: string; changes: T[] }[] {
  const days: { day: string; changes: T[] }[] = [];
  for (const change of changes) {
    const day = dayLabel(at(change.created_at), now);
    if (days[days.length - 1]?.day !== day) days.push({ day, changes: [] });
    days[days.length - 1].changes.push(change);
  }
  return days;
}

type Entry = { entity: string; code: string; title: string | null; field: string; old_value: string | null; new_value: string | null };

export type Action = "created" | "changed" | "removed";

/** What one change did to one object. `fields` leaves out what the heading already says. */
export type Touched<E extends Entry> = { first: E; action: Action; title: string | null; status: string | null; fields: E[] };

/** The field that is recorded only, or from nothing, when a thing of this kind is new. */
const NEW_WITH: Record<string, string> = { item: "type", link: "status", module: "name", release: "name", doc: "title", document: "title" };

/** Services, screens and menu entries say it themselves, in a field named as they are. */
const marker = (e: Entry) => e.field === e.entity && ["service", "screen", "menu"].includes(e.entity);

function actionOf(entries: Entry[]): Action {
  const said = entries.find(marker);
  if (said) return said.new_value === "created" ? "created" : "removed";
  if (entries.some((e) => e.entity === "doc" && e.field === "page" && e.new_value === "removed")) return "removed";
  return entries.some((e) => e.field === NEW_WITH[e.entity] && e.old_value === null) ? "created" : "changed";
}

/** A change's entries, gathered by what they are about, in the order first met. */
export function byObject<E extends Entry>(entries: E[]): Touched<E>[] {
  const objects = new Map<string, E[]>();
  for (const entry of entries) {
    const key = `${entry.entity} ${entry.code}`;
    const known = objects.get(key);
    if (known) known.push(entry);
    else objects.set(key, [entry]);
  }
  return [...objects.values()].map((own) => {
    const action = actionOf(own);
    const value = (field: string) => own.find((e) => e.field === field);
    // A removed menu entry's title is the value it had.
    const removed = own.find((e) => marker(e) && e.entity === "menu" && e.new_value === "removed");
    const title = own[0].title ?? value("title")?.new_value ?? removed?.old_value ?? null;
    const status = action === "created" ? value("status")?.new_value ?? null : null;
    const fields = own.filter((e) => !marker(e)
      && !(action === "created" && e.field === "status")
      && !(action === "created" && e.field === "title" && e.new_value === title));
    return { first: own[0], action, title, status, fields };
  });
}

/** The lines an open change takes: one for a new object, whose fields wait, else one for each field. */
export const lines = (objects: Touched<Entry>[]) =>
  objects.reduce((sum, o) => sum + (o.action === "created" ? 1 : Math.max(1, o.fields.length)), 0);

/** With less than this share of words kept, two texts are shown whole: a mix of scraps cannot be read. */
const KEPT = 0.3;

/** Two texts as one, the words removed and added marked. Neighbours of one kind are joined. */
export function words(before: string, after: string): Line[] {
  const split = (text: string) => text.match(/\S+\s*/g) ?? [];
  const a = split(before);
  const b = split(after);
  const all = compare(a, b, (word) => word.trimEnd());
  const kept = all.filter((w) => w.kind === "same").length;
  if (kept < KEPT * Math.max(a.length, b.length)) {
    return [{ kind: "del", text: `${before.trimEnd()} ` }, { kind: "add", text: after }];
  }
  const joined: Line[] = [];
  for (const word of all) {
    const last = joined[joined.length - 1];
    // A removed word that ended the old text has no space after it.
    if (last?.kind === "del" && word.kind !== "del" && !/\s$/.test(last.text)) last.text += " ";
    if (last?.kind === word.kind) last.text += word.text;
    else joined.push({ ...word });
  }
  return joined;
}

/** How an entry's values are best shown. */
export function valueKind(e: Entry & { entry: number | null }): "tags" | "flag" | "file" | "text" | "short" {
  if (e.entry !== null) return "file";
  if (["status", "priority", "release", "experience.status"].includes(e.field)) return "tags";
  if (e.field === "review_flag") return "flag";
  const long = Math.max(e.old_value?.length ?? 0, e.new_value?.length ?? 0) > 60;
  return long || e.field === "description" ? "text" : "short";
}

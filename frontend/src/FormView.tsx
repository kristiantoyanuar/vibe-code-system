import { Button, Checkbox, InlineNotification, Select, SelectItem, SkeletonText, TextArea, TextInput } from "@carbon/react";
import { useEffect, useState, type FormEvent } from "react";
import { screenHash } from "./pages";
import { call, valueAt, type FormPage, type Input, type Params } from "./screenData";

type Values = Record<string, string | boolean>;

const empty = (field: Input): string | boolean => (field.type === "checkbox" ? false : "");

/** Creates or edits one record. The values are sent to the submit API as a JSON object. */
export function FormView({ page, params }: { page: FormPage; params: Params }) {
  const [values, setValues] = useState<Values>();
  const [problem, setProblem] = useState("");
  const [missing, setMissing] = useState<string[]>([]);
  const [saved, setSaved] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    const start: Values = Object.fromEntries(page.fields.map((field) => [field.name, empty(field)]));
    setSaved(false);
    if (!page.load) {
      setValues(start);
      return;
    }
    setValues(undefined);
    call(page.load.api, params).then(
      (record) => {
        for (const field of page.fields) {
          const value = valueAt(record, field.name);
          if (value !== undefined && value !== null) start[field.name] = field.type === "checkbox" ? value === true : String(value);
        }
        setValues(start);
      },
      (error: Error) => setProblem(error.message),
    );
  }, [page, params]);

  const set = (name: string, value: string | boolean) => {
    setValues({ ...values!, [name]: value });
    setMissing(missing.filter((each) => each !== name));
    setSaved(false);
  };

  async function submit(event: FormEvent) {
    event.preventDefault();
    const lacking = page.fields.filter((field) => field.required && field.type !== "checkbox" && values![field.name] === "").map((field) => field.name);
    setMissing(lacking);
    if (lacking.length) return;
    const body: Record<string, unknown> = {};
    for (const field of page.fields) {
      const value = values![field.name];
      if (value === "") continue;
      body[field.name] = field.type === "number" ? Number(value) : value;
    }
    setBusy(true);
    setProblem("");
    try {
      const answer = await call(page.submit.api, params, body);
      if (page.submit.open) {
        const id = valueAt(answer, "id");
        location.hash = screenHash(page.submit.open, id === undefined || id === null ? {} : { id: String(id) });
      } else setSaved(true);
    } catch (error) {
      setProblem((error as Error).message);
    }
    setBusy(false);
  }

  if (!values) return problem ? <InlineNotification kind="error" lowContrast hideCloseButton title={problem} /> : <SkeletonText paragraph lineCount={4} />;

  return (
    <form className="screen-form" onSubmit={submit} noValidate>
      {problem && <InlineNotification kind="error" lowContrast hideCloseButton title={problem} />}
      {saved && <InlineNotification kind="success" lowContrast hideCloseButton title="Saved" />}
      {page.fields.map((field) => {
        const common = {
          id: `field-${field.name}`,
          labelText: field.required ? `${field.label} (required)` : field.label,
          helperText: field.help,
          invalid: missing.includes(field.name),
          invalidText: "This is required",
        };
        const value = values[field.name];
        switch (field.type) {
          case "checkbox":
            return <Checkbox key={field.name} id={common.id} labelText={field.label} checked={value === true} onChange={(_, { checked }) => set(field.name, checked)} />;
          case "textarea":
            return <TextArea key={field.name} {...common} maxLength={field.max} value={String(value)} onChange={(e) => set(field.name, e.target.value)} />;
          case "select":
            return (
              <Select key={field.name} {...common} value={String(value)} onChange={(e) => set(field.name, e.target.value)}>
                <SelectItem value="" text="" />
                {field.options?.map((option) => <SelectItem key={option} value={option} text={option} />)}
              </Select>
            );
          default:
            return <TextInput key={field.name} {...common} type={field.type} maxLength={field.max} value={String(value)} onChange={(e) => set(field.name, e.target.value)} />;
        }
      })}
      <Button type="submit" disabled={busy}>
        {page.submit.label ?? "Save"}
      </Button>
    </form>
  );
}

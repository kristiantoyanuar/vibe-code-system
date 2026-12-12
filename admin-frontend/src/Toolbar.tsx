import { Button, Popover, PopoverContent, Tag, Toggletip, ToggletipButton, ToggletipContent } from "@carbon/react";
import { Filter, Information, SettingsAdjust } from "@carbon/icons-react";
import { useEffect, useRef, useState, type ReactNode } from "react";

/** One row of controls above a page: what is used every day stays in it, the rest is behind a button. */
export const Toolbar = ({ children }: { children: ReactNode }) => <div className="toolbar">{children}</div>;

type MenuProps = { label: string; kind: "filters" | "view"; count?: number; children: ReactNode };

/** A button that opens a small panel of controls, with a count of what is set in it. */
export function Menu({ label, kind, count = 0, children }: MenuProps) {
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  // Closed by a click outside, as a menu is.
  useEffect(() => {
    if (!open) return;
    const away = (e: MouseEvent) => !box.current?.contains(e.target as Node) && setOpen(false);
    const escape = (e: KeyboardEvent) => e.key === "Escape" && setOpen(false);
    addEventListener("mousedown", away);
    addEventListener("keydown", escape);
    return () => {
      removeEventListener("mousedown", away);
      removeEventListener("keydown", escape);
    };
  }, [open]);

  return (
    <div ref={box} className="toolbar__menu">
      <Popover open={open} align={kind === "view" ? "bottom-end" : "bottom-start"} dropShadow highContrast={false} onRequestClose={() => setOpen(false)}>
        <Button
          kind="ghost"
          size="sm"
          renderIcon={kind === "filters" ? Filter : SettingsAdjust}
          aria-expanded={open}
          onClick={() => setOpen(!open)}
        >
          {label}
          {count > 0 && <Tag as="span" size="sm" type="blue" className="toolbar__count">{count}</Tag>}
        </Button>
        <PopoverContent className="toolbar__panel">{open && children}</PopoverContent>
      </Popover>
    </div>
  );
}

/** Words that explain a page, out of the way until they are wanted. */
export function Info({ label, children }: { label: string; children: ReactNode }) {
  return (
    <Toggletip align="bottom-end">
      <ToggletipButton label={label}><Information /></ToggletipButton>
      <ToggletipContent>{children}</ToggletipContent>
    </Toggletip>
  );
}

/** A narrowing that is set, shown so that it can be seen and removed. */
export const Chip = ({ text, onClear }: { text: string; onClear: () => void }) => (
  <Tag type="blue" size="md" filter onClose={onClear}>{text}</Tag>
);

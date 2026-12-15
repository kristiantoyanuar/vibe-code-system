import { Button } from "@carbon/react";
import { Close } from "@carbon/icons-react";
import { useEffect, type ReactNode } from "react";

/**
 * Clears the chosen item from the address (#tab/item?view becomes #tab?view) and the settings that belong to it.
 * A page whose address has a path of its own (#datamodel/tables) keeps it.
 */
export function closeDetail(drop: string[] = [], keepPath = false) {
  const [path, query = ""] = location.hash.slice(1).split("?");
  const params = new URLSearchParams(query);
  drop.forEach((key) => params.delete(key));
  const [tab, ...rest] = path.split("/");
  location.hash = `#${keepPath ? [tab, ...rest].join("/") : tab}${params.size ? `?${params}` : ""}`;
}

type Props = { open: boolean; onClose: () => void; wide?: boolean; className?: string; label: string; children: ReactNode };

/**
 * The details of the chosen row, sliding in from the right over the list. The list stays usable beside it: another
 * row changes what the drawer shows. It closes with the button or the Escape key.
 */
export function Drawer({ open, onClose, wide = false, className, label, children }: Props) {
  useEffect(() => {
    if (!open) return;
    const escape = (e: KeyboardEvent) => {
      // Escape that closes a menu or a text field's own suggestions is not for the drawer.
      if (e.key !== "Escape" || document.querySelector(".toolbar__menu .cds--popover--open, .cds--list-box--expanded")) return;
      onClose();
    };
    addEventListener("keydown", escape);
    return () => removeEventListener("keydown", escape);
  }, [open, onClose]);

  if (!open) return null;
  return (
    <aside className={["drawer", wide && "drawer--wide", className].filter(Boolean).join(" ")} aria-label={label}>
      <div className="drawer__bar">
        <Button kind="ghost" size="sm" hasIconOnly renderIcon={Close} iconDescription="Close details" tooltipPosition="left" onClick={onClose} />
      </div>
      <div className="drawer__body">{children}</div>
    </aside>
  );
}

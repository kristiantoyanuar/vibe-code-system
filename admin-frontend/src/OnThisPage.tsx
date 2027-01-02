import { ListBulleted, Pin, PinFilled } from "@carbon/icons-react";
import { useEffect, useMemo, useRef, useState, type RefObject } from "react";

// The sections of the page being read. The list floats at the right and shows while the page scrolls or the pointer
// is on it; pinned, it stays beside the text; where the reader is narrow it is folded into the top of the page
// (style.scss). The headings are read from the drawn page, which already has their names.

type Section = { slug: string; text: string; sub: boolean };

export const findSection = (root: ParentNode | null | undefined, slug: string) =>
  root?.querySelector<HTMLElement>(`[data-section="${CSS.escape(slug)}"]`);

/** The two highest heading levels of the drawn text, and which of them is being read. */
export function useSections(root: RefObject<HTMLElement | null>, drawn: string | undefined) {
  const [sections, setSections] = useState<Section[]>([]);
  const [current, setCurrent] = useState("");

  useEffect(() => {
    const headings = [...(root.current?.querySelectorAll<HTMLElement>(".prose :is(h3, h4)[data-section]") ?? [])];
    setSections(headings.map((h) => ({ slug: h.dataset.section!, text: h.textContent ?? "", sub: h.tagName === "H4" })));
    const mark = () => {
      // At the end of the page the last headings cannot reach the top.
      const end = scrollY > 0 && scrollY + innerHeight >= document.documentElement.scrollHeight - 2;
      const passed = headings.filter((h) => h.getBoundingClientRect().top < (end ? innerHeight : 120));
      setCurrent((passed.pop() ?? headings[0])?.dataset.section ?? "");
    };
    mark();
    addEventListener("scroll", mark, { passive: true });
    return () => removeEventListener("scroll", mark);
  }, [drawn]);

  return { sections, current };
}

/**
 * Links to the sections of the page at `href`, and the going to the one the address names (`at`). `drawn` is the
 * page's text once it is there.
 */
export function useSectionLinks(root: RefObject<HTMLElement | null>, href: string, at: string | null, loaded: boolean) {
  const links = useMemo(() => {
    const address = (slug: string) => `${href}${href.includes("?") ? "&" : "?"}at=${encodeURIComponent(slug)}`;
    return {
      address,
      go: (slug: string) => {
        const heading = findSection(root.current, slug);
        if (!heading) return;
        // The address can be copied, without making a step for the Back button.
        window.history.replaceState(null, "", address(slug));
        heading.scrollIntoView();
        heading.focus({ preventScroll: true });
      },
    };
  }, [root, href]);
  // An address naming a section goes there. Pictures and diagrams above it may still be growing, so it is held
  // there for a moment, until the person does something.
  useEffect(() => {
    const article = root.current;
    if (!at || !article) return;
    const go = () => findSection(article, at)?.scrollIntoView();
    const sizes = new ResizeObserver(go);
    sizes.observe(article);
    const done = () => sizes.disconnect();
    const events = ["wheel", "touchstart", "keydown", "pointerdown"];
    events.forEach(e => addEventListener(e, done, { once: true, passive: true }));
    const timer = setTimeout(done, 3000);
    return () => {
      done();
      clearTimeout(timer);
      events.forEach(e => removeEventListener(e, done));
    };
  }, [at, loaded]);
  return links;
}

type Props = { sections: Section[]; current: string; address: (slug: string) => string; choose: (slug: string) => void };

export function SectionList({ sections, current, address, choose }: Props) {
  return (
    <ul className="sections">
      {sections.map((s) => (
        <li key={s.slug}>
          <a href={address(s.slug)} className={s.sub ? "sections__sub" : undefined} aria-current={s.slug === current ? "location" : undefined}
            onClick={(e) => { e.preventDefault(); choose(s.slug); }}>
            {s.text}
          </a>
        </li>
      ))}
    </ul>
  );
}

// Kept in this browser, as the side menu is.
const PINNED = "admin.documents.sectionsPinned";

export function SectionPanel(props: Props) {
  const [pinned, setPinned] = useState(() => localStorage.getItem(PINNED) === "true");
  // Opened by its button, for a touch screen, which has no pointer to rest on it.
  const [held, setHeld] = useState(false);
  const [scrolled, setScrolled] = useState(false);
  const timer = useRef(0);

  useEffect(() => {
    const moved = () => {
      setScrolled(true);
      clearTimeout(timer.current);
      timer.current = window.setTimeout(() => setScrolled(false), 1500);
    };
    addEventListener("scroll", moved, { passive: true });
    return () => {
      removeEventListener("scroll", moved);
      clearTimeout(timer.current);
    };
  }, []);

  const pin = () => {
    setPinned(!pinned);
    setHeld(false);
    localStorage.setItem(PINNED, String(!pinned));
  };
  const name = pinned ? "Unpin: show only while scrolling" : "Pin beside the text";

  return (
    <nav className={["onpage", pinned && "onpage--pinned", (held || scrolled) && "onpage--shown"].filter(Boolean).join(" ")} aria-label="On this page"
      onKeyDown={(e) => { if (e.key === "Escape") { setHeld(false); (document.activeElement as HTMLElement).blur(); } }}>
      <button type="button" className="onpage__tab" aria-label="On this page" aria-expanded={held} onClick={() => setHeld(!held)}>
        <ListBulleted />
      </button>
      <div className="onpage__panel">
        <div className="onpage__head">
          <span>On this page</span>
          <button type="button" className="onpage__pin" aria-label={name} title={name} onClick={pin}>
            {pinned ? <PinFilled /> : <Pin />}
          </button>
        </div>
        <SectionList {...props} choose={(slug) => { setHeld(false); props.choose(slug); }} />
      </div>
    </nav>
  );
}

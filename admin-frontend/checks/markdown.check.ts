// Checks how written text is read (src/markdownRules.ts). A plain program, like coverage.check.ts:
//   node admin-frontend/checks/markdown.check.ts
import { diagramSource, headings, link, pictureAddress, pictureProblem, slug, type Node } from "../src/markdownRules.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

const heading = (depth: number, text: string): Node => ({ type: "heading", depth, children: [{ type: "text", value: text }] });
const levels = (title: string | undefined, ...children: Node[]) => {
  const tree: Node = { type: "root", children };
  headings(title)(tree);
  return tree.children!.map((h) => h.data?.hName);
};

same(levels("Guide", heading(1, "Guide"), heading(2, "Layout"), heading(3, "Spacing")), ["h3", "h4"], "repeated title is dropped");
same(levels("Guide", heading(1, "Guide"), heading(1, "Part"), heading(2, "Layout")), ["h3", "h4"], "# and ## stay apart");
same(levels("Guide", heading(2, "Layout"), heading(3, "Spacing")), ["h3", "h4"], "text that starts at ##");
same(levels(undefined, heading(1, "Guide"), heading(2, "Layout")), ["h3", "h4"], "no title to repeat");
same(levels("Guide", heading(1, "Other"), heading(6, "Deep")), ["h3", "h6"], "never below h6");
same(levels("Guide"), [], "no headings");

const documents = new Set(["layout"]);
same(link("doc:layout", documents), { kind: "document", href: "#documents/layout" }, "document link");
same(link("doc:layout", documents, "#guide"), { kind: "document", href: "#guide/layout" }, "link between guide pages");
same(link("doc:gone", documents), { kind: "missing" }, "missing document");
same(link("doc:layout"), { kind: "text" }, "document link outside the workspace");
same(link("https://example.com", documents), { kind: "external", href: "https://example.com" }, "web link");
same(link("#layout", documents), { kind: "section", slug: "layout" }, "link to a section");
same(link("#Caf%C3%A9", documents), { kind: "section", slug: "café" }, "encoded section name");
same(link("#50%", documents), { kind: "section", slug: "50%" }, "a lone percent sign");
same(link("#"), { kind: "text" }, "an empty anchor");
same(slug(" Dates, numbers & money "), "dates-numbers--money", "name as GitHub makes it");
same(slug("Überblick 2.0"), "überblick-20", "letters of other languages stay");
const repeated: Node = { type: "root", children: [heading(2, "Use"), heading(2, "Use"), heading(2, "Use-1"), heading(2, "!")] };
headings()(repeated);
same(repeated.children!.map((h) => h.data?.hProperties?.["data-section"]), ["use", "use-1", "use-1-1", "section"], "repeated names differ");
same(link("other.md", documents), { kind: "text" }, "relative link");
same(link("", documents), { kind: "text" }, "address that was taken out as unsafe");
same(link("#noter1-fn-1"), { kind: "footnote", id: "noter1-fn-1" }, "footnote");

same(pictureProblem("https://example.com/a.png"), "", "https picture");
same(pictureProblem("http://example.com/a.png") !== "", true, "http picture");
same(pictureProblem("a.png") !== "", true, "relative picture");
const id = "a".repeat(64);
same(pictureProblem(`image:${id}`), "", "stored picture");
same(pictureAddress(`image:${id}`), `/admin-api/document-images/${id}`, "where a stored picture is read");
same(pictureAddress("https://example.com/a.png"), "https://example.com/a.png", "web picture keeps its address");
same(pictureProblem("image:../users") !== "", true, "not a stored picture's name");

const block = (language: string) => ({ children: [{ tagName: "code", properties: { className: [language] }, children: [{ value: "graph" }] }] });
same(diagramSource(block("language-mermaid")), "graph", "mermaid block");
same(diagramSource(block("language-js")), null, "other code");
same(diagramSource({ children: [{ tagName: "code", children: [{ value: "x" }] }] }), null, "code with no language");

console.log(`${checked} checks, ${failed} failed`);
if (failed) process.exit(1);

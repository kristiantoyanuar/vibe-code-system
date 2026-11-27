import type { ReactNode } from "react";

// A small Java highlighter, enough for reading code. Everything becomes React text, never HTML.

const KEYWORDS =
  "abstract|assert|boolean|break|byte|case|catch|char|class|const|continue|default|do|double|else|enum|extends|false|" +
  "final|finally|float|for|if|implements|import|instanceof|int|interface|long|native|new|null|package|permits|private|" +
  "protected|public|record|return|sealed|short|static|super|switch|synchronized|this|throw|throws|transient|true|try|" +
  "var|void|volatile|while|yield";

// Order matters: a keyword inside a comment or a string is not a keyword.
const TOKEN = new RegExp(
  [
    /\/\*[\s\S]*?(?:\*\/|$)|\/\/.*/.source, // comment
    /"""(?:\\[\s\S]|[^\\])*?(?:"""|$)|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'/.source, // string
    /@[A-Za-z_]\w*/.source, // annotation
    `\\b(?:${KEYWORDS})\\b`,
    /\b\d[\d_]*(?:\.\d+)?[LlFfDd]?\b/.source, // number
    /\b[A-Z]\w*\b/.source, // type or constant
  ]
    .map((part) => `(${part})`)
    .join("|"),
  "g",
);

const KINDS = ["comment", "string", "annotation", "keyword", "number", "type"];

function highlight(code: string): ReactNode[] {
  const parts: ReactNode[] = [];
  let end = 0;
  for (const found of code.matchAll(TOKEN)) {
    parts.push(code.slice(end, found.index));
    const kind = KINDS[found.slice(1).findIndex((group) => group !== undefined)];
    parts.push(<span key={found.index} className={kind}>{found[0]}</span>);
    end = found.index + found[0].length;
  }
  parts.push(code.slice(end));
  return parts;
}

/** A file with line numbers. Long lines scroll sideways, so that the numbers stay beside their lines. */
export function Code({ code }: { code: string }) {
  const text = code.replace(/\r\n/g, "\n").replace(/\n$/, "");
  return (
    <div className="code">
      <pre className="numbers" aria-hidden="true">{text.split("\n").map((_, i) => i + 1).join("\n")}</pre>
      <pre><code>{highlight(text)}</code></pre>
    </div>
  );
}

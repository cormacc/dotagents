/**
 * Review-notes contract between pi-review.el and the /review command.
 *
 * Emacs writes the notes file; pi parses it and builds the prompt, so the
 * prompt wording stays in testable TypeScript. The format is documented in
 * README.md section "Review notes file".
 */

export type ReviewIntent = "FIX" | "DISCUSS";
export type ReviewSide = "added" | "deleted";
export type ReviewStatus = "pending" | "done" | "cancelled";

export type ReviewNote =
  | { kind: "review"; intent: ReviewIntent; body: string }
  | { kind: "file"; intent: ReviewIntent; path: string; body: string }
  | {
      kind: "line";
      intent: ReviewIntent;
      path: string;
      start: number;
      end: number;
      side?: ReviewSide;
      body: string;
    };

export interface ParsedReviewNotes {
  root?: string;
  scope?: string;
  /** Undefined when the keyword is absent or holds an unknown value. */
  status?: ReviewStatus;
  notes: ReviewNote[];
}

const KEYWORD_RE = /^#\+(PI_REVIEW_ROOT|PI_REVIEW_SCOPE|PI_REVIEW_STATUS):[ \t]*(.*?)\s*$/i;
const HEADING_RE = /^\*[ \t]+(FIX|DISCUSS)[ \t]+(.+?)\s*$/;
const LOCATION_RE = /^(.+?)(?::(\d+)(?:-(\d+))?)?(?: \((added|deleted)\))?$/;
const STATUSES: ReadonlySet<string> = new Set(["pending", "done", "cancelled"]);

/** Org's escape: a body line that starts with `*` or `,*` carries one leading comma. */
function unescapeBodyLine(line: string): string {
  return /^,(,*\*)/.test(line) ? line.slice(1) : line;
}

function trimBlankLines(lines: string[]): string {
  let start = 0;
  let end = lines.length;
  while (start < end && lines[start].trim() === "") start++;
  while (end > start && lines[end - 1].trim() === "") end--;
  return lines.slice(start, end).join("\n");
}

function parseHeading(intent: ReviewIntent, location: string, body: string): ReviewNote | null {
  if (location === "REVIEW") return { kind: "review", intent, body };
  const m = LOCATION_RE.exec(location);
  if (!m) return null;
  const [, path, start, end, side] = m;
  if (start === undefined) {
    // A side without a line number is not a location that Emacs writes.
    return side ? null : { kind: "file", intent, path, body };
  }
  const startLine = Number(start);
  const endLine = end === undefined ? startLine : Number(end);
  if (endLine < startLine) return null;
  return {
    kind: "line",
    intent,
    path,
    start: startLine,
    end: endLine,
    ...(side ? { side: side as ReviewSide } : {}),
    body,
  };
}

/**
 * Parse a notes file. Keywords count only before the first heading. A heading
 * whose location does not parse is skipped, so a hand edit cannot turn into a
 * wrongly anchored note.
 */
export function parseNotes(content: string): ParsedReviewNotes {
  const result: ParsedReviewNotes = { notes: [] };
  let current: { intent: ReviewIntent; location: string; lines: string[] } | null = null;
  let seenHeading = false;

  const flush = () => {
    if (!current) return;
    const note = parseHeading(current.intent, current.location, trimBlankLines(current.lines));
    if (note) result.notes.push(note);
    current = null;
  };

  for (const line of content.split(/\r?\n/)) {
    if (/^\*+[ \t]/.test(line)) {
      flush();
      seenHeading = true;
      const m = HEADING_RE.exec(line);
      // A heading of another form ends the previous note and starts no note.
      current = m ? { intent: m[1] as ReviewIntent, location: m[2], lines: [] } : null;
      continue;
    }
    if (current) {
      current.lines.push(unescapeBodyLine(line));
      continue;
    }
    if (seenHeading) continue;
    const k = KEYWORD_RE.exec(line);
    if (!k) continue;
    const key = k[1].toUpperCase();
    const value = k[2];
    if (key === "PI_REVIEW_ROOT") result.root = value;
    else if (key === "PI_REVIEW_SCOPE") result.scope = value;
    else if (STATUSES.has(value.toLowerCase())) result.status = value.toLowerCase() as ReviewStatus;
  }
  flush();
  return result;
}

/** Review-wide notes, then file notes by path, then line notes by path, line and side. */
export function sortNotes(notes: ReviewNote[]): ReviewNote[] {
  const rank = { review: 0, file: 1, line: 2 } as const;
  return notes
    .map((note, index) => ({ note, index }))
    .sort((a, b) => {
      const x = a.note;
      const y = b.note;
      if (x.kind !== y.kind) return rank[x.kind] - rank[y.kind];
      if (x.kind !== "review" && y.kind !== "review" && x.path !== y.path) return x.path < y.path ? -1 : 1;
      if (x.kind === "line" && y.kind === "line") {
        if (x.start !== y.start) return x.start - y.start;
        if (x.end !== y.end) return x.end - y.end;
      }
      return a.index - b.index;
    })
    .map(({ note }) => note);
}

export function formatLocation(note: ReviewNote): string {
  if (note.kind === "review") return "REVIEW";
  if (note.kind === "file") return note.path;
  const lines = note.start === note.end ? `${note.start}` : `${note.start}-${note.end}`;
  return `${note.path}:${lines}${note.side ? ` (${note.side})` : ""}`;
}

const PREAMBLES: Record<"fix" | "discuss" | "mixed", string> = {
  fix: "Address each review note below by changing the code. Each note names the location it refers to.",
  discuss:
    "Discuss each review note below. Do not edit any file: answer each point, and propose changes in prose only.",
  mixed:
    "Address each FIX note below by changing the code. Answer each DISCUSS note in prose only, and do not edit any file for it.",
};

function bullet(note: ReviewNote, mixed: boolean): string {
  const tag = note.intent === "FIX" ? "[FIX]" : mixed ? "[DISCUSS: no edits]" : "[DISCUSS]";
  const where = note.kind === "review" ? "" : ` ${formatLocation(note)}`;
  const [first, ...rest] = (note.body || "(no comment)").split("\n");
  const head = `- ${tag}${where}: ${first}`;
  return [head, ...rest.map((line) => (line ? `  ${line}` : ""))].join("\n");
}

/**
 * Build the prompt for the notes, or return null when there are none. The
 * caller stages the prompt in pi's editor; it never sends it.
 */
export function composeReviewPrompt(parsed: Pick<ParsedReviewNotes, "notes" | "root" | "scope">): string | null {
  const notes = sortNotes(parsed.notes);
  if (notes.length === 0) return null;
  const hasFix = notes.some((n) => n.intent === "FIX");
  const hasDiscuss = notes.some((n) => n.intent === "DISCUSS");
  const mixed = hasFix && hasDiscuss;
  const parts: string[] = [PREAMBLES[mixed ? "mixed" : hasFix ? "fix" : "discuss"]];
  const context = [
    parsed.scope ? `Scope: ${parsed.scope}` : null,
    parsed.root ? `Repository: ${parsed.root}` : null,
  ].filter((line): line is string => line !== null);
  if (context.length) parts.push(context.join("\n"));
  const groups: [string, ReviewNote["kind"]][] = [
    ["Review-wide:", "review"],
    ["Files:", "file"],
    ["Lines:", "line"],
  ];
  for (const [title, kind] of groups) {
    const group = notes.filter((n) => n.kind === kind);
    if (group.length) parts.push([title, ...group.map((n) => bullet(n, mixed))].join("\n"));
  }
  return parts.join("\n\n");
}

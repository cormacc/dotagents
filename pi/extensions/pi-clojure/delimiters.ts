import parinfer from "parinfer";

const CLOSER: Record<string, string> = { "(": ")", "[": "]", "{": "}" };

/** `unclosed`: the text ends inside a form; `closer`: a closer matches no opener; `string`: a string never ends. */
export interface Fault {
  kind: "unclosed" | "closer" | "string";
  /** 1-based position of the unclosed opener, the wrong closer, or the opening quote. */
  line: number;
  column: number;
  text: string;
}

interface Scan {
  fault?: Fault;
  /** Openers without a closer when the scan stopped, outermost first. */
  open: Array<{ ch: string; index: number }>;
  /** Start of the last top-level form that the scan reached. */
  formStart: number;
}

// Reads delimiters as the Clojure reader does: strings, regexes, comments and
// character literals such as `\(` hold none.
function scan(code: string, from = 0): Scan {
  const open: Scan["open"] = [];
  let formStart = from;
  const stop = (kind: Fault["kind"], index: number): Scan => {
    const before = code.slice(0, index);
    const line = before.split("\n").length;
    return { fault: { kind, line, column: index - before.lastIndexOf("\n"), text: code[index] }, open, formStart };
  };

  for (let i = from; i < code.length; i++) {
    const ch = code[i];
    if (ch === "\\") {
      i++;
    } else if (ch === '"') {
      const quote = i;
      for (i++; i < code.length && code[i] !== '"'; i++) if (code[i] === "\\") i++;
      if (i >= code.length) return stop("string", quote);
    } else if (ch === ";" || (ch === "#" && code[i + 1] === "!")) {
      while (i < code.length && code[i] !== "\n") i++;
    } else if (CLOSER[ch]) {
      if (open.length === 0) formStart = i;
      open.push({ ch, index: i });
    } else if (ch === ")" || ch === "]" || ch === "}") {
      if (open.length === 0 || CLOSER[open[open.length - 1].ch] !== ch) return stop("closer", i);
      open.pop();
    }
  }
  return open.length > 0 ? stop("unclosed", open[open.length - 1].index) : { open, formStart };
}

export function findFault(code: string): Fault | undefined {
  return scan(code).fault;
}

export function describeFault({ kind, line, column, text }: Fault): string {
  const where = `line ${line}, column ${column}`;
  if (kind === "string") return `the string that starts at ${where} has no closing quote`;
  if (kind === "closer") return `\`${text}\` at ${where} does not match an open delimiter`;
  return `\`${text}\` at ${where} is not closed`;
}

export type Repair = { code: string } | { refused: string };

const closerCount = (line: string) => (line.match(/[)\]}]/g) ?? []).length;

// Parinfer derives every closer from the indentation, so in code whose layout it
// reads differently it also moves closers that were correct. A repair of a real
// fault only adds closers, or only removes them.
function repairForm(form: string): string | undefined {
  const result = parinfer.indentMode(form);
  if (!result.success || scan(result.text).fault) return undefined;
  const before = form.split("\n");
  const after = result.text.split("\n");
  const deltas = after.map((line, i) => closerCount(line) - closerCount(before[i] ?? ""));
  if (deltas.some((d) => d > 0) && deltas.some((d) => d < 0)) return undefined;
  return result.text;
}

/**
 * Repairs closing delimiters from the indentation. Changes only the top-level
 * forms that do not read; a form extends from one line with an unindented opener
 * to the next. Refuses when the indentation does not give one answer.
 */
export function repairDelimiters(code: string): Repair {
  let text = code;
  let from = 0;
  for (;;) {
    const { fault, formStart } = scan(text, from);
    if (!fault) return { code: text };
    // An early extra closer makes the next indented line look like a new form, so
    // the layout, not the scan, gives the start.
    let start = from;
    let end = text.length;
    for (const { index } of text.matchAll(/^(?=['`~@^#?_]*[(\[{])/gm)) {
      if (index <= formStart) start = Math.max(from, index);
      else {
        end = index;
        break;
      }
    }
    const form = text.slice(start, end);
    const repaired = scan(form).fault && repairForm(form);
    if (!repaired) return { refused: describeFault(fault) };
    text = text.slice(0, start) + repaired + text.slice(end);
    from = start + repaired.length;
  }
}

/**
 * Completes code that lacks only its last closing delimiters. Refuses every
 * other fault, and a cut-off that the indentation contradicts, because the
 * caller evaluates the result.
 */
export function closeCutOff(code: string): { code: string; added: string } | { refused: string } {
  const { fault, open } = scan(code);
  if (!fault) return { code, added: "" };
  const repair = fault.kind === "unclosed" ? repairDelimiters(code) : undefined;
  if (repair && "code" in repair) {
    const before = code.split("\n");
    const last = before.reduce((found, line, i) => (/^\s*[^\s;]/.test(line) ? i : found), 0);
    const onlyLast = repair.code.split("\n").every((line, i) => i === last || line === before[i]);
    if (onlyLast) return { code: repair.code, added: open.map(({ ch }) => CLOSER[ch]).reverse().join("") };
  }
  return { refused: describeFault(fault) };
}

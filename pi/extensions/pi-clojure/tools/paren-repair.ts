// SPDX-License-Identifier: EPL-2.0
// Copyright © 2026-present Marko Kocic <marko@euptera.com>

import {
  DEFAULT_MAX_BYTES,
  DEFAULT_MAX_LINES,
  defineTool,
  truncateHead,
} from "@earendil-works/pi-coding-agent";
import { Type } from "typebox";
import { describeFault, findFault, repairDelimiters } from "../delimiters";

function boundOutput(text: string) {
  return truncateHead(text, {
    maxLines: DEFAULT_MAX_LINES,
    maxBytes: DEFAULT_MAX_BYTES,
  });
}

export const parenRepairTool = defineTool({
  name: "clojure_paren_repair",
  label: "Clojure Paren Repair",
  description: "Fix unbalanced delimiters in Clojure, ClojureScript, and Babashka code from its indentation. Changes only the top-level forms that do not read, and refuses an ambiguous repair. Output is limited to pi's standard 2000 lines or 50KB.",
  promptSnippet: "Fix unbalanced delimiters in Clojure code",
  parameters: Type.Object({
    code: Type.String({ description: "Clojure code with potentially unbalanced delimiters" }),
    check: Type.Optional(
      Type.Boolean({ description: "Only check if delimiters are balanced, don't fix" }),
    ),
  }),

  async execute(_toolCallId, params, _signal, _onUpdate, _ctx) {
    const code = params.code;
    const fault = findFault(code);

    if (params.check) {
      return {
        content: [{ type: "text", text: fault ? `Code has unbalanced delimiters: ${describeFault(fault)}` : "Code has balanced delimiters" }],
        details: { balanced: !fault },
      };
    }

    if (!fault) {
      return {
        content: [{ type: "text", text: "Code is already balanced" }],
        details: { changed: false, balanced: true },
      };
    }

    const repair = repairDelimiters(code);
    if ("refused" in repair) {
      return {
        content: [{ type: "text", text: `Not repaired: ${repair.refused}. The indentation does not give one safe answer. Correct it by hand.` }],
        details: { changed: false, balanced: false },
      };
    }

    const output = `Fixed delimiters:\n\`\`\`clojure\n${repair.code}\n\`\`\``;
    const truncation = boundOutput(output);

    return {
      content: [{ type: "text", text: truncation.content }],
      details: { changed: true, balanced: true, truncation },
    };
  },
});

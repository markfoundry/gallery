// Where every line goes: the terminal and the markdown report, each line through the redactor first (the report is written
// from lines that were already redacted, and is redacted once more as it is written).

import { closeSync, openSync, writeSync } from 'node:fs';

/**
 * Output for one run: `say` (stdout), `warn` (stderr), `verdict(label, result)`, and `markdown(meta)` of all of it.
 * `redact()` gives the current redactor: it learns the secrets once the env file is read.
 */
export function makeOutput({ out, err, redact }) {
  const log = [];
  const results = [];
  const emit = (to, line) => {
    const s = redact()(line);
    to(`${s}\n`);
    log.push(s);
  };
  const say = (line) => emit(out, line);
  return {
    say,
    warn: (line) => emit(err, line),
    verdict(label, r) {
      const clean = { label, verdict: r.verdict, line: redact()(r.line), details: r.details.map((d) => redact()(d)) };
      results.push(clean);
      say(`${label.padEnd(16)} ${clean.verdict.padEnd(11)} ${clean.line}`);
      for (const d of clean.details) say(`    - ${d}`);
    },
    results,
    markdown(meta) {
      const cell = (s) => s.replace(/\|/g, '\\|');
      const head = ['# B2 check report', '', ...Object.entries(meta).map(([k, v]) => `- ${k}: ${v}`), ''];
      const table = results.length ? ['| Check | Verdict | Finding |', '|---|---|---|', ...results.map((r) => `| ${cell(r.label)} | ${r.verdict} | ${cell(r.line)} |`), ''] : [];
      const parts = results.flatMap((r) => [`## ${r.label}: ${r.verdict}`, '', r.line, '', ...r.details.map((d) => `- ${d}`), '']);
      const lines = ['## Output', '', '```', ...log, '```', ''];
      return [...head, ...table, ...parts, ...lines].map((l) => redact()(l)).join('\n');
    },
  };
}

/** Writes `text` to a new file at `path` (mode 0600); an existing file is never overwritten. */
export function writeNewFile(path, text) {
  const fd = openSync(path, 'wx', 0o600);
  try {
    writeSync(fd, text);
  } finally {
    closeSync(fd);
  }
}

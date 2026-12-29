// The command line. A value is never echoed in an error (one may be a pasted key); only flag names are.

import { Refusal } from './errors.mjs';

const VALUES = { '--env': 'env', '--env2': 'env2', '--report': 'report', '--only': 'only', '--origin': 'origin', '--save-link': 'saveLink', '--probe-link': 'probeLink', '--cleanup': 'cleanup' };
const SWITCHES = { '--dry-run': 'dryRun', '--help': 'help', '-h': 'help' };

/** How to run it, line by line. */
export const USAGE = [
  'usage: node tools/b2-check/check.mjs --env <file> [--report <file>] [--only <n|name>] [--origin <https origin>] [--dry-run]',
  '       node tools/b2-check/check.mjs --env <file> --env2 <file> --save-link <file> [--report <file>]',
  '       node tools/b2-check/check.mjs --probe-link <file> [--report <file>]',
  '       node tools/b2-check/check.mjs --env <file> --cleanup check-<12 hex>/ [--report <file>]',
];

/** The options of `argv`, checked for a mode that makes sense; refused with plain words otherwise. */
export function parseArgs(argv) {
  const o = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const name = SWITCHES[a] ?? VALUES[a];
    if (!name) throw new Refusal(/^--?[a-z0-9-]{1,20}$/.test(a) ? `unknown flag ${a}` : 'a value with no flag before it');
    if (o[name] !== undefined) throw new Refusal(`${a} given twice`);
    if (SWITCHES[a]) {
      o[name] = true;
      continue;
    }
    if (argv[i + 1] === undefined || argv[i + 1].startsWith('--')) throw new Refusal(`${a} needs a value`);
    o[name] = argv[++i];
  }
  if (o.help) return o;
  const modes = ['saveLink', 'probeLink', 'cleanup'].filter((m) => o[m] !== undefined);
  if (modes.length > 1) throw new Refusal('--save-link, --probe-link and --cleanup are separate runs');
  if (o.dryRun && modes.length) throw new Refusal('--dry-run goes with a check run only');
  if ((o.only !== undefined || o.origin !== undefined) && modes.length) throw new Refusal('--only and --origin go with a check run only');
  if (o.probeLink === undefined && o.env === undefined) throw new Refusal('--env <file> is needed');
  if (o.probeLink !== undefined && (o.env !== undefined || o.env2 !== undefined)) throw new Refusal('--probe-link needs no env file');
  if ((o.env2 !== undefined) !== (o.saveLink !== undefined)) throw new Refusal('--save-link and --env2 go together');
  o.origin ??= 'https://example.invalid';
  const origin = URL.canParse(o.origin) ? new URL(o.origin) : null;
  if (!origin || origin.protocol !== 'https:' || origin.origin !== o.origin) throw new Refusal('--origin must be an https origin, like https://example.invalid (no path, no trailing slash)');
  return o;
}

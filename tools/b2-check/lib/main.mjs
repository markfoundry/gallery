// The entry: arguments, the env files, the mode, the report. Everything the outside world gives (the transport, the clocks,
// the streams, Ctrl-C, the user id, randomness) comes in as an argument, so the tests drive the real code against a fake.

import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { dirname, resolve } from 'node:path';

import { parseArgs, USAGE } from './args.mjs';
import { pick } from './checks/index.mjs';
import { makeClient, PREFIX_RULE, realSleep } from './client.mjs';
import { readEnv } from './env.mjs';
import { GuardError, Refusal } from './errors.mjs';
import { probeLink, saveLink } from './linkmode.mjs';
import { redactor } from './redact.mjs';
import { makeOutput, writeNewFile } from './report.mjs';
import { finish, runChecks } from './run.mjs';
import { httpsTransport } from './transport.mjs';

/** Runs the command line `argv`; answers the exit code (2: refused before anything was sent). */
export async function main({ argv, transport = null, now = Date.now, sleep = realSleep, out = (s) => process.stdout.write(s), err = (s) => process.stderr.write(s), signals = process, uid = process.getuid(), random = randomBytes } = {}) {
  let redact = redactor();
  const io = makeOutput({ out, err, redact: () => redact });
  const known = { secrets: [], keyIds: [] };
  const learn = ({ secrets = [], keyIds = [] }) => {
    known.secrets.push(...secrets);
    known.keyIds.push(...keyIds);
    redact = redactor(known);
  };
  let own = null;
  const send = (req) => (transport ?? (own ??= httpsTransport()))(req);
  let o = null;
  let code;
  try {
    o = parseArgs(argv);
    if (o.help) {
      USAGE.forEach(io.say);
      return 0;
    }
    if (o.report !== undefined && existsSync(o.report)) throw new Refusal('the --report file exists; choose a new path');
    if (o.report !== undefined && !existsSync(dirname(resolve(o.report)))) throw new Refusal('the folder of the --report file does not exist');
    if (o.probeLink !== undefined) {
      code = await probeLink({ o, transport: send, uid, io, learn });
    } else {
      const env = readEnv(o.env, { uid });
      learn({ secrets: [env.secret], keyIds: [env.keyId] });
      const env2 = o.saveLink !== undefined ? readEnv(o.env2, { what: 'the --env2 file', uid, keysOnly: true, base: env }) : null;
      if (env2) learn({ secrets: [env2.secret], keyIds: [env2.keyId] });
      pick(o.only);
      if (o.saveLink !== undefined) code = await saveLink({ env, env2, o, transport: send, now, sleep, random, io });
      else if (o.cleanup !== undefined) code = await cleanupMode({ env, o, transport: send, now, sleep, io });
      else code = await runChecks({ env, o, transport: send, now, sleep, signals, random, io });
    }
  } catch (e) {
    const refused = e instanceof Refusal;
    io.warn(`b2-check: ${refused || e instanceof GuardError ? e.message : `stopped: ${e.message}`}`);
    if (refused) USAGE.forEach(io.warn);
    code = refused ? 2 : 1;
  } finally {
    own?.close();
  }
  if (o?.report !== undefined && code !== 2) {
    try {
      writeNewFile(o.report, io.markdown({ When: new Date(now()).toISOString(), Mode: modeOf(o), 'CORS origin': o.origin }));
      io.say('the report is written (mode 0600)');
    } catch (e) {
      io.warn(`b2-check: the report could not be written (${e.code ?? 'error'})`);
      code ||= 1;
    }
  }
  return code;
}

const modeOf = (o) => (o.saveLink !== undefined ? '--save-link' : o.probeLink !== undefined ? '--probe-link' : o.cleanup !== undefined ? '--cleanup' : o.dryRun ? '--dry-run' : o.only ? `--only ${o.only}` : 'every check');

async function cleanupMode({ env, o, transport, now, sleep, io }) {
  const prefix = o.cleanup.endsWith('/') ? o.cleanup : `${o.cleanup}/`;
  if (!PREFIX_RULE.test(prefix)) throw new Refusal('--cleanup takes a prefix of the form check-<12 hex>/');
  io.say(`b2-check --cleanup: prefix ${prefix}`);
  const r = await finish(makeClient({ env, prefix, transport, now, sleep }), io);
  return r.verdict === 'FAIL' ? 1 : 0;
}

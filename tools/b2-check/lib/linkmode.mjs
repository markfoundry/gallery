// The owner's manual test of whether deleting a key ends its links. `--save-link` uploads one small object under a fresh prefix,
// presigns it with the second key, checks the link works, and saves it to a new 0600 file (never printed; the object is kept).
// `--probe-link` reads that file back under the same rules as an env file and prints only the status the link gets now.

import { existsSync } from 'node:fs';

import { codeOf, desc, putObject } from './checks/common.mjs';
import { makeClient } from './client.mjs';
import { readSecretFile } from './env.mjs';
import { Refusal } from './errors.mjs';
import { writeNewFile } from './report.mjs';
import { finish, freshPrefix } from './run.mjs';
import { allowedUrl } from './transport.mjs';

/** How long a saved link lives, in seconds (a day: enough for the manual test). */
export const SAVED_LINK_LIFE = 86400;

/** `--save-link`: answers the exit code. */
export async function saveLink({ env, env2, o, transport, now, sleep, random, io }) {
  if (existsSync(o.saveLink)) throw new Refusal('the --save-link file exists; choose a new path');
  const prefix = freshPrefix(random);
  const client = makeClient({ env, prefix, transport, now, sleep });
  io.say(`b2-check --save-link: prefix ${prefix}`);
  const up = await putObject({ client, prefix }, 'link.bin', random(1024));
  io.say(`PUT of the object with the --env key: ${desc(up)}`);
  const url = up.status === 200 ? client.presignedUrl(`${prefix}link.bin`, SAVED_LINK_LIFE, env2) : null;
  const r = url ? await client.send({ url }) : null;
  if (r) io.say(`the link made with the --env2 key answers ${desc(r)}`);
  if (r?.status !== 200) {
    io.say('the link does not work now, so it is not saved; cleaning up');
    await finish(client, io);
    return 1;
  }
  writeNewFile(o.saveLink, `${url}\n`);
  io.say(`the link is saved (mode 0600, not shown) and lives ${SAVED_LINK_LIFE / 3600} hours; the object stays under ${prefix}`);
  io.say(`next: delete the --env2 key in the Backblaze website, run --probe-link with the saved file, then --cleanup ${prefix}`);
  return 0;
}

/** `--probe-link`: one GET of the saved address; `learn(secrets)` teaches the redactor its signature and key id first. */
export async function probeLink({ o, transport, uid, io, learn }) {
  const url = readSecretFile(o.probeLink, 'the --probe-link file', uid).split('\n')[0].trim();
  let u;
  try {
    u = allowedUrl(url);
  } catch (e) {
    throw new Refusal(`the --probe-link file: ${e.message}`);
  }
  const sig = u.searchParams.get('X-Amz-Signature');
  if (!sig) throw new Refusal('the --probe-link file holds no presigned address');
  learn({ secrets: [sig], keyIds: [(u.searchParams.get('X-Amz-Credential') ?? '').split('/')[0]] });
  const r = await transport({ method: 'GET', url, headers: {}, body: null });
  io.say(`the saved link answers ${r.status}${r.status >= 300 ? ` ${codeOf(r)}` : ''}: ${r.status === 200 ? 'it still works' : 'it no longer works'}`);
  return 0;
}

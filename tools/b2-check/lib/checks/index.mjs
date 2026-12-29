// The checks in the order they run; `--only` picks one by number or name.

import { Refusal } from '../errors.mjs';
import { cors, presign } from './links.mjs';
import { misc, versions } from './misc.mjs';
import { multipart } from './multipart.mjs';
import { auth, payloadHash, put, range } from './objects.mjs';

/** Every check, numbered 1 to 9. */
export const CHECKS = [auth, put, payloadHash, range, presign, cors, multipart, misc, versions];

/** The checks `only` names (a number or a name), or all of them when it is undefined. */
export function pick(only) {
  if (only === undefined) return CHECKS;
  const c = CHECKS.find((x) => String(x.id) === only || x.name === only);
  if (!c) throw new Refusal(`--only takes one of: ${CHECKS.map((x) => `${x.id} ${x.name}`).join(', ')}`);
  return [c];
}

/** `N name` of a check, as lines and the report label it. */
export const label = (c) => `${c.id} ${c.name}`;

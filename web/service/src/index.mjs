import { createHandler } from './handler.mjs';
import { createLambda } from './lambda.mjs';
import { createPresigner } from './presign.mjs';
import { createSecrets } from './secrets.mjs';
import { createStore } from './store.mjs';
import { loadAws } from './aws.mjs';
import { parseConfig } from './config.mjs';

const FAILED = { statusCode: 500, headers: { 'cache-control': 'no-store', 'content-type': 'application/json; charset=utf-8' }, body: '{"error":"server"}' };

/** The Lambda entry point. Setup runs at the first request and again after a failed one. */
export function createEntry({ env, load, now, log }) {
  let app = null;
  async function build() {
    const config = parseConfig(env);
    const aws = await loadAws(load);
    const handle = createHandler({
      store: createStore({ table: config.table, send: aws.dynamoSend }),
      secrets: createSecrets({ send: aws.ssmSend, prefix: config.ssmPrefix, now }),
      presign: createPresigner(config),
      now,
      log,
    });
    return createLambda(handle);
  }
  return async (event) => {
    try {
      app ??= build();
      return await (await app)(event);
    } catch {
      app = null;
      log(JSON.stringify({ route: 'init', status: 500, ms: 0 }));
      return FAILED;
    }
  };
}

export const handler = createEntry({ env: process.env, load: (name) => import(name), now: Date.now, log: console.log });

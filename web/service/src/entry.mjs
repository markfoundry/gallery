import { createApp } from './http.mjs';
import { createLambda } from './lambda.mjs';
import { createPresigner } from './presign.mjs';
import { createSecrets } from './secrets.mjs';
import { createReadStore, createWriteStore } from './store.mjs';
import { loadAws } from './aws.mjs';
import { parseOwnerConfig, parsePublicConfig } from './config.mjs';
import { publicRoutes } from './public-routes.mjs';
import { ownerRoutes } from './owner-routes.mjs';

const FAILED = { statusCode: 500, headers: { 'cache-control': 'no-store', 'content-type': 'application/json; charset=utf-8' }, body: '{"error":"server"}' };

// What each function may do: the same commands its IAM role grants (template.yaml, checked by a test).
export const PUBLIC_MAY = { dynamo: ['GetItem'], ssm: ['GetParameters'] };
export const OWNER_MAY = { dynamo: ['GetItem', 'PutItem', 'UpdateItem'], ssm: ['GetParameters'] };

const buildPublic = (config, aws, now, log) => createApp({
  routes: publicRoutes({ store: createReadStore({ table: config.table, send: aws.dynamoSend }), presign: createPresigner(config) }),
  originSecret: config.originSecret,
  prepare: createSecrets({ send: aws.ssmSend, prefix: config.ssmPrefix, params: { keyId: 'b2-key-id', appKey: 'b2-app-key' }, now }).get,
  now,
  log,
});

const buildOwner = (config, aws, now, log) => createApp({
  routes: ownerRoutes({ store: createWriteStore({ table: config.table, send: aws.dynamoSend }) }),
  originSecret: config.originSecret,
  prepare: createSecrets({ send: aws.ssmSend, prefix: config.ssmPrefix, params: { ownerHash: 'owner-token-sha256' }, now }).get,
  now,
  log,
});

/** A Lambda entry point. Setup runs at the first request and again after a failed one. */
function createEntry({ env, load, now, log, parse, may, build }) {
  let app = null;
  async function setup() {
    const config = parse(env);
    const aws = await loadAws(may, load);
    return createLambda(build(config, aws, now, log));
  }
  return async (event) => {
    try {
      app ??= setup();
      return await (await app)(event);
    } catch {
      app = null;
      log(JSON.stringify({ route: 'init', status: 500, ms: 0 }));
      return FAILED;
    }
  };
}

/** The public function (`/api/shares/*`): reads the table, signs short URLs. */
export const createPublicEntry = (opts) => createEntry({ ...opts, parse: parsePublicConfig, may: PUBLIC_MAY, build: buildPublic });

/** The owner function (`/api/owner/*`): ping, create, cancel, cancel all. */
export const createOwnerEntry = (opts) => createEntry({ ...opts, parse: parseOwnerConfig, may: OWNER_MAY, build: buildOwner });

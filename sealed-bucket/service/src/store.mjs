// The share table. `send(name, input)` runs one DynamoDB command, so the logic is testable without the SDK.
// The table holds shares (id = 32 hex) and one settings row, id `_cfg`, that no 32-hex id can ever equal.

export const CFG_ID = '_cfg';

const lost = (err) => err?.name === 'ConditionalCheckFailedException';

const readItem = (table, send, id) => send('GetItem', { TableName: table, Key: { id: { S: id } }, ConsistentRead: true });

/** Shares made at or before this time are cancelled. 0 when no cancel-all was ever made; a damaged row cancels everything. */
async function readRevokedBefore(table, send) {
  const { Item } = await readItem(table, send, CFG_ID);
  const value = Item?.revokedBefore;
  if (!value) return 0;
  const n = Number(value.N);
  return Number.isSafeInteger(n) ? n : Number.POSITIVE_INFINITY;
}

/** What the public function uses: reads only (its IAM role has GetItem and nothing else on the table). */
export function createReadStore({ table, send }) {
  return {
    /** The share, or null. Strongly consistent, so a revoke is seen at once. */
    async get(id) {
      const { Item } = await readItem(table, send, id);
      if (!Item) return null;
      const exp = Number(Item.exp?.N);
      const created = Number(Item.created?.N);
      if (!Number.isSafeInteger(exp) || !Number.isSafeInteger(created)) return null; // a damaged row reads as gone
      return { exp, created, revoked: Item.revoked?.BOOL !== false, keys: new Set(Item.keys?.SS ?? []) };
    },

    revokedBefore: () => readRevokedBefore(table, send),
  };
}

/** What the owner function uses: writes. */
export function createWriteStore({ table, send }) {
  return {
    /** The cancel-all time, read so that a new share is never made at or before it (see the put_share route). */
    revokedBefore: () => readRevokedBefore(table, send),

    /** Stores a new share; false if the id exists, even revoked or expired. */
    async create({ id, exp, keys, created }) {
      const Item = { id: { S: id }, exp: { N: String(exp) }, revoked: { BOOL: false }, keys: { SS: keys }, created: { N: String(created) } };
      // DynamoDB's TTL sweep lags by days; the clock is still checked on every read.
      if (exp !== 0) Item.ttl = { N: String(Math.floor(exp / 1000) + 86400) };
      try {
        await send('PutItem', { TableName: table, Item, ConditionExpression: 'attribute_not_exists(#id)', ExpressionAttributeNames: { '#id': 'id' } });
        return true;
      } catch (err) {
        if (lost(err)) return false;
        throw err;
      }
    },

    /** Marks a share revoked. An unknown id changes nothing (no row is made). */
    async revoke(id) {
      try {
        await send('UpdateItem', {
          TableName: table,
          Key: { id: { S: id } },
          UpdateExpression: 'SET #r = :t',
          ConditionExpression: 'attribute_exists(#id)',
          ExpressionAttributeNames: { '#id': 'id', '#r': 'revoked' },
          ExpressionAttributeValues: { ':t': { BOOL: true } },
        });
      } catch (err) {
        if (!lost(err)) throw err;
      }
    },

    /** Cancels every share made at or before `nowMs`: one row, no scan. The time only moves forward. */
    async revokeAll(nowMs) {
      try {
        await send('UpdateItem', {
          TableName: table,
          Key: { id: { S: CFG_ID } },
          UpdateExpression: 'SET #b = :t',
          ConditionExpression: 'attribute_not_exists(#b) OR #b < :t',
          ExpressionAttributeNames: { '#b': 'revokedBefore' },
          ExpressionAttributeValues: { ':t': { N: String(nowMs) } },
        });
      } catch (err) {
        if (!lost(err)) throw err;
      }
    },
  };
}

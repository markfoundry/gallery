// The share table. `send(name, input)` runs one DynamoDB command, so the logic is testable without the SDK.

const lost = (err) => err?.name === 'ConditionalCheckFailedException';

/** Table access: create (only if the id is new), strongly consistent get, and revoke (never creates a row). */
export function createStore({ table, send }) {
  return {
    /** Stores a new share; false if the id exists, even revoked or expired. */
    async create({ id, exp, keys, created }) {
      const Item = { id: { S: id }, exp: { N: String(exp) }, revoked: { BOOL: false }, keys: { SS: keys }, created: { N: String(created) } };
      // DynamoDB's TTL sweep lags by up to two days; the handler still checks the clock itself.
      if (exp !== 0) Item.ttl = { N: String(Math.floor(exp / 1000) + 86400) };
      try {
        await send('PutItem', { TableName: table, Item, ConditionExpression: 'attribute_not_exists(#id)', ExpressionAttributeNames: { '#id': 'id' } });
        return true;
      } catch (err) {
        if (lost(err)) return false;
        throw err;
      }
    },

    /** The share, or null. Strongly consistent, so a revoke is seen at once. */
    async get(id) {
      const { Item } = await send('GetItem', { TableName: table, Key: { id: { S: id } }, ConsistentRead: true });
      if (!Item) return null;
      const exp = Number(Item.exp?.N);
      if (!Number.isSafeInteger(exp)) return null; // a damaged row reads as gone
      return { exp, revoked: Item.revoked?.BOOL !== false, keys: new Set(Item.keys?.SS ?? []) };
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
  };
}

// In-memory stand-ins for DynamoDB and SSM that speak the same `send(name, input)` as src/aws.mjs.
// The DynamoDB fake checks the two condition expressions the store uses, and records every command.

const condition = () => Object.assign(new Error('The conditional request failed'), { name: 'ConditionalCheckFailedException' });

export function fakeDynamo() {
  const rows = new Map();
  const calls = [];
  const send = async (name, input) => {
    calls.push({ name, input });
    const id = input.Key?.id?.S ?? input.Item?.id?.S;
    if (name === 'PutItem') {
      if (input.ConditionExpression === 'attribute_not_exists(#id)' && rows.has(id)) throw condition();
      rows.set(id, structuredClone(input.Item));
      return {};
    }
    if (name === 'GetItem') return rows.has(id) ? { Item: structuredClone(rows.get(id)) } : {};
    if (name === 'UpdateItem') {
      if (input.ConditionExpression === 'attribute_exists(#id)' && !rows.has(id)) throw condition();
      rows.get(id).revoked = { BOOL: input.ExpressionAttributeValues[':t'].BOOL };
      return {};
    }
    throw new Error(`unexpected ${name}`);
  };
  return { send, rows, calls };
}

export function fakeSsm(params) {
  const calls = [];
  const send = async (name, input) => {
    calls.push({ name, input });
    if (name !== 'GetParameters') throw new Error(`unexpected ${name}`);
    const found = input.Names.filter((n) => n in params);
    return { Parameters: found.map((n) => ({ Name: n, Value: params[n] })), InvalidParameters: input.Names.filter((n) => !(n in params)) };
  };
  return { send, calls, params };
}

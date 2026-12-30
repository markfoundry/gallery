// The only file that touches the AWS SDK (v3, included in the Node 24 Lambda runtime), loaded when first needed.

function sender(sdk, client, allowed) {
  return (name, input) => {
    if (!allowed.includes(name)) throw new Error('unknown command');
    return client.send(new sdk[`${name}Command`](input));
  };
}

/**
 * `{ dynamoSend, ssmSend }` over the real clients, limited to the commands one function needs (`allow.dynamo`, `allow.ssm`),
 * the same set its IAM role grants. `load` is the module importer (a test passes fakes).
 */
export async function loadAws(allow, load = (name) => import(name)) {
  const [dynamo, ssm] = await Promise.all([load('@aws-sdk/client-dynamodb'), load('@aws-sdk/client-ssm')]);
  return {
    dynamoSend: sender(dynamo, new dynamo.DynamoDBClient({}), allow.dynamo),
    ssmSend: sender(ssm, new ssm.SSMClient({}), allow.ssm),
  };
}

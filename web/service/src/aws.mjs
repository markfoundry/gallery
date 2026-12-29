// The only file that touches the AWS SDK (v3, included in the Node 22 Lambda runtime), loaded when first needed.

const DYNAMO = ['GetItem', 'PutItem', 'UpdateItem'];
const SSM = ['GetParameters'];

function sender(sdk, client, allowed) {
  return (name, input) => {
    if (!allowed.includes(name)) throw new Error('unknown command');
    return client.send(new sdk[`${name}Command`](input));
  };
}

/** `{ dynamoSend, ssmSend }` over the real clients. `load` is the module importer (a test passes fakes). */
export async function loadAws(load = (name) => import(name)) {
  const [dynamo, ssm] = await Promise.all([load('@aws-sdk/client-dynamodb'), load('@aws-sdk/client-ssm')]);
  return {
    dynamoSend: sender(dynamo, new dynamo.DynamoDBClient({}), DYNAMO),
    ssmSend: sender(ssm, new ssm.SSMClient({}), SSM),
  };
}

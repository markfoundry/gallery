// Checks of template.yaml without AWS. The file is JSON (which is valid YAML), so JSON.parse reads the real structure.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const tpl = JSON.parse(readFileSync(new URL('../template.yaml', import.meta.url), 'utf8'));
const R = tpl.Resources;
// The ids of CloudFront's managed policies, from its documentation (not checked against AWS here).
const CACHING_OPTIMIZED = '658327ea-f89d-4fab-a63d-7e88639e58f6';
const CACHING_DISABLED = '4135ea2d-6df8-44a3-9df3-4b5a84be39ad';
const ALL_VIEWER_EXCEPT_HOST = 'b689b0a8-53d0-40ab-baf2-68738e2966ac';
const DEFAULTS = Object.fromEntries(Object.entries(tpl.Parameters).filter(([, p]) => 'Default' in p).map(([k, p]) => [k, String(p.Default)]));

function walk(node, visit) {
  visit(node);
  if (Array.isArray(node)) node.forEach((n) => walk(n, visit));
  else if (node && typeof node === 'object') Object.values(node).forEach((n) => walk(n, visit));
}
const ofType = (type) => Object.entries(R).filter(([, r]) => r.Type === type);
const props = (name) => R[name].Properties;
const one = (type) => { const l = ofType(type); assert.equal(l.length, 1, type); return l[0][1].Properties; };
/** A Fn::Sub string with parameters at their defaults and everything else left as ${Name}. */
const resolve = (node) => node['Fn::Sub'].replace(/\$\{([^}]+)\}/g, (m, name) => DEFAULTS[name] ?? m);

test('the parameters are the promised ones, and the only secret is the NoEcho origin secret', () => {
  assert.deepEqual(Object.keys(tpl.Parameters), ['BucketHost', 'B2Endpoint', 'B2Region', 'B2Bucket', 'KeyPrefix', 'AlarmEmail', 'ReservedConcurrency', 'OwnerReservedConcurrency', 'OriginSecret']);
  assert.equal(DEFAULTS.BucketHost, '*.backblazeb2.com');
  assert.equal(DEFAULTS.ReservedConcurrency, '', 'no reservation unless asked: a new account may be unable to make one');
  assert.equal(DEFAULTS.OwnerReservedConcurrency, '');
  assert.equal(DEFAULTS.KeyPrefix, '');
  assert.equal('Default' in tpl.Parameters.OriginSecret, false, 'no default for the secret');
  for (const [name, p] of Object.entries(tpl.Parameters)) assert.equal(p.NoEcho === true, name === 'OriginSecret', name);
  assert.deepEqual(Object.keys(tpl.Outputs), ['ViewerUrl', 'StackName']);
  assert.ok(!JSON.stringify(tpl.Outputs).match(/ssm|secret|token|Environment/i));
  assert.ok(!/SecretString|AKIA/.test(JSON.stringify(tpl)));
  const secretEverywhere = [];
  walk(tpl, (n) => { if (n && n.Ref === 'OriginSecret') secretEverywhere.push(1); });
  assert.equal(secretEverywhere.length, 4, 'the two origin headers and the two function environments, nowhere else');
});

test('every Ref, GetAtt, Sub variable, DependsOn and condition points at something that exists, and nothing is circular', () => {
  const pseudo = new Set(['AWS::StackName', 'AWS::Region', 'AWS::AccountId', 'AWS::NoValue']);
  const refsOf = (name) => {
    const found = new Set();
    walk(R[name], (n) => {
      if (n && typeof n === 'object' && !Array.isArray(n)) {
        if (typeof n.Ref === 'string') found.add(n.Ref);
        if (n['Fn::GetAtt']) found.add(n['Fn::GetAtt'][0]);
        if (typeof n['Fn::Sub'] === 'string') for (const m of n['Fn::Sub'].matchAll(/\$\{([^}!]+)\}/g)) found.add(m[1].split('.')[0]);
      }
    });
    for (const d of R[name].DependsOn ?? []) found.add(d);
    return [...found];
  };
  const graph = {};
  for (const name of Object.keys(R)) {
    graph[name] = refsOf(name).filter((r) => !pseudo.has(r));
    for (const r of graph[name]) assert.ok(r in R || r in tpl.Parameters, `${name} -> ${r}`);
    if (R[name].Condition) assert.ok(R[name].Condition in tpl.Conditions);
  }
  const state = {};
  const visit = (n, trail) => {
    if (!(n in R)) return;
    assert.notEqual(state[n], 1, `cycle: ${[...trail, n].join(' -> ')}`);
    if (state[n] === 2) return;
    state[n] = 1;
    graph[n].forEach((m) => visit(m, [...trail, n]));
    state[n] = 2;
  };
  Object.keys(R).forEach((n) => visit(n, []));
  walk(tpl.Outputs, (n) => { if (n?.Ref) assert.ok(n.Ref in R || n.Ref in tpl.Parameters || pseudo.has(n.Ref)); });
});

test('the share table: on demand, id as the key, TTL on `ttl`', () => {
  const t = one('AWS::DynamoDB::Table');
  assert.equal(t.BillingMode, 'PAY_PER_REQUEST');
  assert.deepEqual(t.KeySchema, [{ AttributeName: 'id', KeyType: 'HASH' }]);
  assert.deepEqual(t.AttributeDefinitions, [{ AttributeName: 'id', AttributeType: 'S' }]);
  assert.deepEqual(t.TimeToLiveSpecification, { AttributeName: 'ttl', Enabled: true });
});

const ENV_KEYS = {
  PublicFunction: ['B2_BUCKET', 'B2_ENDPOINT', 'B2_REGION', 'KEY_PREFIX', 'ORIGIN_SECRET', 'STACK_NAME', 'TABLE_NAME'],
  OwnerFunction: ['ORIGIN_SECRET', 'STACK_NAME', 'TABLE_NAME'],
};

test('two Lambdas, each with its own URL, role and log group: Node 24, 128 MB, 10 s, 14 days of logs', () => {
  for (const [name, handler] of [['PublicFunction', 'public.handler'], ['OwnerFunction', 'owner.handler']]) {
    const f = props(name);
    assert.equal(f.Runtime, 'nodejs24.x', name);
    assert.equal(f.Handler, handler);
    assert.equal(f.MemorySize, 128);
    assert.equal(f.Timeout, 10);
    assert.equal(f.Code, 'src', 'a local folder that `aws cloudformation package` zips and uploads');
    assert.deepEqual(Object.keys(f.Environment.Variables).sort(), ENV_KEYS[name], name);
    assert.deepEqual(f.Environment.Variables.ORIGIN_SECRET, { Ref: 'OriginSecret' });
  }
  assert.equal(ofType('AWS::Lambda::Function').length, 2);
  assert.notDeepEqual(props('PublicFunction').Role, props('OwnerFunction').Role);
  assert.equal(resolve(props('PublicFunction').FunctionName), '${AWS::StackName}-public');
  assert.equal(resolve(props('OwnerFunction').FunctionName), '${AWS::StackName}-owner');
  assert.deepEqual(ofType('AWS::Logs::LogGroup').map(([, r]) => r.Properties.RetentionInDays), [14, 14]);
  assert.deepEqual(ofType('AWS::Logs::LogGroup').map(([, r]) => resolve(r.Properties.LogGroupName)).sort(), ['/aws/lambda/${AWS::StackName}-owner', '/aws/lambda/${AWS::StackName}-public']);
  const urls = ofType('AWS::Lambda::Url');
  assert.equal(urls.length, 2);
  for (const [, u] of urls) assert.equal(u.Properties.AuthType, 'NONE');
  assert.deepEqual(urls.map(([, u]) => u.Properties.TargetFunctionArn['Fn::GetAtt'][0]).sort(), ['OwnerFunction', 'PublicFunction']);
});

test('reserved concurrency is a parameter of each function, empty means none, and only the owner one protects Cancel', () => {
  for (const [fn, param, condition] of [['PublicFunction', 'ReservedConcurrency', 'HasReservedConcurrency'], ['OwnerFunction', 'OwnerReservedConcurrency', 'HasOwnerReservedConcurrency']]) {
    assert.deepEqual(props(fn).ReservedConcurrentExecutions, { 'Fn::If': [condition, { Ref: param }, { Ref: 'AWS::NoValue' }] }, fn);
    assert.deepEqual(tpl.Conditions[condition], { 'Fn::Not': [{ 'Fn::Equals': [{ Ref: param }, ''] }] });
    const allowed = new RegExp(tpl.Parameters[param].AllowedPattern);
    assert.match('', allowed);
    assert.match('5', allowed);
    assert.doesNotMatch('0', allowed);
    assert.doesNotMatch('5x', allowed);
  }
  assert.match(tpl.Parameters.OwnerReservedConcurrency.Description, /Cancel/);
});

/** The statements of a role's policy, by Sid. */
const statements = (roleName) => Object.fromEntries(props(roleName).Policies.flatMap((p) => p.PolicyDocument.Statement).map((st) => [st.Sid, st]));
const ssmNames = (st) => [].concat(st.Resource).map((r) => r['Fn::Sub'].split(':parameter/')[1]).sort();
const EXPECTED = {
  PublicRole: { table: ['dynamodb:GetItem'], params: ['${AWS::StackName}/b2-app-key', '${AWS::StackName}/b2-key-id'] },
  OwnerRole: { table: ['dynamodb:GetItem', 'dynamodb:PutItem', 'dynamodb:UpdateItem'], params: ['${AWS::StackName}/owner-token-sha256'] },
};

test('the roles: exactly these actions on exactly these resources, no wildcard, the public one cannot write', () => {
  assert.equal(ofType('AWS::IAM::Role').length, 2);
  for (const [roleName, want] of Object.entries(EXPECTED)) {
    const role = props(roleName);
    const sts = statements(roleName);
    assert.deepEqual(Object.keys(sts).sort(), ['OwnLogs', 'Secrets', 'ShareTable'], roleName);
    assert.ok(Object.values(sts).every((st) => st.Effect === 'Allow'));
    assert.deepEqual([].concat(sts.ShareTable.Action).sort(), want.table, roleName);
    assert.deepEqual(sts.ShareTable.Resource, { 'Fn::GetAtt': ['ShareTable', 'Arn'] });
    assert.deepEqual(sts.Secrets.Action, ['ssm:GetParameters'], roleName);
    assert.deepEqual(ssmNames(sts.Secrets), want.params, roleName);
    assert.deepEqual([].concat(sts.OwnLogs.Action).sort(), ['logs:CreateLogStream', 'logs:PutLogEvents']);
    assert.ok(!JSON.stringify(role.Policies).includes('*'), `a wildcard in ${roleName}`);
    assert.equal(role.AssumeRolePolicyDocument.Statement[0].Principal.Service, 'lambda.amazonaws.com');
    assert.equal(role.ManagedPolicyArns, undefined);
  }
  assert.equal(statements('PublicRole').OwnLogs.Resource['Fn::GetAtt'][0], 'PublicLogGroup');
  assert.equal(statements('OwnerRole').OwnLogs.Resource['Fn::GetAtt'][0], 'OwnerLogGroup');
  assert.equal(props('PublicFunction').Role['Fn::GetAtt'][0], 'PublicRole');
  assert.equal(props('OwnerFunction').Role['Fn::GetAtt'][0], 'OwnerRole');
  const permissions = ofType('AWS::Lambda::Permission').map(([, r]) => r.Properties);
  assert.deepEqual(permissions.map((p) => p.Action).sort(), ['lambda:InvokeFunction', 'lambda:InvokeFunction', 'lambda:InvokeFunctionUrl', 'lambda:InvokeFunctionUrl']);
  assert.ok(permissions.every((p) => p.Principal === '*'), 'the only wildcard: a Function URL is public, guarded by the origin secret');
  assert.ok(permissions.filter((p) => p.Action === 'lambda:InvokeFunction').every((p) => p.InvokedViaFunctionUrl === true), 'InvokeFunction only through the URL');
});

test('the viewer bucket is private, encrypted and readable only by this CloudFront distribution', () => {
  const b = one('AWS::S3::Bucket');
  assert.deepEqual(Object.values(b.PublicAccessBlockConfiguration), [true, true, true, true]);
  assert.equal(b.BucketEncryption.ServerSideEncryptionConfiguration[0].ServerSideEncryptionByDefault.SSEAlgorithm, 'AES256');
  const allow = one('AWS::S3::BucketPolicy').PolicyDocument.Statement.filter((s) => s.Effect === 'Allow');
  assert.equal(allow.length, 1);
  assert.deepEqual(allow[0].Principal, { Service: 'cloudfront.amazonaws.com' });
  assert.equal(allow[0].Action, 's3:GetObject');
  assert.match(allow[0].Condition.StringEquals['AWS:SourceArn']['Fn::Sub'], /distribution\/\$\{Distribution\}$/);
  const oac = one('AWS::CloudFront::OriginAccessControl').OriginAccessControlConfig;
  assert.deepEqual([oac.OriginAccessControlOriginType, oac.SigningBehavior, oac.SigningProtocol], ['s3', 'always', 'sigv4']);
});

test('the security headers: the exact CSP and the rest', () => {
  const c = one('AWS::CloudFront::ResponseHeadersPolicy').ResponseHeadersPolicyConfig;
  assert.equal(resolve(c.SecurityHeadersConfig.ContentSecurityPolicy.ContentSecurityPolicy),
    "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:; media-src 'self' blob:; "
    + "connect-src 'self' https://*.backblazeb2.com; worker-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
  assert.match(c.SecurityHeadersConfig.ContentSecurityPolicy.ContentSecurityPolicy['Fn::Sub'], /connect-src 'self' https:\/\/\$\{BucketHost\};/);
  assert.equal(c.SecurityHeadersConfig.ReferrerPolicy.ReferrerPolicy, 'no-referrer');
  assert.equal(c.SecurityHeadersConfig.FrameOptions.FrameOption, 'DENY');
  assert.equal(c.SecurityHeadersConfig.ContentTypeOptions.Override, true);
  assert.ok(c.SecurityHeadersConfig.StrictTransportSecurity.AccessControlMaxAgeSec >= 31536000);
  const custom = Object.fromEntries(c.CustomHeadersConfig.Items.map((i) => [i.Header, i.Value]));
  assert.ok(!Object.keys(custom).some((h) => h.toLowerCase() === 'cache-control'), 'Cache-Control comes from the upload (no-cache for every viewer file)');
  assert.deepEqual(custom, { 'Permissions-Policy': 'camera=(), microphone=(), geolocation=()', 'X-Robots-Tag': 'noindex', 'Cross-Origin-Opener-Policy': 'same-origin' });
});

test('the distribution: price class, HTTP versions, no logs, the viewer by default, the two functions behind /api/', () => {
  const d = one('AWS::CloudFront::Distribution').DistributionConfig;
  assert.equal(d.PriceClass, 'PriceClass_200');
  assert.equal(d.HttpVersion, 'http2and3');
  assert.equal(d.Logging, undefined, 'no access logging');
  assert.equal(d.DefaultRootObject, 'index.html');
  assert.deepEqual(d.ViewerCertificate, { CloudFrontDefaultCertificate: true });
  const def = d.DefaultCacheBehavior;
  assert.equal(def.TargetOriginId, 'viewer');
  assert.equal(def.Compress, true);
  assert.equal(def.ViewerProtocolPolicy, 'redirect-to-https');
  assert.deepEqual(def.AllowedMethods, ['GET', 'HEAD']);
  assert.equal(def.CachePolicyId, CACHING_OPTIMIZED, 'managed CachingOptimized (honours the Cache-Control set at upload)');
  // The more specific path first: CloudFront takes the first match.
  assert.deepEqual(d.CacheBehaviors.map((b) => [b.PathPattern, b.TargetOriginId]), [['/api/owner/*', 'owner'], ['/api/*', 'public']]);
  for (const behind of d.CacheBehaviors) {
    assert.deepEqual([...behind.AllowedMethods].sort(), ['DELETE', 'GET', 'HEAD', 'OPTIONS', 'PATCH', 'POST', 'PUT']);
    assert.equal(behind.CachePolicyId, CACHING_DISABLED, 'managed CachingDisabled');
    assert.equal(behind.OriginRequestPolicyId, ALL_VIEWER_EXCEPT_HOST, 'managed AllViewerExceptHostHeader: the owner header and the query string go through');
    assert.equal(behind.ViewerProtocolPolicy, 'https-only');
    assert.equal(behind.ResponseHeadersPolicyId.Ref, 'ViewerHeadersPolicy');
  }
  const origins = Object.fromEntries(d.Origins.map((o) => [o.Id, o]));
  assert.deepEqual(Object.keys(origins).sort(), ['owner', 'public', 'viewer']);
  assert.equal(origins.viewer.S3OriginConfig.OriginAccessIdentity, '');
  assert.ok(origins.viewer.OriginAccessControlId);
  const urlOf = { public: 'PublicUrl', owner: 'OwnerUrl' };
  for (const id of ['public', 'owner']) {
    const o = origins[id];
    assert.equal(o.CustomOriginConfig.OriginProtocolPolicy, 'https-only');
    assert.equal(o.DomainName['Fn::Select'][0], 2, 'the host of the Function URL');
    assert.deepEqual(o.DomainName['Fn::Select'][1]['Fn::Split'], ['/', { 'Fn::GetAtt': [urlOf[id], 'FunctionUrl'] }]);
    assert.deepEqual(o.OriginCustomHeaders, [{ HeaderName: 'X-Origin-Secret', HeaderValue: { Ref: 'OriginSecret' } }]);
  }
});

test('the budget exists only with an email: USD 5 a month, mail at 80 percent', () => {
  assert.deepEqual(tpl.Conditions.HasAlarmEmail, { 'Fn::Not': [{ 'Fn::Equals': [{ Ref: 'AlarmEmail' }, ''] }] });
  const b = ofType('AWS::Budgets::Budget');
  assert.equal(b.length, 1);
  assert.equal(b[0][1].Condition, 'HasAlarmEmail');
  const p = b[0][1].Properties;
  assert.deepEqual(p.Budget.BudgetLimit, { Amount: 5, Unit: 'USD' });
  assert.equal(p.Budget.TimeUnit, 'MONTHLY');
  const [n] = p.NotificationsWithSubscribers;
  assert.deepEqual(n.Notification, { NotificationType: 'ACTUAL', ComparisonOperator: 'GREATER_THAN', Threshold: 80, ThresholdType: 'PERCENTAGE' });
  assert.deepEqual(n.Subscribers, [{ SubscriptionType: 'EMAIL', Address: { Ref: 'AlarmEmail' } }]);
});

test('the Lambda source folder holds only runtime files (no tests, no docs)', async () => {
  const { readdirSync } = await import('node:fs');
  const files = readdirSync(new URL('../src/', import.meta.url)).sort();
  assert.ok(files.every((f) => f.endsWith('.mjs')), files.join());
  assert.ok(files.includes('public.mjs') && files.includes('owner.mjs'), 'the two entry points the handlers name');
});

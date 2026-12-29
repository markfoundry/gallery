# Share service (optional)

A tiny AWS backend that does two things for the gallery app's cloud backup:

1. **Hosts the web viewer** (`web/viewer/`, copied as it is) on CloudFront.
2. **Keeps share links alive** beyond the 7 days a plain presigned link allows, lets you **revoke a link at once** and gives it **any expiry**.

You do not need it. Without it the app can still make links that last at most 7 days (the link itself carries a presigned URL). With it the app talks to this service for longer, revocable links.

Everything in the bucket is encrypted on the phone. **This service never sees a decryption key or a photo.** A link's key lives after the `#` in the URL, which browsers never send to any server.

## What it holds, and what it does not

| Holds | Does not hold |
|---|---|
| A table of shares: share id, expiry, revoked flag, the list of object ids the share may fetch, creation time | Any decryption key, photo, thumbnail, file name or folder name |
| One **read-only** B2 key (id and application key), as encrypted SSM parameters | A B2 key that can write or delete |
| The SHA-256 of your owner token (not the token) | The owner token itself |
| A random "origin secret" (see below) | Anything the viewer's visitors type |

With the read-only B2 key the service could download your sealed objects, but they are encrypted with keys it does not have.

### What it learns

Share ids and object ids that are asked for, request times, and the IP address of whoever asks (CloudFront and Lambda see it; AWS itself keeps it). The function writes one log line per request holding only the route name, the status and the duration, never an id, key, token or URL. CloudFront access logging is off. Photos are not fetched through AWS at all: the browser gets them straight from B2 with a presigned URL that lives at most 10 minutes.

## How it works

```
browser or app --> CloudFront --+--> S3 (private, the viewer files)
                                '--> /api/*  --> Lambda Function URL --> DynamoDB (shares)
                                                        |                SSM (secrets)
                                                        '--> signs short presigned B2 URLs
```

API (JSON, base path `/api`, every answer `Cache-Control: no-store`, no CORS headers because everything is one origin):

| Call | Who | Answer |
|---|---|---|
| `GET /api/ping` | owner | 200 `{"ok":true,"v":1}`, 401 if the token is wrong |
| `PUT /api/shares/{id}` body `{"exp":ms or 0,"keys":[...]}` | owner | 201, 409 if the id was ever used, 400 `{"error":"invalid"}` |
| `DELETE /api/shares/{id}` | owner | 204 (also for an unknown id) |
| `GET /api/shares/{id}` | public | `{"exp","manifest"}` or 404 `{"error":"gone"}` |
| `POST /api/shares/{id}/urls` body `{"keys":[...]}` | public | `{"urls":{...},"ttl":n}` or 404 `{"error":"gone"}` |

Unknown, revoked and expired shares all answer the same 404. Expiry is checked against the clock on every request (DynamoDB's own TTL sweep can lag by two days and is only used to tidy up).

### Why the Function URL has no AWS sign-in

The Lambda Function URL uses auth type `NONE`, guarded by a header `X-Origin-Secret` that only CloudFront adds (the function answers 404 without it) and by reserved concurrency 5. The AWS-sign-in option (an origin access control) signs requests, and for POST and PUT it needs the sender to also supply a hash of the body in a header, which a browser or the app should not have to do. The origin secret is a plain SSM String because CloudFront cannot read an encrypted one; it only stops people from bypassing CloudFront. Real access control is the owner token (for writes) and the unguessable share id (for reads).

## Cost

I expect cents a month or less for personal use. **Every free-tier number below is from memory and unverified: check the pricing pages before relying on it** (aws.amazon.com/lambda/pricing, /dynamodb/pricing, /cloudfront/pricing, /s3/pricing, /systems-manager/pricing, /cloudwatch/pricing, /aws-cost-management/aws-budgets/pricing).

| Part | Free allowance (unverified) | Here |
|---|---|---|
| Lambda | about 1 million requests and 400,000 GB-seconds a month | far below |
| DynamoDB on demand | 25 GB storage; I do not think on-demand reads and writes have a free allowance | a few thousand requests is a fraction of a cent |
| CloudFront | about 1 TB out and 10 million requests a month | viewer files only, far below |
| S3 (viewer files, a few MB; artifacts bucket for the zipped code) | 5 GB free for the first 12 months only | fractions of a cent |
| SSM Parameter Store | standard parameters are free | 4 parameters |
| CloudWatch Logs | about 5 GB ingest a month | one short line a request, kept 14 days |
| AWS Budgets | the first two budgets free, I believe: check | one, only if you give an email |
| CloudFormation | no charge for these resource types | none |
| Photo traffic | does not go through AWS | check B2's own egress terms |

The optional budget (set `AlarmEmail`) emails you at 80 percent of USD 5 a month. AWS Budgets is a warning, not a limit. Reserved concurrency 5 caps how much an abuser can run.

## Deploy (first time, no CloudFormation knowledge needed)

**Use your own personal AWS account. Never deploy this to an employer's or any shared account.** The scripts refuse the `default` profile, refuse to run without `GALLERY_AWS_PROFILE`, show the account id and alias, and make you type the account id back.

1. **An AWS account of your own**, with MFA on the root user. Create an admin user for yourself (IAM Identity Center is the current advice; a plain IAM user with `AdministratorAccess` also works for a personal account).
2. **The AWS CLI v2** (`brew install awscli`) and a named profile for that account, for example:
   `aws configure sso --profile gallery-share` (or `aws configure --profile gallery-share` for an IAM user).
3. **A read-only B2 key.** In the Backblaze website: *App Keys > Add a New Application Key*. Name it, allow access to the **one** bucket only, type of access **Read Only**, and copy the key id and the application key at once (the key is shown only once).
4. **Run the script** from the repository root:
   ```
   export GALLERY_AWS_PROFILE=gallery-share
   web/service/deploy.sh
   ```
   It asks for the B2 endpoint, region, bucket and folder prefix (the same values as in the app), then the B2 key (typing is hidden), then makes your **owner token and prints it once**: copy it. It stores the secrets as encrypted SSM parameters (through a pipe, never in a file or on a command line), packages the Lambda, deploys the stack in `ap-south-1` and uploads `web/viewer/`. CloudFront takes 5 to 15 minutes the first time.
5. **Set the B2 CORS rule** so the viewer may read photos (below).
6. **In the app**, enter the viewer URL the script printed and the owner token, then tap *Test connection*.

You can run `deploy.sh` again at any time to update the viewer files or the code. It asks the same questions; answer `n` to keep the stored key and token.

### The B2 CORS rule

Untested against a real bucket. Install the B2 command line tool, sign in, then (replace the origin with your viewer URL and `my-bucket` with your bucket):

```
b2 bucket update --cors-rules '[{"corsRuleName":"gallery-viewer","allowedOrigins":["https://dxxxxxxxxxxxxx.cloudfront.net"],"allowedOperations":["s3_get","s3_head"],"allowedHeaders":["authorization","x-amz-date","x-amz-content-sha256","range"],"exposeHeaders":["Content-Range","Content-Length","ETag"],"maxAgeSeconds":3600}]' my-bucket allPrivate
```

If the viewer shows a network error when it opens a photo, this rule is the first thing to check (the B2 website shows the bucket's CORS rules).

## Rotate

- **B2 key:** make a new read-only key in B2, run `deploy.sh`, answer `y` to *Replace it*, then delete the old key in B2. The function picks the new one up within 5 minutes. Links already handed out are not affected (they are signed again on every request).
- **Owner token:** run `deploy.sh`, answer `y` to *Make a new one*, copy the new token, enter it in the app. The old token stops working within 5 minutes.
- **Origin secret:** `GALLERY_ROTATE_ORIGIN=1 web/service/deploy.sh`. The API answers 404 for a few minutes while CloudFront updates.

## Tear down

```
export GALLERY_AWS_PROFILE=gallery-share
web/service/teardown.sh
```

You type the account id and then the stack name. It empties the viewer bucket and deletes the stack (CloudFront can take 15 minutes or more), then offers to delete the SSM parameters and the artifacts bucket (they are not part of the stack). Your photos in B2 are not touched; every share link stops working.

## Tests

No installs and no network. From the repository root (Node 22 or newer):

```
node --test "web/service/test/*.test.mjs"
```

(A bare directory path does not work on Node 24: use the glob.) They cover every route and refusal of the contract against fakes, the SigV4 presign against the AWS documentation example and an independent Python computation (`python3 web/service/test/vectors.py` prints the expected URLs), the no-logging rule, `template.yaml` (its promises, without AWS), and both scripts run on a pseudo terminal against a fake `aws` (profile gates, secrets only through pipes, the uploads, teardown order). No test contacts AWS.

## Not verified

Written without access to AWS, so these are from memory and the first real deploy may show a mistake: the three managed CloudFront policy ids, the `InvokedViaFunctionUrl` permission (needed on newer accounts for a Function URL), `{{resolve:ssm:...}}` inside the origin header, the Budgets property names, `aws cloudformation package` zipping the `src` folder, `aws ssm put-parameter --cli-input-json file:///dev/fd/N` (the secret is passed that way so it stays off the command line), the B2 CORS command, and a reserved concurrency of 5 on a brand-new account (AWS wants 10 unreserved, so an account whose total limit is 10 refuses it: ask for a limit increase).

## Later

- **Custom domain:** needs an ACM certificate in `us-east-1`, an alias on the distribution and a DNS record. It also lets you set a minimum TLS version of 1.2 (on the default `*.cloudfront.net` name CloudFront fixes it).
- **Path routing:** if the viewer's links look like `/s/<id>` rather than `/#...`, CloudFront must serve `index.html` for them (a CloudFront Function on the default behaviour). Not done: see the report.

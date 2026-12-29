# Share service (optional)

A small AWS backend that does two things for the gallery app's cloud backup:

1. **Hosts the web viewer** (`web/viewer/`, copied as it is) on CloudFront.
2. **Keeps share links alive** beyond the 7 days a plain presigned link allows, lets you **cancel a link at once, or every link at once**, and gives a link **any expiry**.

You do not need it. Without it the app can still make links that last at most 7 days (the link itself carries a presigned URL). With it the app talks to this service for longer, cancellable links. The contract is section 6 of `docs/WEB_SHARING.md`; this folder is built to it.

Everything in the bucket is encrypted on the phone. **This service never sees a decryption key or a photo.** A link's key lives after the `#` in the URL, which browsers never send to any server.

## What it holds, and what it does not

| Holds | Does not hold |
|---|---|
| A table of shares: share id, expiry, revoked flag, the object ids the share may fetch, creation time; one settings row (`_cfg`) with the time of the last "cancel all" | Any decryption key, photo, thumbnail, file name or folder name |
| One **read-only** B2 key (id and application key), as encrypted SSM parameters, readable by the public function only | A B2 key that can write or delete |
| The SHA-256 of your owner token, readable by the owner function only | The owner token itself |
| An "origin secret", in the two functions' environments and in CloudFront's origin header (see below) | Anything the viewer's visitors type |

With the read-only B2 key the service could download every sealed object under your folder prefix (the index and key objects too), but all of it is ciphertext and the keys are not here.

### What it learns

Share ids and object ids that are asked for, request times, and the IP address of whoever asks (CloudFront and Lambda see it; AWS itself keeps it). Each function writes one log line per request holding only the route name, the status and the duration, never an id, key, token or URL. CloudFront access logging is off. Photos are not fetched through AWS at all: the browser gets them straight from B2 with a presigned URL that lives at most 10 minutes.

## How it works

```
browser or app --> CloudFront --+--> S3 (private: the viewer files)
                                |--> /api/owner/*  --> owner Lambda  --> DynamoDB (read, write)   SSM: token hash
                                '--> /api/*        --> public Lambda --> DynamoDB (read only)     SSM: read-only B2 key
                                                                          '--> signs 10-minute presigned B2 URLs
```

**Two functions, so that the public one cannot write the table** and a flood of public requests cannot starve the owner's Cancel. Each has its own function URL and its own IAM role:

| Function | Routes | IAM actions |
|---|---|---|
| public | `GET /api/shares/{id}`, `POST /api/shares/{id}/urls` | `dynamodb:GetItem` on the table, `ssm:GetParameters` on the two B2 parameters |
| owner | `GET /api/owner/ping`, `PUT` and `DELETE /api/owner/shares/{id}`, `DELETE /api/owner/shares` | `dynamodb:GetItem`, `PutItem`, `UpdateItem` on the table, `ssm:GetParameters` on the token hash |

Everything else answers 404 (a public path sent to the owner function, an owner path sent to the public one, anything unknown). Owner calls carry the token in the header **`X-Gallery-Owner`**; `Authorization` is not used (CloudFront may strip it on a GET) and is ignored.

API (JSON, every answer `Cache-Control: no-store`, no CORS headers because everything is one origin):

| Call | Who | Answer |
|---|---|---|
| `GET /api/owner/ping` | owner | 200 `{"ok":true,"v":2}`, 401 if the token is wrong |
| `PUT /api/owner/shares/{id}` body `{"exp":ms or 0,"keys":[...]}` | owner | 201, 409 if the id was ever used, 400 `{"error":"invalid"}`; 1 to 1001 keys |
| `DELETE /api/owner/shares/{id}` | owner | 204 (also for an unknown id) |
| `DELETE /api/owner/shares` | owner | 204: every share made before now is cancelled (one table row, no scan) |
| `GET /api/shares/{id}` | public | `{"exp","manifest"}` or 404 `{"error":"gone"}` |
| `POST /api/shares/{id}/urls` body `{"keys":[...]}` | public | `{"urls":{...},"ttl":n}` or 404 `{"error":"gone"}` |

Unknown, revoked, cancelled-all and expired shares all answer the same 404. A share is gone the moment its expiry passes or a "cancel all" is made at or after its creation: both are checked against the clock on every request (DynamoDB's own TTL only tidies up, "within a few days").

### Why the function URLs have no AWS sign-in

Each Lambda Function URL uses auth type `NONE`, guarded by a header `X-Origin-Secret` that only CloudFront adds (a function answers 404 without it). The AWS-sign-in option (an origin access control) signs requests, and for POST and PUT it needs the sender to also supply a hash of the body in a header, which a browser or the app should not have to do.

**The origin secret is a stack parameter** (`NoEcho`, made by `deploy.sh`). It is in CloudFront's origin header and in both functions' environment variables, so **anyone who can read the distribution or a function's configuration can read it**, and it guards little: someone who goes around CloudFront gains nothing that going through it does not give. Real access control is the owner token (writes) and the unguessable share id (reads).

## Cost

I expect **about nothing a month without abuse**. The stack uses pay-as-you-go CloudFront inside its always-free allowance (the flat-rate Free plan cannot set the response headers the viewer needs, so it is not used). **A flood of requests is billed per request, the budget email only warns, and `teardown.sh` is the stop.** Every free-tier number below is from memory and unverified: check the pricing pages before relying on it (aws.amazon.com/lambda/pricing, /dynamodb/pricing, /cloudfront/pricing, /s3/pricing, /systems-manager/pricing, /cloudwatch/pricing, /aws-cost-management/aws-budgets/pricing).

| Part | Free allowance (unverified) | Here |
|---|---|---|
| CloudFront | about 1 TB out and 10 million requests a month, always free | viewer files only (under 200 KB a visit); photos do not pass through it |
| Lambda | about 1 million requests and 400,000 GB-seconds a month | far below |
| DynamoDB on demand | 25 GB storage; I do not think on-demand reads and writes have a free allowance | a few thousand requests is a fraction of a cent |
| S3 (viewer files, a few MB; artifacts bucket for the zipped code) | 5 GB free for the first 12 months only | fractions of a cent |
| SSM Parameter Store | standard parameters are free | 3 parameters |
| CloudWatch Logs | about 5 GB ingest a month | one short line a request, kept 14 days |
| AWS Budgets | the first two budgets free, I believe: check | one, only if you give an email |
| CloudFormation | no charge for these resource types | none |

The optional budget (set an email at deploy) emails you at 80 percent of USD 5 a month. It warns and stops nothing. **Set a daily download cap on your Backblaze account** (Caps and Alerts): a leaked link's downloads are otherwise limited only by the provider. A cap that is hit also stops your own cloud library until the next day.

Reserved concurrency is a deploy question with an **empty default**: AWS keeps 100 executions unreserved, so a new account whose total quota is small (often 10) cannot reserve any, and a reservation in that case makes the deploy fail. If your account has room, give a small number (5) to cap the public function.

## Deploy (first time, no CloudFormation knowledge needed)

**Use your own personal AWS account. Never deploy this to an employer's or any shared account.** The scripts refuse the `default` profile, refuse to run without `GALLERY_AWS_PROFILE`, show the account id and alias, and make you type the account id back.

1. **An AWS account of your own**, with MFA on the root user. Create an admin user for yourself (IAM Identity Center is the current advice; a plain IAM user with `AdministratorAccess` also works for a personal account).
2. **The AWS CLI v2** (`brew install awscli`) and a named profile for that account, for example `aws configure sso --profile gallery-share` (or `aws configure --profile gallery-share` for an IAM user).
3. **A read-only B2 key limited to the bucket AND the folder.** In the Backblaze website: *App Keys > Add a New Application Key*. Name it, allow access to the **one** bucket, type of access **Read Only**, and put your folder prefix (for example `photos/`) in **File name prefix**. Copy the key id and the application key at once (the key is shown only once). With the B2 command line tool the same is (untested): `b2 key create --bucket my-bucket --name-prefix photos/ gallery-share readFiles`.
4. **Run the script** from the repository root:
   ```
   export GALLERY_AWS_PROFILE=gallery-share
   web/service/deploy.sh
   ```
   It asks for the B2 endpoint, region, bucket and folder prefix (the same values as in the app), then the B2 key (typing is hidden), then makes your **owner token and prints it once**: copy it. It packages the Lambda code, deploys the stack in `ap-south-1`, writes `viewer-config.json` (the viewer pins itself to your host, bucket and folder), uploads `web/viewer/` and clears the CloudFront cache. CloudFront takes 5 to 15 minutes the first time.
5. **Set the B2 CORS rule** so the viewer may read photos (below).
6. **In the app**, enter the viewer URL the script printed and the owner token, then tap *Test connection*.

You can run `deploy.sh` again at any time to update the viewer files or the code. It asks the same questions; answer `n` to keep the stored key and token.

### How the script keeps secrets off the command line

No secret is ever an argument to any command (the process table is logged on some work machines). The B2 key, the token hash and the origin secret go to the AWS CLI in `file://` files that live in a private folder, `web/service/.work.XXXXXX/` (mode 700, files 600, gitignored), each removed as soon as it is used; the whole folder is removed when the script ends, including on Ctrl-C or an error. Typing is hidden while you enter the B2 key. The owner token is shown on the terminal once and kept nowhere (only its SHA-256 is stored).

### Viewer files and caching

The viewer files are `index.html` (share), `library.html` (owner), `viewer-config.json` (written by the deploy), `sw.js`, `app/`, `lib/` and `assets/`. They are uploaded with their content types set by hand (a script with the wrong type is blocked by the page's security headers). `index.html`, `library.html`, `viewer-config.json`, `sw.js`, `app/` and `lib/` are `no-cache` (there is no build step, so no hashed names, and a deploy must never mix old modules with a new page); only `assets/` is cached for a year. A file type the script does not know stops the deploy before anything is called.

### The B2 CORS rule

A browser may read the bucket only if the bucket allows it. On Backblaze the rule is made through the **S3 `PutBucketCors` call**, which Backblaze documents. **Untested against a real bucket**, and the native names `s3_get` and `s3_head` (the other way to write the rule) are unconfirmed. The rule, as the XML of that call (replace the origin with your viewer URL):

```xml
<CORSConfiguration>
  <CORSRule>
    <ID>gallery-viewer</ID>
    <AllowedOrigin>https://dxxxxxxxxxxxxx.cloudfront.net</AllowedOrigin>
    <AllowedMethod>GET</AllowedMethod>
    <AllowedMethod>HEAD</AllowedMethod>
    <AllowedHeader>authorization</AllowedHeader>
    <AllowedHeader>x-amz-date</AllowedHeader>
    <AllowedHeader>x-amz-content-sha256</AllowedHeader>
    <AllowedHeader>range</AllowedHeader>
    <ExposeHeader>Content-Range</ExposeHeader>
    <ExposeHeader>Content-Length</ExposeHeader>
    <ExposeHeader>ETag</ExposeHeader>
    <MaxAgeSeconds>3600</MaxAgeSeconds>
  </CORSRule>
</CORSConfiguration>
```

**The call goes to Backblaze's S3 endpoint with a Backblaze key, never with your AWS profile.** Use a B2 key that may change bucket settings (the master key, or a key with the `writeBucketSettings` capability), **not** the read-only key you gave the service. With the AWS CLI used as a plain S3 client (it takes the same rule as JSON, `file://cors.json` holding `{"CORSRules":[{"ID":"gallery-viewer","AllowedOrigins":["https://dxxxxxxxxxxxxx.cloudfront.net"],"AllowedMethods":["GET","HEAD"],"AllowedHeaders":["authorization","x-amz-date","x-amz-content-sha256","range"],"ExposeHeaders":["Content-Range","Content-Length","ETag"],"MaxAgeSeconds":3600}]}`), keep the key out of the command line and of your history, and name no profile:

```
unset AWS_SESSION_TOKEN AWS_SECURITY_TOKEN AWS_PROFILE AWS_DEFAULT_PROFILE   # an AWS token in the shell would be sent to Backblaze
read -rs B2_KEY_ID; read -rs B2_APP_KEY
AWS_ACCESS_KEY_ID=$B2_KEY_ID AWS_SECRET_ACCESS_KEY=$B2_APP_KEY AWS_EC2_METADATA_DISABLED=true \
  aws s3api put-bucket-cors --bucket my-bucket --endpoint-url https://s3.us-west-004.backblazeb2.com \
  --region us-west-004 --cors-configuration file://cors.json
unset B2_KEY_ID B2_APP_KEY
```

If the viewer shows a network error when it opens a photo, this rule is the first thing to check.

## Rotate

- **B2 key:** make a new read-only key (bucket and folder limited) in B2, run `deploy.sh`, answer `y` to *Replace it*, then delete the old key in B2. The public function picks the new one up within 5 minutes.
- **Owner token:** run `deploy.sh`, answer `y` to *Make a new one*, copy the new token, enter it in the app. The old token stops working within 5 minutes.
- **Origin secret:** `GALLERY_ROTATE_ORIGIN=1 web/service/deploy.sh`. The API answers 404 for a few minutes while CloudFront and the functions update.
- **Lost phone or reset:** use *Cancel all links* in the app (`DELETE /api/owner/shares`), then rotate the owner token.

## Tear down

```
export GALLERY_AWS_PROFILE=gallery-share
web/service/teardown.sh
```

You type the account id and then the stack name. It empties the viewer bucket and deletes the stack (CloudFront can take 15 minutes or more), then offers to delete the SSM parameters and the artifacts bucket (they are not part of the stack). Your photos in B2 are not touched; every share link stops working. This is also the emergency stop for a flood of requests.

## Tests

No installs and no network. From the repository root (Node 22 or newer):

```
node --test "web/service/test/*.test.mjs"
```

(A bare directory path does not work on Node 24: use the glob.) They cover every route and refusal of the contract against fakes (including that each function refuses the other's routes, that only `X-Gallery-Owner` counts, that "cancel all" works and that the settings row is unreachable as a share), the SigV4 presign against the AWS documentation example and an independent Python computation (`python3 web/service/test/vectors.py` prints the expected URLs), the no-logging rule, `template.yaml` (its promises, the exact IAM actions per role, without AWS), a check that the commands each function sends are the ones its role grants, and both scripts run on a pseudo terminal against a fake `aws` (profile gates, no secret on a command line, file modes, the work folder removed, the uploads, teardown order). No test contacts AWS.

## Not verified

Written without access to AWS, so these are from memory or from local help text, and the first real deploy may show a mistake: the three managed CloudFront policy ids, the `InvokedViaFunctionUrl` permission (needed on newer accounts for a Function URL), the `nodejs24.x` runtime name, the Budgets property names, that a SecureString read through the default `aws/ssm` key needs no `kms:Decrypt` in the roles, that `Fn::If` hands the String `ReservedConcurrency` on as an integer, a `NoEcho` parameter used in an origin header and in Lambda environment variables, `aws cloudformation package` zipping the `src` folder, `aws ssm put-parameter --cli-input-json file://` (the CLI's own help documents `file://` for `--parameter-overrides`, which I read offline), the B2 CORS call, and a Backblaze key limited by `--name-prefix`. The Lambda concurrency quota of a new account decides whether a reservation is possible (see Cost).

## Later

- **Custom domain:** needs an ACM certificate in `us-east-1`, an alias on the distribution and a DNS record. It also lets you set a minimum TLS version of 1.2 (on the default `*.cloudfront.net` name CloudFront fixes it).
- **Path routing:** none is needed. Share links are fragments on `/` (`/#1...`, `/#2...`) and the library is the file `/library.html` (`docs/WEB_SHARING.md` sections 2 and 3), so `DefaultRootObject: index.html` is all CloudFront needs.

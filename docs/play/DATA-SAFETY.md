# Data safety form, answered from the code

The Play Console "Data safety" form (App content > Data safety). Each answer below says what the app does in code, which rule of Google's page it relies on, and what to click.

Tags used in this file:

- **CONFIRMED (URL, read 25 Dec 2026)**: the page text said it. Quotes are one short phrase.
- **UNVERIFIED**: from memory, from a summary of a page, or not on any page I could read. The live Console form can differ from help pages, so the owner re-reads every question in the form before submitting.
- **OWNER RE-CONFIRMS**: a judgement call or a form wording only the live form shows.

Code state read: main aa92dc7 (model downloads merged). Owner decision 25 Dec 2026: the Smart search, Live Text (OCR) and Cutout models are all **downloaded on request** through the model catalogue and the same consent flow; only the two People face models are inside the app. Not yet merged when this was written: the Live Text feature code (`feat/livetext`), Drives and Back up (`feat/usbbackup`), the new icon. Section 7 says how each changes the answers (none changes "collected"; one needs a wording check).

## 1. The answer in one box

| Form question | Recommended answer | Confidence |
|---|---|---|
| Does your app collect or share any of the required user data types? | **No** | Good. One judgement call (section 4), flagged OWNER RE-CONFIRMS |
| Data types, per type | None selected | Follows from the first answer |
| Is all of the user data collected by your app encrypted in transit? | Not asked if the first answer is No (UNVERIFIED that it is skipped). If it is asked: Yes. The only network traffic is https | Good |
| Do you provide a way for users to request that their data is deleted? | Not asked if the first answer is No (UNVERIFIED). If asked: see section 3 | Medium |
| Independent security review | No. Nothing has been reviewed by an outside lab. Do not tick it | Certain |
| Committed to follow the Play Families Policy | No. The app is not directed at children (see TARGET-AUDIENCE.md) | Certain |
| Privacy policy URL | Required even when nothing is collected. Use the public page made from `PRIVACY-POLICY.md` | CONFIRMED, see section 2 |

What users will then see on the listing: "No data collected" and "No data shared with third parties". This is an OBSERVATION of one unrelated gallery app's live Data safety page (https://play.google.com/store/apps/datasafety?id=org.fossify.gallery, read 25 Dec 2026), not policy text: the help page shows the label only as images. So the exact label wording is UNVERIFIED as primary text.

## 2. Google's definitions this relies on

All from https://support.google.com/googleplay/android-developer/answer/10787469, read 25 Dec 2026, unless another URL is named.

- **Collect.** CONFIRMED: "'Collect' means transmitting data from your app off a user's device."
- **Share.** CONFIRMED: "'Sharing' refers to transferring user data collected from your app to a third party."
- **On-device only is out of scope.** CONFIRMED: the page has a "Not in scope for data collection" list that includes "User data accessed by your app that is only processed locally on the user's device and not sent off device" which "does not need to be disclosed" (read in full on a second fetch, 25 Dec 2026). CONFIRMED (heading "Optional format for SDKs"): "Developers do not have to declare data access as collection if it occurs solely on the user's device".
- **Libraries count.** CONFIRMED: data transmitted off the device "by libraries and/or SDKs used in your app" counts. The release classpath has no analytics, ads, crash or network library (see section 5).
- **User-initiated transfer is not "sharing".** CONFIRMED (short phrase): "Transferring user data to a third party based on a specific user-initiated action". The page adds a condition about what the user reasonably expects. This covers Share, Vault export, settings backup and a drive backup the user starts (section 6).
- **Everyone fills the form.** CONFIRMED: "Even developers with apps that do not collect any user data must complete this form."
- **You are on the hook.** CONFIRMED: "You alone are responsible for making complete and accurate declarations in your app's store listing on Google Play." Also https://developer.android.com/privacy-and-security/declare-data-use: Google "may take appropriate action, including enforcement action" when behaviour and declaration differ.
- **Permissions are only indicators.** CONFIRMED (https://developer.android.com/privacy-and-security/declare-data-use): the guide lists things like READ_MEDIA_IMAGES, ACCESS_MEDIA_LOCATION and biometric workflows as signs that data may be accessed. The rule for on-device-only data above decides, not the permission.

Privacy policy rule. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/10787469, read 25 Dec 2026, second fetch): "Even developers with apps that do not collect any user data must complete this form and provide a link to their" privacy policy. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/10144311): the policy must be on an "active, publicly accessible and non-geofenced URL", "(no PDFs)" and "non-editable"; it must name the developer or the app; and "Apps that do not access any personal and sensitive user data must still submit a privacy policy." It must also be reachable inside the app (see PERMISSIONS.md section 7).

## 3. The security-practice questions

The page describes these questions (tool paraphrase, exact question text UNVERIFIED):

- **Encrypted in transit.** The only connection the app makes is https (the manifest sets `usesCleartextTraffic="false"`, `network_security_config.xml` has cleartext off and system certificates only, `net/HostPolicy.kt` refuses any scheme but https). Answer **Yes** if asked.
- **Deletion request.** The app collects nothing, so there is nothing for the developer to delete. If the form asks anyway, the honest answer is "users can delete all their data themselves": Settings in the app has a delete step for each kind of data, and uninstalling removes all of it (privacy policy section "Your choices"). Do not claim a developer-side deletion process that does not exist. OWNER RE-CONFIRMS the exact option wording in the live form. The separate account deletion rule does not apply: CONFIRMED (https://support.google.com/googleplay/android-developer/answer/13327111, read 25 Dec 2026) it covers apps where users "create an account from within your app", and "accounts that are created and operated offline are not app accounts". The Vault PIN is local and not an app account.
- **Independent security review.** No. CONFIRMED (partial) that the badge is shown only "Once the lab has verified your app satisfies all security requirements".
- **Families Policy commitment.** No.

## 4. The one judgement call: the model download and the IP address

What the app does. After consent it fetches model files (Smart search about 150 MB, Live Text OCR about 15 MB, Cutout 4.6 MB; the same consent sheet for each, or the one first-start screen that asks for all three together) with a plain https `GET` from `huggingface.co` (and its download servers under `hf.co`) and `github.com` (and `objects.githubusercontent.com`, `release-assets.githubusercontent.com`). Headers are fixed: user agent `Photos-model-download`, `Accept`, `Accept-Encoding: identity`, and `Range` and `If-Range` when resuming. No cookie, no referrer, no account, no identifier, nothing about photos. Source: `net/JdkTransport.kt`, `net/HostPolicy.kt`, `PRIVACY.md` section "The only network use". The host can see the phone's IP address and the file asked for, as any website can.

What Google's page says about IP addresses. CONFIRMED (FAQ "How should I treat the collection and use of IP addresses?"): developers should disclose IP addresses "based on their particular usage and practices", and "where developers use IP addresses as a means to determine location, then that data type should be declared". It also says approximate location "inferred, such as via IP address" must be disclosed. **The page does not say that every https request makes the IP address "collected", and it does not say it is exempt. It does not mention file downloads or CDNs at all.** (Read 25 Dec 2026; the tool that read the page reported no match for download, fetch or CDN.)

Recommendation: answer **No data collected, no data shared**.

Reasons, in order of weight:

1. The app never reads, stores or sends the IP address. It is the transport address of any request. The app's request carries no data about the user.
2. The file hosts are not asked to receive anything from the user. The app downloads public, fixed files. Nothing "collected from your app" is passed to a third party, which is what "share" means on the page.
3. Google ties IP-address disclosure to using it for location or identifiers. The app does neither.
4. A declaration is only useful if it fits a category. No data type on the form fits "the host's server log saw my IP". Declaring "approximate location" or "device ID" would be false.
5. The privacy policy states the IP visibility in plain words, so users are not misled. Keep that wording.

The risk: a reviewer may read "app transmits a request off the device" as collection. If Google asks, the reply is the facts in this section. The fallback is to change the answer to Yes and pick the closest category in the live form; I found none that fits, so do not do this pre-emptively. OWNER RE-CONFIRMS before the first submission and asks Play support if the live form shows a question that names IP addresses or network requests.

## 5. What the code audit found

Read from main b309490 on 25 Dec 2026. "No hits" means a case-insensitive grep over `app/src/main` found nothing.

| Check | Result |
|---|---|
| Network classes | A connection is opened only in `net/JdkTransport.kt`, for the model downloads, for the cloud backup and for its share links (the user's bucket, and a share service of the user's own through `net/ShareGateway.kt`) (the other `java.net` uses parse addresses or encode text). `NetworkOnlyInNetTest` fails the build if a network class appears anywhere outside `net/`, including `URL(`, `URI(`, `Socket`, `WebView`, `openStream`, `MediaPlayer`. No OkHttp, Retrofit, Ktor, Coil network module |
| Libraries on the release classpath | `app/src/test/resources/shipped-artifacts.txt` lists every artifact (192 artifact lines at b309490) and the test fails on any difference. Groups: androidx, Compose, Coil core and gif (no network artifact), Media3, kotlinx, okio, guava, Tink, Bouncy Castle, ONNX Runtime. No Firebase, Play Services, analytics, ads, crash reporting or attribution SDK |
| Web addresses in code | Only the model catalogue (`ml/ModelCatalog.kt`) and XMP namespace strings that are never opened. No links to web pages, no feedback or rate-the-app button, no `mailto:` |
| Media playback | Players only take `file` and `content` addresses (`LocalOnlyPlayback`, `LocalUris.isLocal`), except the cloud library's player, which takes only its own `cloudvid` address for a video open in the cloud library and reads it as encrypted parts from the user's own bucket or from the phone's saved, still encrypted, copy of those parts (`CloudVideoSource`, no web or file source; `NetworkOnlyInNetTest`), or a `content://media/` address when the same video is on the phone (`ContentDataSource`) |
| Logging | 110 `android.util.Log` calls (grep of `app/src/main`). They write to the phone's own log (logcat) with function-style prefixes: media ids, counts, sizes, a mime type, timings, exception class names and some exception messages (`e.message`), which the system can fill with a file name. No photo path, place or face value is logged on purpose. Nothing sends logs anywhere. Since 29 Dec the same lines also go to a local log file (`log/LogFile.kt`, Settings > Privacy > Log file): in a release build an error is written as its class and place, never its message, and the file stays on the phone (a computer can read it over USB; it is never sent). Release builds do not strip them (`proguard-rules.pro` has no `assumenosideeffects`). Low risk; see finding F4 |
| Crash and analytics | None. Google Play's own Android vitals collects crashes for users who share diagnostics. That is Google's collection of its own, not through any code in the app, and Google's page treats the Console's own vitals as not part of the form (UNVERIFIED: no page read for this) |
| Backup | `allowBackup="false"`, `dataExtractionRules` and `fullBackupContent` exclude `root`, `file`, `database`, `sharedpref`, `external` for cloud backup and device transfer. So Auto Backup sends nothing |
| Files written | Listed with sizes in `PRIVACY.md` and `settings/PrivacyReport.kt`, under `files`, `no_backup`, `databases`, `cache`. All private to the app |
| Files written outside the app | Only where the user picks: Vault export file, settings backup file, a copy to a folder, a cut-out PNG, a drive backup. All through Android's file pickers or share sheet |
| Advertising ID, device IDs | No hits for `AdvertisingId`, `ANDROID_ID`, `getSerial`, `getDeviceId`, `Build.SERIAL`, `TelephonyManager` |
| Permissions | See PERMISSIONS.md. INTERNET and ACCESS_NETWORK_STATE are present for the model download and for a cloud backup the user sets up |

## 6. Data type by data type

For each type on the form, what the app touches, and the answer. All are "not collected" because nothing leaves the phone for the developer, and the one transfer to a third party's servers is a cloud backup the user sets up, to a bucket the user owns, encrypted on the phone first (the row about it below is for the owner to re-confirm). "On device" below is Google's "only processed locally" case.

| Form category | What the app does with it | Leaves the phone? | Answer |
|---|---|---|---|
| Location > Approximate / Precise | Reads the GPS tag inside each photo (ACCESS_MEDIA_LOCATION) for the Map and Trips; saved in `places/locations.bin`. No device location is read: no ACCESS_FINE or COARSE_LOCATION | Only inside the photo files of a cloud backup the user sets up, encrypted on the phone (section 7), and in the originals a share link the user makes gives whoever has it | Not collected |
| Personal info (name, email, address, phone, IDs, other) | Names of people the user types in People are stored, encrypted, on the phone. No account, no sign-up | No | Not collected |
| Financial, Health and fitness, Messages, Contacts, Calendar | Not touched | n/a | Not collected |
| Photos and videos | Reads the library, makes thumbnails, indexes, edits, converts, cuts out, scans for faces (People, opt-in) and for search (Smart search, opt-in), all on the phone | Only if the user chooses Share, copy to a folder, Vault export or a drive backup, which are user-initiated transfers (section 2), or sets up a cloud backup: the files, their thumbnails and an index of them (names, folders, types, sizes, dates, dimensions, a fingerprint, the private-folder flag), encrypted on the phone, to the user's own bucket (section 7). A share link the user makes gives whoever has it the original files from that bucket (user-initiated, section 6 note) | Not collected (the cloud backup and share links rows of section 7 are for the owner to re-confirm) |
| Audio files > Music files | Not touched: the app has no audio list and asks for no audio permission | n/a | Not collected |
| Files and docs | Reads files the user picks (Smart search model files, Vault import) | No | Not collected |
| App activity > In-app search history | Recent searches are stored in `recent_searches.json` on the phone | No | Not collected |
| App activity > other | Settings, tags, ratings, hidden albums stored on the phone | No | Not collected |
| Web browsing history, Installed apps | No hits | n/a | Not collected |
| App info and performance (crash logs, diagnostics) | None sent. Local logcat lines, and a local log file (counts, ids and reasons, never file or place names; Settings > Privacy > Log file, on by default, Share log only when the user taps it). Never sent anywhere by the app | No | Not collected |
| Device or other IDs | None read | n/a | Not collected |
| Biometric or face data | Not a category on the form. Face vectors are computed on the phone, encrypted with an Android Keystore key, kept in `no_backup/people`, never sent. The Vault fingerprint check is done by Android; the app gets yes or no only | No | Not collected. Say it plainly in the privacy policy (done) |

**Share, Vault export, settings backup, drive backup.** These send the user's own file to a place the user picks. Google's page lists user-initiated transfers as not "sharing" (section 2). OWNER RE-CONFIRMS the phrase in the live form. A drive backup to a folder that is really a cloud provider (the picker can show cloud apps) is still the user's choice of destination. Say so in the in-app text and the listing. The listing does not say the app is not a cloud backup (it no longer can): it names the optional cloud backup to a bucket of the user's own, encrypted on the phone first, which is the row of section 7.

**Share links** (`sealed-bucket/spec/WEB_SHARING.md`, the words of the app's Privacy page and of the policy). A share link you make in the Cloud library gives whoever has it, and any service that carries it (mail, chat, a keyboard that syncs its clipboard), the original files it holds, with their names and dates and, if a photo or a video holds one, the place it was taken: they can keep them and send the link on. Opening a link shows your cloud's address, name and folder, and your provider sees which shared files are read, when, and from which internet address. Your share service, if you set one up, learns each link's id, the ids of its items and when it ends, and, when a link is opened, which of its items are fetched, when, and the internet addresses of the people who open it; never a file name, a decryption key or a photo. It holds a read-only key of your cloud that can read every encrypted file under the backup's folder but decrypt none of them, and opening a link made with it shows that key's ID. A link made without the service shows your backup key's ID instead (never the application key) and cannot be cancelled early: it works until its end, at most 7 days. Cancelling a link cannot take back a file someone already saved. For the form: the developer receives none of it; a link goes to people the user picks, by the user's own Copy or Share, which is the user-initiated transfer of section 2, and the share service runs in the user's own cloud account. OWNER RE-CONFIRMS with the cloud backup row of section 7.

## 7. What changes the answers

| Change | Effect on the form |
|---|---|
| Live Text feature code merged (`feat/livetext`) | The OCR models are downloaded like the others (same consent flow), so the answer to the form does not change. OCR text from photos is made and searched on the phone. Still not collected. Re-read: does it store recognised text in an index file? If so add the file to `PRIVACY.md` and the policy table. The form stays "No" |
| Cloud backup merged (`feat/cloud-backup`, 27 Dec 2026) | Photos and videos now leave the phone: encrypted on it with a key only the user holds (a recovery code the developer never sees), to a bucket the user owns at a provider the user chose, after the user allowed that exact host and bucket, on an unmetered network (usually Wi-Fi), or on mobile data for newly added items only if the user allows that. **The first answer of the form needs a decision again.** UNVERIFIED and OWNER RE-CONFIRMS: this change did not re-read Google's page. Read its rules on data that is end-to-end encrypted and on user-initiated transfers (answer/10787469) before answering. If they do not exempt this, answer **Yes, collected**, for Photos and videos (and Files and docs: the encrypted index), **not shared**, optional, purpose App functionality, encrypted in transit Yes, and say so in the privacy policy. The policy, the listing and the privacy page already name the cloud backup |
| Share links (`feat/share-app`, 29 Dec 2026) | Per link the phone writes one file to the user's own bucket, encrypted on the phone with a key that is only in the link and in the phone's sealed list of links, and, only with a share service of the user's own set up and allowed, sends that service the link's id, the ids of its items and when it ends, with the owner token. The link gives whoever has it the original files (names, dates, the place a photo or a video was taken) from the user's bucket. No server of the developer's is involved. Same decision as the cloud backup row; OWNER RE-CONFIRMS that a link the user copies or sends counts as user-initiated |
| Drives and Back up merged (`feat/usbbackup`) | Copies to a folder the user picks (USB, card, any provider the picker offers). User-initiated. A folder or drive copy is not a cloud service of ours: the pages say a copy goes where the user points it. The bucket is the row above, and only that row needs the form decision. The folder or drive copy alone leaves the form at "No" |
| Cutout and Live Text models downloaded on request (decided 25 Dec 2026) | Two more files from the same two hosts, the same headers, the same consent flow. Same answer. The Data safety form needs no separate line for them |
| Any analytics, crash reporting, ads, update check, remote config, in-app review or in-app update library | Re-answer the whole form. None is present now |
| A server of the owner's own | Re-answer and rewrite the policy |
| Photo or face data used to improve a model, or a cloud feature | Not planned. Stop and re-answer |

## 8. Steps for the owner in the Console

1. Play Console > the app > Policy and programs > App content > Data safety > Start.
2. Read the page "Provide information for Google Play's Data safety section" once, then compare each live question with sections 1 to 6.
3. "Does your app collect or share any of the required user data types?" Choose No.
4. If the form still shows the security practices page, fill it from section 3. Do not tick the independent review or the Families commitment.
5. Preview. The preview must read "No data collected" and "No data shared with third parties".
6. Save the privacy policy URL in App content > Privacy policy (it is required in any case).
7. Keep a screenshot of the submitted form. After any release that changes network use, permissions or libraries, redo this page.

## 9. Doc and code mismatches found while writing this page

| # | Where | What | Effect |
|---|---|---|---|
| F1 | `PRIVACY.md`, "Model downloads" table and "Third parties" | Say the Cutout model is downloaded. That is the decision (25 Dec 2026), and the catalogue lists it | **Fixed on `feat/cutoutdl`:** `assets/models/cutout_u2netp.onnx` is gone (the APK is about 4.6 MB smaller), `ml/cutout/CutoutAndroid.kt` reads the downloaded file through `CutoutModelSource` (size and SHA-256 checked at every load), and opening Cut out subject with no model shows the same consent sheet, then the download, then runs. The policy text here was already right. This row can go once the branch is merged |
| F2 | `PRIVACY.md` and `docs/models.md` section 10 | Live Text is listed as a downloaded model, and now the decision says the same. Its feature code is still only on `feat/livetext`, which bundles the files | A builder changes `feat/livetext` to read the OCR files from the catalogue download instead of bundling them, before it merges |
| F3 | `app/build.gradle.kts` line 198 | Comment says "Models are not bundled", but the People models are in `assets/models/` | Comment only: say "the two People models are bundled, the others are downloaded" |
| F4 | Log calls | 110 calls; release builds keep them. Some carry media ids, sizes and `e.message` (for example `CutoutExport`, `EditorSession`, `RotateEncoders`, `PermissionGate`) | Not collection (the log stays on the phone). Optionally strip `Log.d/i/v` in release with an R8 rule |

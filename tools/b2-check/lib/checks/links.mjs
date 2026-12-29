// Checks 5 and 6: presigned GETs (the share links) and CORS as a browser sees it. A refusal counts only after the same kind of
// request worked, so each sub-check has its baseline.

import { allowsOrigin, codeOf, corsWords, desc, putObject, skewSeconds, words } from './common.mjs';

const upload = async (ctx, f, name) => {
  const body = ctx.rand(3072);
  const up = await putObject(ctx, name, body);
  if (up.status === 200) return body;
  f.unsure(`the test object could not be uploaded (${desc(up)})`);
  return null;
};

/** 5: presigned GET: 1 hour and 7 days asserted, an unsigned Range asserted, longer lives recorded, a 2-second link must end. */
export const presign = {
  id: 5,
  name: 'presign',
  title: 'presigned GET',
  uploads: 3072,
  async run(ctx, f) {
    const key = `${ctx.prefix}c5-link.bin`;
    const body = await upload(ctx, f, 'c5-link.bin');
    if (!body) return '';
    const fetchLink = (url, headers = {}) => ctx.client.send({ url, headers });
    const hour = ctx.client.presignedUrl(key, 3600);
    const r1 = await fetchLink(hour);
    f.note(`X-Amz-Expires=3600: ${desc(r1)}`);
    f.expect(r1.status === 200 && r1.body.equals(body), `a 1-hour link answered ${r1.status} (or other bytes), not 200 with the object`);
    const r2 = await fetchLink(hour, { range: 'bytes=10-99' });
    f.note(`the same link with an unsigned Range bytes=10-99: ${desc(r2)}, Content-Range ${r2.headers['content-range'] ?? 'none'}`);
    f.expect(r2.status === 206 && r2.headers['content-range'] === 'bytes 10-99/3072' && r2.body.equals(body.subarray(10, 100)), `the link with an unsigned Range answered ${r2.status} with Content-Range ${r2.headers['content-range'] ?? 'none'}, not 206 with bytes 10-99/3072`);
    const lives = {};
    for (const s of [604800, 604801, 2592000]) {
      const r = await fetchLink(ctx.client.presignedUrl(key, s));
      lives[s] = r.status === 200 ? 'accepted' : `refused ${r.status} ${codeOf(r)}`;
      f.note(`X-Amz-Expires=${s}: ${desc(r)}`);
    }
    f.expect(lives[604800] === 'accepted', `a 7-day link (604800) was ${lives[604800]}: the app's longest share life does not work`);
    const short = ctx.client.presignedUrl(key, 2);
    const atOnce = await fetchLink(short);
    const skew = skewSeconds(atOnce);
    f.note(`X-Amz-Expires=2, at once: ${desc(atOnce)}; B2's clock is ${skew === null ? 'unknown' : `${skew} s from this machine's`}`);
    let ending = 'not tested';
    if (atOnce.status !== 200) {
      f.unsure(`a 2-second link was refused at once (${atOnce.status} ${codeOf(atOnce)}), so its end cannot be seen`);
    } else {
      await ctx.sleep(4000);
      const late = await fetchLink(short);
      f.note(`the same 2-second link 4 s later: ${desc(late)}`);
      ending = late.status === 200 ? 'still answered' : `refused ${late.status} ${codeOf(late)}`;
      if (late.status === 200 && (skew === null || Math.abs(skew) >= 2)) f.unsure(`a 2-second link still answered 4 s later, but B2's clock is ${skew ?? 'an unknown number of'} s off, so it may not have ended yet`);
      else f.expect(late.status !== 200, 'a 2-second link still answered 4 s later: B2 does not end presigned links on time');
    }
    return `1 hour and 7 days work, an unsigned Range gives 206; 604801: ${lives[604801]}; 2592000: ${lives[2592000]}; an ended link: ${ending}`;
  },
};

const ASKED = ['range', 'authorization', 'x-amz-date', 'x-amz-content-sha256'];

/** 6 (informational): which access-control headers come back on a preflight, a presigned ranged GET, two errors and a listing. */
export const cors = {
  id: 6,
  name: 'cors',
  title: 'CORS as a browser sees it',
  uploads: 3072,
  async run(ctx, f) {
    const key = `${ctx.prefix}c6-cors.bin`;
    if (!(await upload(ctx, f, 'c6-cors.bin'))) return '';
    const origin = { origin: ctx.origin };
    const pre = await ctx.client.request({ method: 'OPTIONS', key, auth: 'none', headers: { ...origin, 'access-control-request-method': 'GET', 'access-control-request-headers': ASKED.join(',') } });
    const link = ctx.client.presignedUrl(key, 3600);
    const get = await ctx.client.send({ url: link, headers: { ...origin, range: 'bytes=10-99' } });
    const missing = await ctx.client.request({ method: 'GET', key: `${ctx.prefix}c6-missing.bin`, unsigned: origin });
    const bad = await ctx.client.send({ url: link.replace(/.$/, (c) => (c === '0' ? '1' : '0')), headers: origin });
    const listing = await ctx.client.request({ method: 'GET', query: [['list-type', '2'], ['prefix', ctx.prefix], ['max-keys', '1']], unsigned: origin });
    const answers = { 'preflight OPTIONS': pre, 'presigned GET with Range': get, 'GET of a missing object': missing, 'presigned GET with a bad signature': bad, 'ListObjectsV2': listing };
    for (const [what, r] of Object.entries(answers)) f.note(`${what}: ${desc(r)}; ${corsWords(r)}`);
    f.expect(get.status === 206, `the presigned ranged GET answered ${get.status}, not 206`);
    f.expect(missing.status === 404, `the GET of a missing object answered ${missing.status}, not 404`);
    f.expect(bad.status === 403, `the GET with a bad signature answered ${bad.status}, not 403`);
    f.expect(listing.status === 200, `the listing answered ${listing.status}, not 200`);
    const any = Object.values(answers).some((r) => corsWords(r) !== 'no CORS headers');
    const exposed = words(get.headers['access-control-expose-headers']);
    const readable = allowsOrigin(get, ctx.origin) && (exposed.includes('content-range') || exposed.includes('*'));
    const allowed = words(pre.headers['access-control-allow-headers']);
    const preflightOk = pre.status < 300 && allowsOrigin(pre, ctx.origin) && (allowed.includes('*') || ASKED.every((h) => allowed.includes(h)));
    const errorsCarry = allowsOrigin(missing, ctx.origin) && allowsOrigin(bad, ctx.origin);
    const facts = `preflight ${preflightOk ? 'allows' : 'does not allow'} the library's headers; error answers ${errorsCarry ? 'carry' : 'do not carry'} CORS headers; the listing is ${allowsOrigin(listing, ctx.origin) ? '' : 'not '}readable by a page`;
    f.note(`a browser on ${ctx.origin} could ${readable ? '' : 'not '}read Content-Range of the presigned ranged GET`);
    if (!any) f.unsure(`no CORS headers came back (expected with no CORS rule on the bucket): a page on ${ctx.origin} could read none of these answers`);
    else f.expect(readable && preflightOk, `CORS headers came back, but ${readable ? 'the preflight does not allow the library headers' : 'a page could not read Content-Range of a presigned ranged GET'}; ${facts}`);
    return `a page on ${ctx.origin} can read Content-Range of a presigned ranged GET; ${facts}`;
  },
};

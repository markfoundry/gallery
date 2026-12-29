// The link's fragment: both forms read exactly, the Kotlin links read back, and every malformed shape refused.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { decode } from '../viewer/lib/b64.js';
import { parseLink } from '../viewer/lib/link.js';
import { loadShareFixtures, refusal } from './helpers.mjs';

const { said, text } = loadShareFixtures();
const fragmentOf = (link) => link.slice(link.indexOf('#') + 1);
const tier1 = fragmentOf(text('link-tier1.txt'));
const tier2 = fragmentOf(text('link-tier2.txt'));
const s = said.tier2.s;
const id = said.tier2.shareId;
const address = Buffer.from('https://host.example/bucket/s/' + id + '?x=1').toString('base64url');

test('the links the app made are read: tier 1 with its manifest address, tier 2 without', () => {
  const one = parseLink(tier1);
  assert.deepEqual([one.tier, one.id, one.s], [1, said.tier1.shareId, decode(said.tier1.s)]);
  assert.match(one.manifestUrl, new RegExp(`^https://${said.bucket.host}/${said.bucket.bucket}/phone/s/${said.tier1.shareId}\\?`));
  const two = parseLink(`#${tier2}`);
  assert.deepEqual([two.tier, two.id, two.s, two.manifestUrl], [2, said.tier2.shareId, decode(said.tier2.s), null]);
});

test('a link of the right shape is read, whatever the address is (the pin decides that)', () => {
  assert.equal(parseLink(`1.${s}.${id}.${address}`).manifestUrl, `https://host.example/bucket/s/${id}?x=1`);
});

test('every malformed link is a link error', async () => {
  const cases = {
    'tier 0': `0.${s}.${id}`, 'tier 3': `3.${s}.${id}`, 'tier 01': `01.${s}.${id}`, 'tier 1 with three parts': `1.${s}.${id}`,
    'tier 2 with four parts': `2.${s}.${id}.${address}`, 'tier 2 with five': `2.${s}.${id}.${address}.x`, 'S too short': `2.${s.slice(0, -4)}.${id}`, 'S too long': `2.${s}AAAA.${id}`,
    'S with padding': `2.${s}=.${id}`, 'S with a standard alphabet character': `2.${s.slice(0, 5)}+${s.slice(6)}.${id}`, 'S not canonical': `2.${s.slice(0, -1)}B.${id}`,
    'id upper case': `2.${s}.${id.toUpperCase()}`, 'id 31 characters': `2.${s}.${id.slice(1)}`, 'id 33': `2.${s}.${id}0`, 'id not hex': `2.${s}.${'g'.repeat(32)}`,
    'address not base64url': `1.${s}.${id}.@@@@`, 'address empty': `1.${s}.${id}.`, 'address not canonical': `1.${s}.${id}.${address.slice(0, -1)}B`,
    'address not UTF-8': `1.${s}.${id}.${Buffer.from([0xff, 0xfe, 0xfd]).toString('base64url')}`, 'address with a space': `1.${s}.${id}.${Buffer.from('https://a.example/x y').toString('base64url')}`,
    'address with a line break': `1.${s}.${id}.${Buffer.from('https://a.example/x\ny').toString('base64url')}`,
    'address of another share (one slip in the id)': `1.${s}.${id}.${Buffer.from(`https://host.example/bucket/s/${id.slice(0, -1)}0?x=1`).toString('base64url')}`, 'address of an item': `1.${s}.${id}.${Buffer.from(`https://host.example/bucket/o/${id}?x=1`).toString('base64url')}`,
    'address with the id only in the query': `1.${s}.${id}.${Buffer.from(`https://host.example/bucket/s/x?y=/s/${id}`).toString('base64url')}`,
    'a space around': ` 2.${s}.${id}`, 'a trailing space': `2.${s}.${id} `, 'a trailing dot': `2.${s}.${id}.`, 'a flood': 'x'.repeat(9000),
    'an address over 4096 bytes': `1.${s}.${id}.${Buffer.from('https://a.example/' + 'x'.repeat(4100)).toString('base64url')}`,
  };
  for (const [name, bad] of Object.entries(cases)) assert.equal((await refusal(() => parseLink(bad)).catch((e) => { throw new Error(`${name}: ${e.message}`); })).why, 'link', name);
});

test('no link at all (as after a reload, which has no fragment) is its own refusal, so the page can say why instead of blaming the link', async () => {
  for (const none of ['', '#', undefined, null, 5, {}]) assert.equal((await refusal(() => parseLink(none))).why, 'no-link', String(none));
});

// The tiny ListObjectsV2 reader, on what S3 sends and on hostile pages.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { parseListPage, unescapeXml } from '../viewer/lib/xml.js';

const page = (contents, tail = '') =>
  `<?xml version="1.0" encoding="UTF-8"?>\n<ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/"><Name>b</Name><Prefix>x/</Prefix>${contents}${tail}</ListBucketResult>`;
const item = (key, size) => `<Contents><Key>${key}</Key><LastModified>2026-01-01T00:00:00.000Z</LastModified><ETag>&quot;e&quot;</ETag><Size>${size}</Size><StorageClass>STANDARD</StorageClass></Contents>`;

test('a page of S3: keys, sizes, and the token only when it is truncated', () => {
  const p = parseListPage(page(item('x/a', 10) + item('x/b', 0), '<IsTruncated>true</IsTruncated><NextContinuationToken>1ab/+=</NextContinuationToken><KeyCount>2</KeyCount>'));
  assert.deepEqual(p, { objects: [{ key: 'x/a', size: 10 }, { key: 'x/b', size: 0 }], next: '1ab/+=' });
  assert.equal(parseListPage(page(item('x/a', 1), '<IsTruncated>false</IsTruncated><NextContinuationToken>t</NextContinuationToken>')).next, null);
  assert.equal(parseListPage(page(item('x/a', 1))).next, null);
  assert.deepEqual(parseListPage(page('', '<IsTruncated>true</IsTruncated>')), { objects: [], next: null });
});

test('entities are resolved once, numeric ones included', () => {
  assert.equal(unescapeXml('a&amp;lt;b &lt;&gt;&quot;&apos;&amp; &#65;&#x42; &#xD800; &#1114112; &bogus;'), 'a&lt;b <>"\'& AB &#xD800; &#1114112; &bogus;');
  assert.equal(parseListPage(page(item('x/a&amp;b', 1))).objects[0].key, 'x/a&b');
});

test('hostile pages are read without throwing, and nothing in them is guessed at', () => {
  // A field inside an object is not the page's own; a token outside a truncated page is not followed.
  assert.equal(parseListPage(page(`<Contents><Key>x/a</Key><Size>1</Size><IsTruncated>true</IsTruncated><NextContinuationToken>evil</NextContinuationToken></Contents>`)).next, null);
  // No key, a raw < in a key, CDATA, a nested element: the object is left out. A size that is not plain digits is -1.
  const odd = parseListPage(page(['<Contents><Size>5</Size></Contents>', '<Contents><Key>x/<b></Key></Contents>', '<Contents><Key><![CDATA[x/c]]></Key></Contents>',
    item('x/d', '-5'), item('x/e', '1e3'), item('x/f', '99999999999999999999'), item('x/g', ' 7 '), item('x/h', '')].join('')));
  assert.deepEqual(odd.objects, [{ key: 'x/d', size: -1 }, { key: 'x/e', size: -1 }, { key: 'x/f', size: -1 }, { key: 'x/g', size: 7 }, { key: 'x/h', size: -1 }]);
  for (const junk of ['', 'not xml', '<Contents>', '<Contents><Key>x/a</Key>', '</Contents><Contents>', '<'.repeat(10_000), '<Contents>'.repeat(5_000), '\u0000\uffff']) {
    assert.ok(Array.isArray(parseListPage(junk).objects), JSON.stringify(junk.slice(0, 20)));
  }
  assert.deepEqual(parseListPage('<Contents attr="1"><Key a="b">x/a</Key><Size>3</Size></Contents >').objects, [{ key: 'x/a', size: 3 }]);
});

test('a hostile page of the largest size read (8 MiB) is read in time: unclosed objects, fields and attributes', () => {
  for (const junk of ['<Contents>'.repeat(800_000), `<Contents>${'<Key '.repeat(1_600_000)}</Contents>`, `<Contents ${'a'.repeat(8_000_000)}`, '<Contents><Key>'.repeat(500_000)]) {
    const t = Date.now();
    parseListPage(junk);
    assert.ok(Date.now() - t < 2000, `${junk.slice(0, 15)}: ${Date.now() - t} ms`);
  }
});

test('a big page is read in time', () => {
  const big = page(Array.from({ length: 1000 }, (_, i) => item(`x/${String(i).padStart(32, '0')}`, 1000 + i)).join(''));
  const t = Date.now();
  assert.equal(parseListPage(big).objects.length, 1000);
  assert.ok(Date.now() - t < 1000);
});

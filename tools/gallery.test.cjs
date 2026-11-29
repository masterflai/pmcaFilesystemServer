'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { dateBound, records, splitParts, sizeText } = require('../app/src/main/assets/gallery.js');

test('UTC inclusive start and next-day exclusive end', () => {
  assert.equal(dateBound('2026-11-24', 'utc', false), Date.UTC(2026, 10, 24));
  assert.equal(dateBound('2026-12-31', 'utc', true), Date.UTC(2027, 0, 1));
  assert.equal(dateBound('', 'utc', true), null);
});
test('local day boundaries use calendar days across DST', () => {
  process.env.TZ = 'America/New_York';
  const start = dateBound('2026-03-08', 'local', false);
  const end = dateBound('2026-03-08', 'local', true);
  assert.equal(end - start, 23 * 60 * 60 * 1000);
});
test('parses escaped file paths without losing literal backslashes', () => {
  const data = records('# pmca-photo v=1 count=1\n/DCIM/a\\tb\\\\t.JPG\t0\t12\timage\n');
  assert.equal(data.header.count, '1');
  assert.deepEqual(data.rows[0], ['/DCIM/a\tb\\t.JPG', '0', '12', 'image']);
  assert.throws(() => records('<html>error</html>'));
});
test('ZIP parts enforce both byte and file limits with exact boundary allowed', () => {
  const gib = 1024 ** 3;
  assert.deepEqual(splitParts([{ size: gib }, { size: 1 }]).map(p => p.length), [1, 1]);
  assert.deepEqual(splitParts(Array.from({ length: 452 }, () => ({ size: 1 }))).map(p => p.length), [200, 200, 52]);
  assert.equal(splitParts([{ size: gib / 2 }, { size: gib / 2 }]).length, 1);
  for (const size of [gib + 1, -1, NaN]) assert.throws(() => splitParts([{ size }]));
  assert.deepEqual(splitParts([]), []);
  assert.equal(sizeText(gib), '1.0 GiB');
});

'use strict';
// Run with NODE_PATH pointing to a temporary Playwright install; no production dependencies.
const { chromium, webkit } = require('playwright');
const http = require('node:http');
const fs = require('node:fs/promises');
const path = require('node:path');
const assert = require('node:assert/strict');

const assets = path.resolve(__dirname, '../app/src/main/assets');
const pixel = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64');
let activeImages = 0, maxImages = 0, previewRequests = 0;
const requests = [];
const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost'); requests.push(url);
  try {
    if (['/', '/gallery.js', '/gallery.css'].includes(url.pathname)) {
      const name = url.pathname === '/' ? 'index.html' : url.pathname.slice(1);
      res.setHeader('Content-Type', name.endsWith('.js') ? 'application/javascript' : name.endsWith('.css') ? 'text/css' : 'text/html');
      res.end(await fs.readFile(path.join(assets, name))); return;
    }
    if (url.pathname === '/api/v1/photos.txt') {
      const kind = url.searchParams.get('kind');
      // Delayed responses exercise obsolete filter requests.
      await new Promise(resolve => setTimeout(resolve, kind === 'image' ? 120 : 10));
      if (url.searchParams.get('captured_from') === String(Date.UTC(2099, 0, 1))) {
        res.end('# pmca-photos v=1 next_offset=-1\n'); return;
      }
      if (url.searchParams.get('captured_from') === String(Date.UTC(2098, 0, 1))) {
        res.writeHead(503); res.end('native photo API unavailable'); return;
      }
      const offset = Number(url.searchParams.get('offset') || 0);
      const photos = Array.from({ length: Math.min(48, 452 - offset) }, (_, i) => {
        const id = offset + i;
        return `${id}\t${Date.UTC(2026, 10, 24) - id * 1000}\t${kind === 'raw' ? 0 : 1}\t${kind === 'image' ? 0 : 1}\n`;
      }).join('');
      res.end(`# pmca-photos v=1 catalog_count=452 next_offset=${offset + 48 < 452 ? offset + 48 : -1}\n` + photos); return;
    }
    if (url.pathname === '/api/v1/photo.txt') {
      const id = url.searchParams.get('id');
      res.end(`# pmca-photo v=1 count=2\n/storage/sdcard0/DCIM/F${id}/A.JPG\t0\t10000000\timage\n/storage/sdcard0/DCIM/F${id}/A.ARW\t0\t25000000\traw\n`); return;
    }
    if (url.pathname === '/api/v1/thumbnail' || url.pathname === '/api/v1/preview') {
      activeImages++; maxImages = Math.max(maxImages, activeImages);
      if (url.pathname.endsWith('preview')) previewRequests++;
      await new Promise(resolve => setTimeout(resolve, 15));
      activeImages--;
      if (url.searchParams.get('id') === '3') { res.writeHead(404); res.end('missing rendition'); return; }
      res.setHeader('Content-Type', 'image/png'); res.end(pixel); return;
    }
    if (url.pathname === '/api/v1/photos.zip' || url.pathname === '/api/v1/original') {
      res.setHeader('Content-Disposition', 'attachment; filename="test-download.zip"'); res.end('download fixture'); return;
    }
    res.writeHead(404); res.end('not found');
  } catch (error) { res.writeHead(500); res.end(String(error)); }
});

async function run(browserType, name, viewport, isMobile) {
  const browser = await browserType.launch(browserType === chromium ? { executablePath: process.env.CHROMIUM || '/usr/local/bin/chromium', args: ['--no-sandbox'] } : {});
  const context = await browser.newContext({ viewport, isMobile, hasTouch: isMobile, timezoneId: 'America/New_York', acceptDownloads: true });
  const page = await context.newPage(); const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.goto(`http://127.0.0.1:${server.address().port}`);
  await page.waitForSelector('.card');
  assert.equal(await page.locator('.card').count(), 48);
  assert.equal(previewRequests, 0, 'previews only on demand');
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, 'no horizontal overflow');
  assert.ok(maxImages <= 2, 'bounded thumbnail concurrency');
  await page.locator('.card input').first().check();
  await page.waitForFunction(() => document.querySelector('#selection-total').textContent.startsWith('1 files selected') && !document.querySelector('#prepare').disabled);
  await page.getByRole('button', { name: 'Next page', exact: true }).click();
  await page.waitForFunction(() => document.querySelector('#status').textContent.includes('Page 2'));
  assert.match(await page.locator('#selection-total').textContent(), /^1 files/);
  await page.getByRole('button', { name: 'Previous page', exact: true }).click();
  await page.waitForFunction(() => document.querySelector('#status').textContent.includes('Page 1'));
  assert.equal(await page.locator('.card input').first().isChecked(), true);
  await page.getByRole('button', { name: 'Preview photo 0', exact: true }).click();
  await page.waitForSelector('#originals a');
  assert.equal(await page.locator('#originals a').count(), 2);
  await page.waitForSelector('#preview-image:not([hidden])');
  assert.equal(await page.evaluate(() => document.querySelector('.dialog').scrollWidth <= document.querySelector('.dialog').clientWidth), true);
  const originalEvent = page.waitForEvent('download');
  await page.locator('#originals a').first().click();
  assert.equal((await originalEvent).suggestedFilename(), 'test-download.zip');
  await page.getByRole('button', { name: 'Close preview', exact: true }).click();
  await page.getByRole('button', { name: 'Select this page', exact: true }).click();
  await page.waitForFunction(() => document.querySelector('#selection-total').textContent.startsWith('96 files selected') && !document.querySelector('#prepare').disabled);
  await page.getByRole('button', { name: 'Prepare ZIP downloads', exact: true }).click();
  assert.equal(await page.locator('#bundles a').count(), 2, 'split 1.68 GB selection');
  const downloadEvent = page.waitForEvent('download');
  await page.locator('#bundles a').first().click();
  assert.equal((await downloadEvent).suggestedFilename(), 'test-download.zip');
  await page.selectOption('#kind', 'image');
  await page.getByRole('button', { name: 'Apply filters', exact: true }).click();
  await page.selectOption('#kind', 'raw');
  await page.getByRole('button', { name: 'Apply filters', exact: true }).click();
  await page.waitForSelector('.card');
  await page.waitForFunction(() => document.querySelector('#gallery').getAttribute('aria-busy') === 'false');
  assert.equal(await page.locator('.card').first().locator('input').count(), 1);
  assert.match(await page.locator('.card').first().locator('input').getAttribute('data-file'), /:raw$/);
  await page.selectOption('#zone', 'utc');
  await page.fill('#from', '2099-01-01');
  await page.getByRole('button', { name: 'Apply filters', exact: true }).click();
  await page.waitForFunction(() => document.querySelector('#status').textContent.includes('No photos'));
  assert.match(await page.locator('#selection-total').textContent(), /^96 files/);
  await page.fill('#from', '2098-01-01');
  await page.getByRole('button', { name: 'Apply filters', exact: true }).click();
  await page.waitForFunction(() => document.querySelector('#error').textContent.includes('503'));
  await page.fill('#from', '');
  await page.getByRole('button', { name: 'Apply filters', exact: true }).click();
  await page.waitForSelector('.card');
  await page.getByRole('button', { name: 'Clear selection', exact: true }).click();
  assert.match(await page.locator('#selection-total').textContent(), /^0 files/);
  assert.equal(await page.locator('#prepare').isDisabled(), true);
  if (isMobile) {
    for (const shape of [{ width: 320, height: 568 }, { width: 844, height: 390 }]) {
      await page.setViewportSize(shape);
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, 'narrow/landscape phone has no horizontal overflow');
    }
    await page.setViewportSize(viewport);
  }
  assert.deepEqual(errors, []);
  await page.screenshot({ path: `/tmp/opencode/gallery-${name}.png`, fullPage: true });
  console.log(`${name}: layout, paging, selections, preview, multipart downloads, filter cancellation, empty/error states passed`);
  await browser.close();
}
(async () => {
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  try {
    await run(chromium, 'desktop', { width: 1366, height: 900 }, false);
    previewRequests = 0; maxImages = 0;
    await run(process.env.WEBKIT ? webkit : chromium, 'phone', { width: 390, height: 844 }, true);
  } finally { server.closeAllConnections(); server.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });

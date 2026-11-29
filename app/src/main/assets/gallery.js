(function () {
  'use strict';
  const MAX_BYTES = 1024 * 1024 * 1024;
  const MAX_FILES = 200;
  function dateBound(value, zone, nextDay) {
    if (!value) return null;
    const parts = value.split('-').map(Number);
    const day = parts[2] + (nextDay ? 1 : 0);
    return zone === 'utc' ? Date.UTC(parts[0], parts[1] - 1, day) : new Date(parts[0], parts[1] - 1, day).getTime();
  }
  function unescapeField(value) {
    return value.replace(/\\([\\tnr])/g, (_, ch) => ({ '\\': '\\', t: '\t', n: '\n', r: '\r' }[ch]));
  }
  function records(text) {
    const lines = text.trim().split('\n');
    if (!lines[0].startsWith('# pmca-photo')) throw new Error('Unexpected camera response');
    const header = {};
    lines.shift().split(' ').forEach(item => { const at = item.indexOf('='); if (at > 0) header[item.slice(0, at)] = item.slice(at + 1); });
    return { header, rows: lines.filter(Boolean).map(line => line.split('\t').map(unescapeField)) };
  }
  function splitParts(files) {
    const parts = [];
    let part = [], bytes = 0;
    files.forEach(file => {
      if (!Number.isSafeInteger(file.size) || file.size < 0 || file.size > MAX_BYTES) throw new Error('A file exceeds the 1 GiB ZIP limit. Download it individually.');
      if (part.length && (bytes + file.size > MAX_BYTES || part.length === MAX_FILES)) {
        parts.push(part); part = []; bytes = 0;
      }
      part.push(file); bytes += file.size;
    });
    if (part.length) parts.push(part);
    return parts;
  }
  function sizeText(size) {
    if (size < 1024) return size + ' B';
    const unit = size >= 1024 * 1024 * 1024 ? 3 : size >= 1024 * 1024 ? 2 : 1;
    return (size / Math.pow(1024, unit)).toFixed(1) + ' ' + ['', 'KiB', 'MiB', 'GiB'][unit];
  }
  if (typeof module !== 'undefined' && module.exports) { module.exports = { dateBound, records, splitParts, sizeText }; return; }
  const $ = id => document.getElementById(id);
  const selected = new Map(), pending = new Set(), details = new Map();
  let generation = 0, pageController, offsets = [0], page = 0, nextOffset = -1, currentPhotos = [];
  let imageUrls = [], observer, previewController, previewUrl, returnFocus;
  let queue = [], running = 0;
  function task(work, signal) {
    return new Promise((resolve, reject) => { queue.push({ work, signal, resolve, reject }); pump(); });
  }
  function pump() {
    while (running < 2 && queue.length) {
      const job = queue.shift();
      if (job.signal.aborted) { job.reject(new DOMException('Aborted', 'AbortError')); continue; }
      running++;
      Promise.resolve().then(job.work).then(job.resolve, job.reject).finally(() => { running--; pump(); });
    }
  }
  async function response(url, signal) {
    const result = await fetch(url, { signal, cache: 'no-store' });
    if (!result.ok) throw new Error('Camera HTTP ' + result.status + ': ' + (await result.text()).trim());
    return result;
  }
  function error(err) { if (err.name !== 'AbortError') $('error').textContent = err.message + ' Retry the action or check the camera connection.'; }
  function key(id, kind) { return id + ':' + kind; }
  function updateSelection() {
    const files = Array.from(selected.values());
    $('selection-total').textContent = files.length + ' files selected · ' + sizeText(files.reduce((sum, file) => sum + file.size, 0)) + (pending.size ? ' · resolving ' + pending.size : '');
    $('prepare').disabled = !files.length || pending.size > 0;
    $('bundles').replaceChildren();
    document.querySelectorAll('input[data-file]').forEach(input => { input.checked = selected.has(input.dataset.file) || pending.has(input.dataset.file); });
  }
  async function getDetails(id, signal) {
    if (!details.has(id)) {
      const data = records(await (await response('/api/v1/photo.txt?id=' + encodeURIComponent(id), signal)).text());
      const files = data.rows.map(row => ({ id, path: row[0], size: Number(row[2]), kind: row[3] }));
      if (!files.length || files.some(file => !['image', 'raw'].includes(file.kind) || !Number.isSafeInteger(file.size) || file.size < 0)) throw new Error('Invalid original metadata');
      details.set(id, files);
    }
    return details.get(id);
  }
  function choice(id, kind) {
    const label = document.createElement('label'), input = document.createElement('input');
    const token = key(id, kind);
    input.type = 'checkbox'; input.dataset.file = token;
    input.checked = selected.has(token) || pending.has(token);
    input.addEventListener('change', async () => {
      if (!input.checked) { pending.delete(token); selected.delete(token); updateSelection(); return; }
      pending.add(token); updateSelection();
      const version = generation, signal = pageController.signal;
      try {
        const files = await task(() => getDetails(id, signal), signal);
        if (version !== generation || !pending.has(token)) return;
        const file = files.find(item => item.kind === kind);
        if (!file) throw new Error('Original missing; refresh the page');
        selected.set(token, file);
      } catch (err) { if (version === generation) error(err); }
      finally { if (version === generation) { pending.delete(token); updateSelection(); } }
    });
    label.append(input, kind === 'image' ? 'JPEG' : 'RAW');
    return label;
  }
  function photoDate(value) {
    return new Date(Number(value)).toLocaleString(undefined, appliedZone === 'utc' ? { timeZone: 'UTC' } : {});
  }
  function thumbnail(button, id, version, signal) {
    task(async () => {
      const blob = await (await response('/api/v1/thumbnail?id=' + encodeURIComponent(id), signal)).blob();
      if (version !== generation) return;
      const url = URL.createObjectURL(blob); imageUrls.push(url);
      const image = document.createElement('img'); image.alt = ''; image.src = url;
      image.onerror = () => { button.textContent = 'Thumbnail unavailable · Open preview'; };
      button.replaceChildren(image);
    }, signal).catch(err => { if (version === generation && err.name !== 'AbortError') button.textContent = 'Thumbnail unavailable · Open preview'; });
  }
  function render(photos, version, signal) {
    if ('IntersectionObserver' in window) observer = new IntersectionObserver(entries => entries.forEach(entry => {
      if (entry.isIntersecting) { observer.unobserve(entry.target); thumbnail(entry.target, entry.target.dataset.id, version, signal); }
    }), { rootMargin: '150px' });
    photos.forEach(photo => {
      const card = document.createElement('article'); card.className = 'card';
      const button = document.createElement('button'); button.type = 'button'; button.className = 'photo-open'; button.dataset.id = photo.id;
      button.textContent = 'Open preview'; button.setAttribute('aria-label', 'Preview photo ' + photo.id);
      button.onclick = () => openPreview(photo);
      const date = document.createElement('p'); date.textContent = photoDate(photo.capturedAt) + ' · #' + photo.id;
      const choices = document.createElement('div'); choices.className = 'choices';
      if (photo.jpeg) choices.append(choice(photo.id, 'image'));
      if (photo.raw) choices.append(choice(photo.id, 'raw'));
      card.append(button, date, choices); $('gallery').append(card);
      if (observer) observer.observe(button); else thumbnail(button, photo.id, version, signal);
    });
  }
  let applied = new URLSearchParams(), appliedZone = 'local', appliedKind = 'all';
  async function loadPage() {
    const version = ++generation;
    if (pageController) pageController.abort();
    pageController = new AbortController();
    if (observer) { observer.disconnect(); observer = null; }
    imageUrls.forEach(url => URL.revokeObjectURL(url)); imageUrls = [];
    pending.clear(); updateSelection();
    closePreview(); $('gallery').replaceChildren(); $('error').textContent = '';
    $('status').textContent = 'Loading photos…'; $('gallery').setAttribute('aria-busy', 'true');
    $('previous').disabled = $('next').disabled = $('select-page').disabled = true;
    currentPhotos = [];
    const params = new URLSearchParams(applied); params.set('offset', offsets[page]); params.set('limit', '48');
    try {
      const data = records(await (await response('/api/v1/photos.txt?' + params, pageController.signal)).text());
      if (version !== generation) return;
      nextOffset = Number(data.header.next_offset);
      if (!Number.isInteger(nextOffset) || (nextOffset !== -1 && nextOffset <= offsets[page])) throw new Error('Invalid camera page offset');
      currentPhotos = data.rows.map(row => ({ id: row[0], capturedAt: row[1], jpeg: row[2] === '1', raw: row[3] === '1' }));
      $('status').textContent = (currentPhotos.length ? currentPhotos.length + ' photos on this page' : 'No photos in this range') + ' · Page ' + (page + 1) + (nextOffset >= 0 ? ' · More available' : ' · End of results');
      render(currentPhotos, version, pageController.signal);
      $('select-page').disabled = !currentPhotos.length;
      $('next').disabled = nextOffset < 0;
    } catch (err) { if (version === generation && err.name !== 'AbortError') { $('status').textContent = 'Could not load photos. Apply filters to retry.'; error(err); } }
    finally { if (version === generation) { $('previous').disabled = page === 0; $('gallery').setAttribute('aria-busy', 'false'); } }
  }
  function applyFilters(event) {
    if (event) event.preventDefault();
    const from = dateBound($('from').value, $('zone').value, false), before = dateBound($('through').value, $('zone').value, true);
    if (from !== null && before !== null && from >= before) { $('error').textContent = 'The end date must not precede the start date.'; return; }
    appliedZone = $('zone').value; appliedKind = $('kind').value;
    applied = new URLSearchParams({ kind: appliedKind });
    if (from !== null) applied.set('captured_from', from);
    if (before !== null) applied.set('captured_before', before);
    $('zone-note').textContent = 'Capture dates use ' + ($('zone').value === 'utc' ? 'UTC' : Intl.DateTimeFormat().resolvedOptions().timeZone + ' (this device)') + '. The end date includes the entire day.';
    offsets = [0]; page = 0; loadPage();
  }
  async function openPreview(photo) {
    closePreview(); returnFocus = document.activeElement;
    previewController = new AbortController(); const signal = previewController.signal;
    $('preview').hidden = false; document.body.classList.add('modal-open'); $('close-preview').focus();
    $('preview-title').textContent = 'Photo #' + photo.id + ' · JPEG preview';
    $('preview-status').textContent = 'Loading preview and originals…'; $('originals').replaceChildren();
    const imageWork = (async () => {
      const blob = await (await response('/api/v1/preview?id=' + encodeURIComponent(photo.id), signal)).blob();
      if (signal.aborted) return;
      previewUrl = URL.createObjectURL(blob); $('preview-image').src = previewUrl; $('preview-image').hidden = false;
    })();
    const originalWork = (async () => {
      const files = await task(() => getDetails(photo.id, signal), signal);
      if (signal.aborted) return;
      files.forEach(file => {
        const row = document.createElement('p');
        row.append(choice(photo.id, file.kind), download('/api/v1/original?id=' + encodeURIComponent(photo.id) + '&kind=' + file.kind,
          'Download ' + (file.kind === 'raw' ? 'RAW' : 'JPEG') + ' original · ' + sizeText(file.size)), document.createTextNode(file.path.split('/').pop()));
        $('originals').append(row);
      });
    })();
    const results = await Promise.allSettled([imageWork, originalWork]);
    if (signal.aborted) return;
    $('preview-status').textContent = results.some(item => item.status === 'rejected') ? 'Some content is unavailable. Close and reopen to retry.' : 'Preview only; use the links below for original files.';
  }
  function closePreview() {
    if (previewController) previewController.abort();
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = null; $('preview-image').hidden = true; $('preview-image').removeAttribute('src');
    $('preview').hidden = true; document.body.classList.remove('modal-open');
    if (returnFocus && returnFocus.isConnected) returnFocus.focus(); returnFocus = null;
  }
  function download(url, text) {
    const link = document.createElement('a'); link.href = url; link.textContent = text; link.className = 'download';
    link.target = '_blank'; link.rel = 'noopener';
    return link;
  }
  $('filters').onsubmit = applyFilters;
  $('previous').onclick = () => { if (page > 0) { page--; loadPage(); } };
  $('next').onclick = () => { if (nextOffset >= 0) { offsets[++page] = nextOffset; loadPage(); } };
  $('clear').onclick = () => { selected.clear(); pending.clear(); updateSelection(); };
  $('select-page').onclick = () => {
    document.querySelectorAll('#gallery input[data-file]').forEach(input => {
      if (!input.checked && (appliedKind === 'all' || input.dataset.file.endsWith(':' + appliedKind))) {
        input.checked = true; input.dispatchEvent(new Event('change'));
      }
    });
  };
  $('prepare').onclick = () => {
    try {
      $('error').textContent = ''; $('bundles').replaceChildren();
      const parts = splitParts(Array.from(selected.values()));
      parts.forEach((files, index) => {
        const params = new URLSearchParams({ files: files.map(file => key(file.id, file.kind)).join(',') });
        const link = download('/api/v1/photos.zip?' + params, 'Download ZIP part ' + (index + 1) + ' of ' + parts.length + ' · ' + files.length + ' files · ' + sizeText(files.reduce((sum, file) => sum + file.size, 0)));
        link.onclick = () => { $('status').textContent = 'Download requested. Check your browser’s downloads; wait for it to finish before starting another part.'; };
        $('bundles').append(link);
      });
    } catch (err) { error(err); }
  };
  $('close-preview').onclick = closePreview;
  $('preview-image').onerror = () => { $('preview-image').hidden = true; $('preview-status').textContent = 'Preview unavailable. Original download links may still work.'; };
  $('preview').addEventListener('keydown', event => {
    if (event.key === 'Escape') closePreview();
    if (event.key === 'Tab') {
      const focusable = Array.from($('preview').querySelectorAll('button, a, input'));
      const first = focusable[0], last = focusable[focusable.length - 1];
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
    }
  });
  applyFilters();
}());

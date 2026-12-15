// Exercise the actual offline page and its inline worker without a browser or network.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { runInNewContext } = require('node:vm');
const { Worker } = require('node:worker_threads');
const { resolveObjectURL } = require('node:buffer');
const { once } = require('node:events');
const source = readFileSync(join(__dirname, '../../src/mapviewer/index.html'), 'utf8')
  .split('<script>').pop().split('</script>')[0];

function fixture(t, rows, saved, hash) {
  const nodes = {};
  function element() {
    return {
      value: '', children: [], firstChild: {}, lastChild: {},
      set innerHTML(value) { this.children = []; },
      appendChild(child) { this.children.push(child); },
      addEventListener(name, fn) { this[name] = fn; },
      focus() {}
    };
  }
  const document = { createElement: element, getElementById: id => nodes[id] ??= element() };
  let timer, loads = 0, workerSource, receiver, fail = false;
  let map;
  const page = {
    document, Blob, URL, location: { protocol: 'http:', href: 'http://localhost/map/', hash },
    localStorage: {
      getItem: key => saved?.get(key),
      setItem: (key, value) => saved?.set(key, value)
    },
    pmtiles: { Protocol: class {} },
    maplibregl: {
      Map: class {
        constructor(options) { map = this; this.options = options; }
        addControl() {}
        on(name, fn) { this[name] = fn; }
        getCenter() { return { wrap: () => ({ lng: 77, lat: 28 }) }; }
        getZoom() { return 12; }
      },
      NavigationControl: class {}, ScaleControl: class {}, addProtocol() {}
    },
    basemaps: { layers() {}, namedFlavor() {} },
    setTimeout(fn) { timer = fn; }, clearTimeout() { timer = null; },
    fetch: async path => {
      if (path === 'places.tsv') {
        loads++;
        return { ok: !fail, arrayBuffer: async () => new TextEncoder().encode(rows).buffer };
      }
      return { ok: true, json: async () => path === 'maps.json' ? [{ file: 'tiles.pmtiles', zoom: 5 }] : { font: 1 } };
    },
    Worker: class {
      constructor(url) { workerSource = resolveObjectURL(url).text(); receiver = this; }
      postMessage(data) { this.pending = data; }
    }
  };
  runInNewContext(source, page);
  return {
    nodes, get loads() { return loads; }, get map() { return map; },
    set fail(value) { fail = value; },
    input(value) { nodes.q.value = value; nodes.q.input(); if (timer) timer(); },
    async start() {
      const worker = new Worker(`
        const { parentPort } = require('node:worker_threads');
        global.self = { postMessage: value => parentPort.postMessage(value) };
        ${await workerSource}
        parentPort.on('message', data => self.onmessage({data}));
      `, { eval: true });
      t.after(() => worker.terminate());
      return async () => {
        const data = receiver.pending;
        worker.postMessage(data, data.buffer ? [data.buffer] : []);
        const [reply] = await once(worker, 'message');
        receiver.onmessage({data: reply});
        return reply;
      };
    }
  };
}
const tick = () => new Promise(resolve => setImmediate(resolve));
const row = name => name + '\t28.6\t77.2\tDelhi\tcity\t11';

test('remember the map view without overriding shared links or accepting invalid coordinates', async t => {
  const storage = new Map();
  const first = fixture(t, '', storage);
  await tick();
  first.map.moveend();
  const restored = fixture(t, '', storage), linked = fixture(t, '', storage, '#9/20/72');
  await tick();
  assert.equal(restored.map.options.zoom, 12);
  assert.deepEqual([...restored.map.options.center], [77, 28]);
  assert.equal(linked.map.options.zoom, 5);
  storage.set('ark.map:tiles.pmtiles', '[0,400,2]');
  const invalid = fixture(t, '', storage);
  await tick();
  assert.equal(invalid.map.options.zoom, 5);
});

test('lazy load, ranking, Unicode, stale replies and clear', async t => {
  const ui = fixture(t, ['New Delhi', 'Delhi Gate', 'Délhi', 'दिल्ली'].map(row).join('\n'));
  await tick();
  ui.nodes.q.focus();
  ui.input('d');
  assert.equal(ui.loads, 0);
  ui.input('delhi');
  await tick();
  const search = await ui.start();
  const result = await search();
  assert.deepEqual(result.matches.map(p => p.n), ['Délhi', 'Delhi Gate', 'New Delhi']);
  assert.equal(result.matches[0].lat, 28.6);
  assert.match(ui.nodes.status.textContent, /4 places loaded/);
  ui.input('दिल्ली');
  const pending = search();
  ui.nodes.clear.click();
  assert.equal((await pending).matches[0].n, 'दिल्ली');
  assert.equal(ui.nodes.results.children.length, 0);
  assert.equal(ui.nodes.status.textContent, '');
  assert.equal(ui.nodes.q.value, '');
  assert.equal(ui.loads, 1);
});

test('retry a missing index and cap results at 20', async t => {
  const ui = fixture(t, Array.from({length: 25}, (_, i) => row('Town ' + i)).join('\n') + '\n');
  await tick();
  ui.fail = true;
  ui.input('to');
  await tick();
  assert.match(ui.nodes.status.textContent, /unavailable/);
  ui.fail = false;
  ui.input('town');
  await tick();
  const search = await ui.start();
  assert.equal((await search()).matches.length, 20);
  assert.equal(ui.loads, 2);
});

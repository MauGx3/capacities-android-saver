const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const { JSDOM } = require('jsdom');

const assets = path.join(__dirname, '../../app/src/main/assets');
const read = (name) => fs.readFileSync(path.join(assets, name), 'utf8');

function extract(html, url) {
  // 'outside-only' runs what we eval, but no script found in any document.
  const { window } = new JSDOM(read('reader.html'), { runScripts: 'outside-only' });
  window.eval(read('defuddle.full.js'));
  window.eval(read('extract.js'));
  const result = window.shareExtract(html, url);
  assert.ok(result, 'extraction failed');
  return { page: JSON.parse(result), window };
}

const sample = `<!doctype html><html><head>
  <title>Growing tomatoes</title>
  <meta name="author" content="Ana Souza">
  <meta name="description" content="A short guide.">
  <script>window.pageScriptRan = true;</script>
</head><body>
  <nav><a href="/home">Home</a></nav>
  <article>
    <h1>Growing tomatoes</h1>
    <p>Tomatoes need <strong>six hours of sun</strong> every day and regular water at the root,
       never on the leaves. Read the <a href="/soil">soil guide</a> before you plant them.</p>
    <h2>Watering</h2>
    <ul><li>Water in the morning.</li><li>Keep the soil moist but not wet.</li></ul>
    <p>Pick the fruit when it is evenly coloured and gives a little under your finger.</p>
    <img src="x" onerror="window.handlerRan = true">
  </article>
  <footer>Copyright</footer>
</body></html>`;

test('turns a page into Markdown with its metadata', () => {
  const { page, window } = extract(sample, 'https://example.com/garden/tomatoes');
  assert.strictEqual(page.title, 'Growing tomatoes');
  assert.strictEqual(page.author, 'Ana Souza');
  assert.strictEqual(page.description, 'A short guide.');
  assert.match(page.content, /\*\*six hours of sun\*\*/);
  assert.match(page.content, /^## Watering$/m);
  assert.match(page.content, /^- Water in the morning\.$/m);
  assert.match(page.content, /\[soil guide\]\(https:\/\/example\.com\/soil\)/);
  assert.doesNotMatch(page.content, /pageScriptRan|Copyright/);
  assert.strictEqual(window.pageScriptRan, undefined);
  assert.strictEqual(window.handlerRan, undefined);
});

test('the vendored file is the published bundle of the pinned version', () => {
  const published = path.join(path.dirname(require.resolve('defuddle/full')), 'index.full.js');
  assert.strictEqual(read('defuddle.full.js'), fs.readFileSync(published, 'utf8'));
});

// Runs after defuddle.full.js. Page HTML is parsed with DOMParser, which builds an inert
// document: its scripts and event handlers do not run and nothing in it is loaded.
function shareExtract(html, url) {
  try {
    var doc = new DOMParser().parseFromString(html, 'text/html');

    // Resolve relative links against the page address, not against this blank reader.
    var base = doc.querySelector('base[href]');
    var baseUrl = url;
    if (base) {
      try { baseUrl = new URL(base.getAttribute('href'), url).href; } catch (e) {}
      base.remove();
    }
    base = doc.createElement('base');
    base.setAttribute('href', baseUrl);
    doc.head.prepend(base);

    var result = new Defuddle(doc, { url: url, markdown: true, useAsync: false }).parse();
    return JSON.stringify({
      title: result.title || '',
      author: result.author || '',
      published: result.published || '',
      description: result.description || '',
      content: result.content || ''
    });
  } catch (e) {
    return null;
  }
}

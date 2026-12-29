// What index.html loads: starts share mode on the page's own address.

import { reset } from './media.js';
import { start } from './share.js';

const here = globalThis.location;
start(document.getElementById('app'), {
  hash: here.hash.slice(1), pathname: here.pathname, search: here.search, hostname: here.hostname, origin: here.origin, locale: undefined,
  replace: (url) => history.replaceState(null, '', url),
  reload: () => here.reload(),
  onNewLink: (fn) => addEventListener('hashchange', fn),
});
// Leaving the page forgets every file the worker could still ask for.
addEventListener('pagehide', reset);

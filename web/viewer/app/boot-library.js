// What library.html loads: starts library mode on the page's own address.

import { configFor, start } from './library.js';
import { reset } from './media.js';

const here = { hostname: globalThis.location.hostname, origin: globalThis.location.origin };
start(document.getElementById('app'), here, await configFor(here));
// Leaving the page forgets every file the worker could still ask for.
addEventListener('pagehide', reset);

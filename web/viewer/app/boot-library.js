// What library.html loads: starts library mode on the page's own address.

import { configFor, start } from './library.js';

const here = { hostname: globalThis.location.hostname, origin: globalThis.location.origin };
start(document.getElementById('app'), here, await configFor(here));

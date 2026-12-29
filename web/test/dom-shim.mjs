// Just enough of a page for the screens' own code to run under node: elements, text, classes, attributes, listeners, a few lookups, and an
// IntersectionObserver whose targets are all "on screen" (the test can say otherwise). Storage, cookies and IndexedDB throw if anything touches them.

class Node_ {
  constructor() {
    this.children = [];
    this.parent = null;
    this.listeners = new Map();
  }
  get textContent() {
    return this.children.map((c) => c.textContent).join('');
  }
  set textContent(value) {
    this.children = [];
    if (value !== '') this.append(String(value));
  }
  append(...nodes) {
    for (const n of nodes) {
      const node = typeof n === 'string' ? new Text(n) : n;
      node.remove();
      node.parent = this;
      this.children.push(node);
    }
  }
  replaceChildren(...nodes) {
    for (const c of this.children) c.parent = null;
    this.children = [];
    this.append(...nodes);
  }
  remove() {
    if (this.parent) this.parent.children.splice(this.parent.children.indexOf(this), 1);
    this.parent = null;
  }
  addEventListener(type, fn) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), fn]);
  }
  removeEventListener(type, fn) {
    this.listeners.set(type, (this.listeners.get(type) ?? []).filter((f) => f !== fn));
  }
  dispatch(type, event = {}) {
    const e = { type, target: this, preventDefault() { this.prevented = true; }, ...event };
    for (const fn of this.listeners.get(type) ?? []) fn(e);
    return e;
  }
}

class Text extends Node_ {
  constructor(text) {
    super();
    this.data = text;
  }
  get textContent() {
    return this.data;
  }
}

export class Element extends Node_ {
  static canDecode = () => true;

  constructor(tag) {
    super();
    this.tagName = tag.toUpperCase();
    this.attrs = new Map();
    this.style = { setProperty(name, value) { this[name] = value; } };
    this.className = '';
    if (this.tagName === 'INPUT') this.value = '';
    this.disabled = false;
    this.inert = false;
    const el = this;
    this.classList = {
      add: (c) => (el.className = [...new Set([...el.className.split(' ').filter(Boolean), c])].join(' ')),
      remove: (c) => (el.className = el.className.split(' ').filter((x) => x && x !== c).join(' ')),
      contains: (c) => el.className.split(' ').includes(c),
    };
    this.dataset = new Proxy({}, { get: (_, p) => el.attrs.get(`data-${String(p).replace(/[A-Z]/g, (c) => `-${c.toLowerCase()}`)}`), set: (_, p, v) => (el.setAttribute(`data-${String(p).replace(/[A-Z]/g, (c) => `-${c.toLowerCase()}`)}`, v), true) });
  }
  setAttribute(k, v) {
    this.attrs.set(k, String(v));
    if (k === 'class') this.className = String(v);
    if (k === 'src') this.src = String(v);
  }
  getAttribute(k) {
    return this.attrs.get(k) ?? null;
  }
  removeAttribute(k) {
    this.attrs.delete(k);
  }
  focus() {
    document.activeElement = this;
  }
  click() {
    if (this.tagName === 'A') document.downloads.push({ download: this.download, href: this.href });
    this.dispatch('click');
  }
  /** Whether a picture can be drawn: a test can say that one cannot (`Element.canDecode = (el) => ...`), as a HEIC outside Safari. */
  decode() {
    return Element.canDecode(this) ? Promise.resolve() : Promise.reject(new Error('cannot decode'));
  }
  find(test, out = []) {
    for (const c of this.children) if (c instanceof Element) (test(c) && out.push(c), c.find(test, out));
    return out;
  }
  querySelector(sel) {
    const c = sel.slice(1);
    return this.find((e) => e.classList.contains(c))[0] ?? null;
  }
  getBoundingClientRect() {
    return { top: 0 };
  }
  get clientWidth() {
    return 390;
  }
}

/** The elements under `root` that have class `c`, or a `data-testid` of `c`. */
export const all = (root, c) => root.find((e) => e.classList.contains(c) || e.attrs.get('data-testid') === c);

export function installDom() {
  const trap = (name) => new Proxy({}, { get() { throw new Error(`the page touched ${name}`); }, set() { throw new Error(`the page touched ${name}`); } });
  const doc = new Node_();
  Object.assign(doc, {
    body: new Element('body'),
    documentElement: new Element('html'),
    activeElement: null,
    downloads: [],
    createElement: (tag) => new Element(tag),
    createTextNode: (text) => new Text(text),
    getElementById: () => null,
  });
  Object.defineProperty(doc, 'cookie', { get() { throw new Error('the page touched cookies'); }, set() { throw new Error('the page touched cookies'); } });
  globalThis.document = doc;
  for (const name of ['localStorage', 'sessionStorage', 'indexedDB']) Object.defineProperty(globalThis, name, { value: trap(name), configurable: true });
  const observers = [];
  globalThis.IntersectionObserver = class {
    constructor(callback) {
      this.callback = callback;
      this.targets = [];
      observers.push(this);
    }
    observe(el) {
      this.targets.push(el);
      queueMicrotask(() => this.callback([{ target: el, isIntersecting: !this.hidden }]));
    }
    disconnect() {
      this.targets = [];
    }
    fire(entries) {
      this.callback(entries);
    }
  };
  return { observers, doc };
}

// The page's crypto runs on other threads, which a busy machine delays: it is counted, and `settle` waits for it.
let working = 0;
const subtle = globalThis.crypto.subtle;
for (const name of ['digest', 'sign', 'verify', 'importKey', 'deriveBits', 'deriveKey', 'encrypt', 'decrypt']) {
  const real = subtle[name].bind(subtle);
  subtle[name] = (...args) => {
    working++;
    return real(...args).finally(() => working--);
  };
}

/** Lets the page's promises run: `n` turns of the event loop and at least `n` ms, and as long as its crypto is still working. */
export const settle = async (n = 30) => {
  const until = performance.now() + n;
  const limit = performance.now() + 20_000;
  for (let i = 0; i < n || performance.now() < until || (working > 0 && performance.now() < limit); i++) await new Promise((resolve) => setImmediate(resolve));
};

/** Waits until `test()` is true (a sign-in does real crypto, which a busy machine delays), at most `ms`. */
export const until = async (test, ms = 8000) => {
  const end = performance.now() + ms;
  while (!test()) {
    if (performance.now() > end) throw new Error('timed out waiting for the page');
    await settle(5);
  }
  await settle(5);
};

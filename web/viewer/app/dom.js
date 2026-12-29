// Building the page without innerHTML: elements are made, given text as text (never as markup) and attached.

/**
 * An element: `h('button', { class: 'x', type: 'button', 'data-testid': 'a', onclick: fn, hidden: true }, 'text', child, [more])`. A value of
 * `false`, `null` or `undefined` leaves an attribute off, `true` makes it empty (a flag), `on...` adds a listener, and a child that is a string is text.
 */
export function h(tag, attrs = {}, ...children) {
  const el = document.createElement(tag);
  for (const [name, value] of Object.entries(attrs)) {
    if (value === false || value === null || value === undefined) continue;
    if (name.startsWith('on')) el.addEventListener(name.slice(2), value);
    else if (name === 'class') el.className = value;
    else el.setAttribute(name, value === true ? '' : String(value));
  }
  append(el, children);
  return el;
}

/** Appends children (strings as text, arrays flattened, nothing for null, false and undefined). */
export function append(el, children) {
  for (const child of children.flat(Infinity)) {
    if (child === null || child === undefined || child === false) continue;
    el.append(typeof child === 'string' ? document.createTextNode(child) : child);
  }
}

/** Replaces everything in `el` with `children`. */
export function fill(el, ...children) {
  el.replaceChildren();
  append(el, children);
}

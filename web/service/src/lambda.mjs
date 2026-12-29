/** A Lambda Function URL event (payload format 2.0) as `{ method, path, headers, body }`. */
export function fromEvent(event) {
  const raw = typeof event?.body === 'string' ? event.body : '';
  return {
    method: event?.requestContext?.http?.method,
    path: event?.rawPath,
    headers: Object.fromEntries(Object.entries(event?.headers ?? {}).map(([k, v]) => [k.toLowerCase(), String(v)])),
    body: event?.isBase64Encoded ? Buffer.from(raw, 'base64').toString('utf8') : raw,
  };
}

/** `{ status, headers, body }` as the Function URL response. */
export const toResult = (res) => ({ statusCode: res.status, headers: res.headers, body: res.body });

/** Glue: event in, response out. `handle` never throws. */
export const createLambda = (handle) => async (event) => toResult(await handle(fromEvent(event)));

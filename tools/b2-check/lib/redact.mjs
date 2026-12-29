// Every line the check prints or writes passes through here. Secrets are never meant to reach a line at all; this is the
// second wall, for the line nobody expected (an error's text, an echo from the server).

const MASK = '***';

/**
 * A function that makes one line safe: each `secrets` value (raw and URL-encoded) and each run of 12 characters of a
 * `keyIds` value (a B2 key id holds the account id) become `***`; so do the values of X-Amz-Signature, X-Amz-Credential,
 * Signature=, Credential= and any authorization header, any address with a query, and any 64-hex run. Control characters
 * become a space, so a line stays one line.
 */
export function redactor({ secrets = [], keyIds = [] } = {}) {
  const words = new Set();
  for (const s of [...secrets, ...keyIds].filter((x) => typeof x === 'string' && x.length >= 4)) {
    words.add(s);
    words.add(encodeURIComponent(s));
  }
  for (const id of keyIds.filter(Boolean)) for (let i = 0; i + 12 <= id.length; i++) words.add(id.slice(i, i + 12));
  const list = [...words].sort((a, b) => b.length - a.length);
  return (line) => {
    let s = String(line).replace(/[\x00-\x1f\x7f]+/g, ' ');
    s = s.replace(/\bhttps?:\/\/[^\s"'<>]*\?[^\s"'<>]*/gi, '<an address with a query, not shown>');
    s = s.replace(/(X-Amz-(?:Signature|Credential|Security-Token))=[^&\s"'<>]*/gi, `$1=${MASK}`);
    s = s.replace(/\b(Signature|Credential)=[^,\s"'<>]*/gi, `$1=${MASK}`);
    s = s.replace(/(authorization)(\s*[:=]\s*)\S.*$/gi, `$1$2${MASK}`);
    for (const w of list) s = s.split(w).join(MASK);
    return s.replace(/\b[0-9a-f]{64}\b/gi, MASK);
  };
}

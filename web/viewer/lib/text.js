// Text from the bucket (docs/CLOUD_BACKUP.md section 5): strict UTF-8, and lines that end at `\n` only.

// fatal: bytes that are not UTF-8 throw instead of turning into U+FFFD. ignoreBOM: a byte order mark stays in the text, so the
// strict JSON reader sees it and refuses it (by default TextDecoder drops it silently).
const strict = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

/** The text of `bytes` when it is valid UTF-8 (no overlong form, no surrogate, nothing cut short), or null. */
export function strictUtf8(bytes) {
  try {
    return strict.decode(bytes);
  } catch {
    return null;
  }
}

/**
 * The lines of `text` that hold something: split on `\n` and nothing else (a bare `\r`, U+0085 and U+2028 are inside a line),
 * and a line is blank only when it holds nothing but ASCII space, tab and `\r`.
 */
export function contentLines(text) {
  return text.split('\n').filter((line) => /[^ \t\r]/.test(line));
}

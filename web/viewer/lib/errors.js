/**
 * The one error the reader throws. `why` is a short word the screens turn into their own words; the message is plain and
 * never holds a key, a code, a file name, a folder or an address.
 *
 * why: code, folder, endpoint, closed, missing, no-bucket, refused, unreachable, bad-answer, too-large, damaged,
 * newer-format, wrong-code, not-ours, no-key-object, unusable; and for share links: link (cannot be read), no-link (no fragment, as after a reload), config (the viewer is
 * not set up), pin (an address that is not this viewer's bucket), gone (ended, cancelled or never there), newer-link.
 */
export class ViewerError extends Error {
  /** `detail` carries a fact for the screens (a refusal code, a typing problem, which field of an endpoint), never a secret. */
  constructor(why, message, detail) {
    super(message);
    this.name = 'ViewerError';
    this.why = why;
    if (detail !== undefined) this.detail = detail;
  }
}

/** A refusal of the format: a header, a tag, a length or a block that is not one of ours. */
export const damaged = (message) => new ViewerError('damaged', message);

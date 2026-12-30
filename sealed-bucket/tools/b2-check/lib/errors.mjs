// The three ways the check stops on its own terms. Their messages are plain words and never hold a secret or an address.

/** The input is not safe to use (a file's mode, a host, an argument): nothing was sent. */
export class Refusal extends Error {}

/** The script itself was about to break one of its rules (a key outside the prefix, the upload budget, another host). */
export class GuardError extends Error {}

/** Ctrl-C was pressed: the checks stop and the cleanup runs. */
export class Stopped extends Error {}

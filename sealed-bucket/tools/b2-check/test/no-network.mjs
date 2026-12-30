// Imported first by every test file: any socket, name lookup or fetch is counted and refused, so a request that slips past the
// fake (its host passes the B2 rule) can never reach Backblaze.

import dns from 'node:dns';
import net from 'node:net';

/** How many times something tried to reach the network since the file started. */
export const attempts = { count: 0 };

const refuse = (what) => {
  attempts.count++;
  throw new Error(`a test tried the network (${what})`);
};

net.Socket.prototype.connect = function connect() {
  refuse('socket');
};
dns.lookup = () => refuse('dns');
dns.promises.lookup = async () => refuse('dns');
globalThis.fetch = async () => refuse('fetch');

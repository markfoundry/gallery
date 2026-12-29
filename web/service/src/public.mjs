import { createPublicEntry } from './entry.mjs';

export const handler = createPublicEntry({ env: process.env, now: Date.now, log: console.log });

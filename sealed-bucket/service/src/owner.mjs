import { createOwnerEntry } from './entry.mjs';

export const handler = createOwnerEntry({ env: process.env, now: Date.now, log: console.log });

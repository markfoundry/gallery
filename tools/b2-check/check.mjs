#!/usr/bin/env node
// Checks one real Backblaze B2 bucket, through its S3 API, for the behaviours the app and the web viewer depend on and no
// document confirms. See README.md next to this file. Zero dependencies: node 24 and node:crypto.

import { main } from './lib/main.mjs';

process.exitCode = await main({ argv: process.argv.slice(2) });

// Cloud PUBLIC keys, imported at build time from shared/cloud-keys.json — the only keys baked into the build.
import baked from '../../shared/cloud-keys.json';

export interface CloudKeys { sign: string; enc: string }

function pick(): CloudKeys {
  // Test-only override: active ONLY in a `vite build --mode testkeys` build (MODE is replaced statically,
  // so production builds drop this branch entirely). Never used in CI.
  if (import.meta.env.MODE === 'testkeys' && import.meta.env.VITE_TEST_CLOUD_KEYS) {
    const t = JSON.parse(import.meta.env.VITE_TEST_CLOUD_KEYS as string);
    if (typeof t.sign === 'string' && typeof t.enc === 'string') return { sign: t.sign, enc: t.enc };
  }
  return { sign: baked.sign, enc: baked.enc };
}

export const CLOUD: CloudKeys = pick();

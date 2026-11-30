'use strict';

/*
 * Shared page-compat script trust-rule behavior tests.
 *
 * The script accepts two configuration forms from the installing adapter:
 *   - trustedOrigin: exact origin string (system WebView adapter, runtime);
 *   - trustedOriginRange: {scheme, host, minPort, maxPort} (gecko build-time
 *     generated config naming the whole host probe span).
 *
 * Gate discrimination: installUrlHostCompat reads window.URL as its first
 * step, so a URL read proves the trust gate let the document through; a
 * rejected document returns before any installer runs. The bare window mock
 * may make later installers throw, which is irrelevant to the rule under
 * test (the script intentionally leaves the document retryable).
 */

const assert = require('node:assert/strict');
const path = require('node:path');
const test = require('node:test');

const scriptPath = path.join(
  __dirname,
  '../../../../api/src/main/assets/dsh-renderer/dsh-page-compat.js',
);
const CONFIG_KEY = Symbol.for('com.dshbox.renderer.dsh-page-compat-config.v1');
const INSTALL_KEY = Symbol.for('com.dshbox.renderer.dsh-page-compat.v1');

const rangeConfig = Object.freeze({
  trustedOriginRange: Object.freeze({
    scheme: 'http',
    host: '127.0.0.1',
    minPort: 3080,
    maxPort: 3099,
  }),
});
const exactConfig = Object.freeze({ trustedOrigin: 'http://127.0.0.1:3081' });

function runCase(config, pageOrigin) {
  delete require.cache[require.resolve(scriptPath)];
  delete globalThis[CONFIG_KEY];
  delete globalThis[INSTALL_KEY];
  globalThis[CONFIG_KEY] = config;
  let urlRead = false;
  const win = {
    get URL() {
      urlRead = true;
      return globalThis.URL;
    },
    location: { origin: pageOrigin },
    addEventListener() {},
    open() {},
    navigator: { userAgent: 'node' },
  };
  win.top = win;
  globalThis.window = win;
  try {
    require(scriptPath);
  } catch (_) {}
  delete globalThis.window;
  return urlRead;
}

test('range form admits the whole span and rejects everything else', () => {
  assert.equal(runCase(rangeConfig, 'http://127.0.0.1:3080'), true);
  assert.equal(runCase(rangeConfig, 'http://127.0.0.1:3081'), true);
  assert.equal(runCase(rangeConfig, 'http://127.0.0.1:3099'), true);
  assert.equal(runCase(rangeConfig, 'http://127.0.0.1:3079'), false);
  assert.equal(runCase(rangeConfig, 'http://127.0.0.1:3100'), false);
  assert.equal(runCase(rangeConfig, 'http://127.0.0.1'), false);
  assert.equal(runCase(rangeConfig, 'http://localhost:3080'), false);
  assert.equal(runCase(rangeConfig, 'https://127.0.0.1:3080'), false);
  assert.equal(runCase(rangeConfig, 'about:blank'), false);
});

test('exact form keeps the legacy single-origin semantics', () => {
  assert.equal(runCase(exactConfig, 'http://127.0.0.1:3081'), true);
  assert.equal(runCase(exactConfig, 'http://127.0.0.1:3082'), false);
  assert.equal(runCase(exactConfig, 'http://127.0.0.1:3080'), false);
});

test('malformed or missing configuration never installs', () => {
  assert.equal(runCase(Object.freeze({}), 'http://127.0.0.1:3080'), false);
  assert.equal(
    runCase(
      Object.freeze({
        trustedOriginRange: Object.freeze({
          scheme: 'http',
          host: '127.0.0.1',
          minPort: 3080,
        }),
      }),
      'http://127.0.0.1:3080',
    ),
    false,
  );
  assert.equal(
    runCase(
      Object.freeze({
        trustedOriginRange: Object.freeze({
          scheme: 'http',
          host: '127.0.0.1',
          minPort: 3090,
          maxPort: 3080,
        }),
      }),
      'http://127.0.0.1:3085',
    ),
    false,
  );
  assert.equal(
    runCase(Object.freeze({ trustedOrigin: '' }), 'http://127.0.0.1:3080'),
    false,
  );
});

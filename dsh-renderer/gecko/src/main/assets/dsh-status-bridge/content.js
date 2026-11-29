(function (root) {
  'use strict';

  /*
   * Trust rule: the DSH webserver may be moved inside the probe span
   * 3080..3099 by the host-side port adaptation, so the content bridge
   * trusts the whole span instead of a single port. The span mirrors the
   * shared host constant (DSH_PROBE_PORT_COUNT) and the enumerated match
   * patterns in manifest.json; the native side re-verifies the exact origin
   * from the actual page, so this check only decides "forward or ignore".
   */
  const TRUSTED_HOST = '127.0.0.1';
  const TRUSTED_PORT_MIN = 3080;
  const TRUSTED_PORT_MAX = 3099;
  const NATIVE_APPLICATION = 'dshbox-status';

  function trustedOrigin(origin) {
    try {
      const parsed = new URL(origin);
      if (parsed.protocol !== 'http:') return false;
      if (parsed.hostname !== TRUSTED_HOST) return false;
      const port = Number(parsed.port || '80');
      return port >= TRUSTED_PORT_MIN && port <= TRUSTED_PORT_MAX;
    } catch {
      return false;
    }
  }

  function startContentBridge(browserApi, page) {
    const windowObject = page && page.window;
    const locationObject = page && page.location;
    if (!windowObject || !locationObject ||
        windowObject.top !== windowObject ||
        !trustedOrigin(locationObject.origin)) {
      return Promise.resolve(false);
    }
    return browserApi.runtime.sendMessage({ kind: 'document' }).then((status) => {
      if (!status || status.kind !== 'document-status') return false;
      return browserApi.runtime.sendNativeMessage(NATIVE_APPLICATION, status)
        .then(() => true);
    }).catch(() => false);
  }

  const api = {
    TRUSTED_HOST,
    TRUSTED_PORT_MIN,
    TRUSTED_PORT_MAX,
    trustedOrigin,
    startContentBridge,
  };
  if (typeof module === 'object' && module.exports) {
    module.exports = api;
  } else if (root && root.browser) {
    startContentBridge(root.browser, root);
  }
}(typeof globalThis === 'object' ? globalThis : this));

/**
 * Copyright 2018 Google Inc. All Rights Reserved.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// If the loader is already loaded, just stop.
if (!self.define) {
  let registry = {};

  // Used for `eval` and `importScripts` where we can't get script URL by other means.
  // In both cases, it's safe to use a global var because those functions are synchronous.
  let nextDefineUri;

  const singleRequire = (uri, parentUri) => {
    uri = new URL(uri + ".js", parentUri).href;
    return registry[uri] || (
      
        new Promise(resolve => {
          if ("document" in self) {
            const script = document.createElement("script");
            script.src = uri;
            script.onload = resolve;
            document.head.appendChild(script);
          } else {
            nextDefineUri = uri;
            importScripts(uri);
            resolve();
          }
        })
      
      .then(() => {
        let promise = registry[uri];
        if (!promise) {
          throw new Error(`Module ${uri} didn’t register its module`);
        }
        return promise;
      })
    );
  };

  self.define = (depsNames, factory) => {
    const uri = nextDefineUri || ("document" in self ? document.currentScript.src : "") || location.href;
    if (registry[uri]) {
      // Module is already loading or loaded.
      return;
    }
    let exports = {};
    const require = depUri => singleRequire(depUri, uri);
    const specialDeps = {
      module: { uri },
      exports,
      require
    };
    registry[uri] = Promise.all(depsNames.map(
      depName => specialDeps[depName] || require(depName)
    )).then(deps => {
      factory(...deps);
      return exports;
    });
  };
}
define(['./workbox-b1bafff1'], (function (workbox) { 'use strict';

  self.addEventListener('message', event => {
    if (event.data && event.data.type === 'SKIP_WAITING') {
      self.skipWaiting();
    }
  });
  workbox.clientsClaim();
  /**
   * The precacheAndRoute() method efficiently caches and responds to
   * requests for URLs in the manifest.
   * See https://goo.gl/S9QRab
   */
  workbox.precacheAndRoute([{
    "url": "pwa-maskable-512x512.png",
    "revision": "2bf5c80398bb6228ab762ca95f825c24"
  }, {
    "url": "pwa-512x512.png",
    "revision": "a781f0bc40685ae71dc8b5528cc10b95"
  }, {
    "url": "pwa-192x192.png",
    "revision": "79c45a4460b3e56cd57098d2ab11bb5a"
  }, {
    "url": "manifest.webmanifest",
    "revision": "9e5a43fce4c1ba6831535593c397bcdf"
  }, {
    "url": "index.html",
    "revision": "d73b7ffc25314179c095f45544b3ceb6"
  }, {
    "url": "icon.svg",
    "revision": "7294040e29d2a6183455620d521e9966"
  }, {
    "url": "apple-touch-icon.png",
    "revision": "2524991a78b3f9f7a350d21f4a534c70"
  }, {
    "url": "Nyxen_EPUB_Reader.html",
    "revision": "59c751709d7b048ee013af5c256f89f1"
  }, {
    "url": "modules/storage.js",
    "revision": "9db5b327d2a1948dac0c1f41f4fbe776"
  }, {
    "url": "modules/sanitizer.js",
    "revision": "d4c0d28b1888227737d2805e93cfe672"
  }, {
    "url": "modules/epub-zip.js",
    "revision": "732195bbae850675bce60795975a0fdf"
  }, {
    "url": "modules/epub-parser.js",
    "revision": "6cda0584121e338ef1afa20b5e8003bf"
  }, {
    "url": "covers/default-4.png",
    "revision": "260ffa15b5d373d9db8da90c65ab8b10"
  }, {
    "url": "covers/default-3.png",
    "revision": "2dde0a398dcb73140c7a57372096b201"
  }, {
    "url": "covers/default-2.png",
    "revision": "248d711243b061eb89daa84d2a5104e9"
  }, {
    "url": "covers/default-1.png",
    "revision": "27569eba630fa16dc0cec60905e351b6"
  }, {
    "url": "assets/index-KWlw-ZHE.css",
    "revision": null
  }, {
    "url": "assets/index-CTJGa2Vp.js",
    "revision": null
  }, {
    "url": "pwa-192x192.png",
    "revision": "79c45a4460b3e56cd57098d2ab11bb5a"
  }, {
    "url": "pwa-512x512.png",
    "revision": "a781f0bc40685ae71dc8b5528cc10b95"
  }, {
    "url": "pwa-maskable-512x512.png",
    "revision": "2bf5c80398bb6228ab762ca95f825c24"
  }, {
    "url": "manifest.webmanifest",
    "revision": "9e5a43fce4c1ba6831535593c397bcdf"
  }], {
    "ignoreURLParametersMatching": [/^utm_/, /^fbclid$/, /^v$/]
  });
  workbox.cleanupOutdatedCaches();
  workbox.registerRoute(new workbox.NavigationRoute(workbox.createHandlerBoundToURL("/index.html"), {
    denylist: [/^\/Nyxen_EPUB_Reader\.html/, /^\/__download\//]
  }));
  workbox.registerRoute(/^https:\/\/fonts\.googleapis\.com\/.*/i, new workbox.CacheFirst({
    "cacheName": "google-fonts-cache",
    plugins: [new workbox.ExpirationPlugin({
      maxEntries: 10,
      maxAgeSeconds: 31536000
    }), new workbox.CacheableResponsePlugin({
      statuses: [0, 200]
    })]
  }), 'GET');
  workbox.registerRoute(/^https:\/\/fonts\.gstatic\.com\/.*/i, new workbox.CacheFirst({
    "cacheName": "gstatic-fonts-cache",
    plugins: [new workbox.ExpirationPlugin({
      maxEntries: 20,
      maxAgeSeconds: 31536000
    }), new workbox.CacheableResponsePlugin({
      statuses: [0, 200]
    })]
  }), 'GET');
  workbox.registerRoute(/^https:\/\/api\.dictionaryapi\.dev\/.*/i, new workbox.StaleWhileRevalidate({
    "cacheName": "dictionary-api-cache",
    plugins: [new workbox.ExpirationPlugin({
      maxEntries: 150,
      maxAgeSeconds: 2592000
    }), new workbox.CacheableResponsePlugin({
      statuses: [0, 200]
    })]
  }), 'GET');

}));

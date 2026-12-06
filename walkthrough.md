# Security Summary

**Reviewed Files**: 9
**Issues Resolved**: 8

### Issues Resolved
| Area | File | Line | What Was Happening | Impact | Status | How It Was Fixed |
|---|---|---|---|---|---|---|
| Unchecked WebView Navigation & Intents | `app/src/main/java/com/example/MainActivity.kt` | 411 | `shouldOverrideUrlLoading` allowed top-level `data:`/`blob:`/`about:` navigations inside the WebView and fired `ACTION_VIEW` intents for arbitrary schemes without checking main-frame user gestures or `CATEGORY_BROWSABLE`. | High | Fixed | Restricted in-WebView navigation strictly to `https://appassets.androidplatform.net` and `about:blank`, blocked non-HTTP schemes, and required main-frame user gestures with `Intent.CATEGORY_BROWSABLE` for external HTTP/HTTPS links. |
| Permissive Local Asset CORS & Missing Security Headers | `app/src/main/java/com/example/MainActivity.kt` | 507 | Local bundled assets were served with `Access-Control-Allow-Origin: *` and lacked `X-Content-Type-Options` / `Referrer-Policy` headers, while several `WebSettings` flags remained at defaults. | Medium | Fixed | Scoped `Access-Control-Allow-Origin` strictly to `https://appassets.androidplatform.net`, added `X-Content-Type-Options: nosniff` and `Referrer-Policy: no-referrer`, disabled geolocation/form-saving/file-URL cross-access, enabled Safe Browsing, and bounded export bridge payloads (`150 MB` limit). |
| Device-to-Device Backup & Cleartext Exposure | `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/data_extraction_rules.xml`, `app/src/main/res/xml/backup_rules.xml` | 16 | `usesCleartextTraffic="false"` was not explicitly declared in the manifest, and Android 12+ `<device-transfer>` / backup XML rules were left as template comments, leaving reading data unprotected on device transfers. | Medium | Fixed | Added `android:usesCleartextTraffic="false"` and explicitly excluded `root`, `file`, `database`, `sharedpref`, and `external` storage domains in both cloud backup and device-transfer extraction rules. |
| Missing Content Security Policy | `app/src/main/assets/index.html`, `app/src/main/assets/Nyxen_EPUB_Reader.html` | 9, 8 | Neither HTML document enforced a Content-Security-Policy header to restrict script execution, embedded objects, or outbound connections. | High | Fixed | Added a strict `<meta http-equiv="Content-Security-Policy">` blocking external scripts, `eval()`, `object`/`embed`, base rewriting, and form submissions, permitting only Nyxen's local origin, Google Fonts, and the dictionary APIs. |
| Unwired External Link Security Modal | `app/src/main/assets/Nyxen_EPUB_Reader.html` | 15075 | Links inside EPUB chapters hit a blank handler without opening `#externalLinkModal`, and non-HTTP schemes lacked explicit feedback/blocking inside the reader click handler. | Medium | Fixed | Wired `#externalLinkModal` so external HTTP/HTTPS links in EPUBs always show the full URL preview before copying or opening, and explicitly blocked dangerous schemes (`javascript:`, `data:`, `file:`, `intent:`). |
| SVG Entity Obfuscation & DOM Clobbering | `app/src/main/assets/modules/sanitizer.js` | 138, 348 | `isSafeSvgMarkupSnippet` did not decode HTML character entities or block `<style>` / CSS `url(...)`, and EPUB `id`/`name` attributes could collide with Nyxen UI elements. | High | Fixed | Added HTML numeric/named entity decoding plus `<style>` and `url(...)` blocking in SVG payloads, and stripped `id`/`name` attributes that collide with Nyxen UI controls or reserved globals while preserving legitimate chapter footnote anchors. |
| Untrusted Backup JSON & Settings Parsing | `app/src/main/assets/Nyxen_EPUB_Reader.html` | 6613, 7579, 19169 | JSON backup imports and IndexedDB startup reads used `Object.assign` without filtering `__proto__`/type bounds, accepted arbitrary `ast.assetKey` values across books, and omitted highlight color/style sanitization on `booksMeta`. | High | Fixed | Added typed schema sanitizers (`sanitizeReaderConfigPatch`, `sanitizeAppConfigPatch`, `sanitizeReaderThemeObject`, `sanitizeHighlightRecord`), blocked prototype keys, enforced `fb.id::` asset key ownership, and capped import/font sizes. |
| Font Family CSS Interpolation & External Dictionary URLs | `app/src/main/assets/Nyxen_EPUB_Reader.html`, `app/src/main/assets/modules/sanitizer.js` | 126, 16185, 19058 | Uploaded custom font names and dictionary `audioUrl`/`sourceUrl` fields were interpolated into CSS or assigned to links without strict sanitization. | Medium | Fixed | Added `sanitizeFontName` across custom font uploads, backups, and startup loading, and enforced HTTPS-only validation (`isSafeHttpsUrl`) on dictionary audio and source links. |

### Safeguards Verified
| Area | File | How It's Protected |
|---|---|---|
| Cross-Frame Messaging | `app/src/main/assets/Nyxen_EPUB_Reader.html` | Message listeners verify both `event.origin === window.location.origin` and `event.source === window.parent` before handling navigation or update messages. |
| EPUB Privacy & External Media | `app/src/main/assets/modules/sanitizer.js` | Blocks remote images, `<video>`, `<audio>`, `<source>`, `<feImage>`, and CSS `image-set`/`url()` fetches inside books by default unless the user opts in per book. |
| Local Dictionary Fetch Isolation | `app/src/main/assets/Nyxen_EPUB_Reader.html` | Outbound dictionary API requests enforce `credentials: "omit"`, `referrerPolicy: "no-referrer"`, and request timeouts. |
| Library Deletion Cleanup | `app/src/main/assets/modules/storage.js` | Clearing the library purges IndexedDB `books`, `bookContents`, `bookAssets`, search history keys, and `localStorage` progress mirror entries together. |

## PoC Verification

### Unchecked WebView Navigation & Scheme Hijacking
#### Summary
| Field | Value |
|---|---|
| Issue Type | Unsafe WebView Scheme Handling & Unchecked Intent Dispatch |
| Impact | High |
| Affected File | `app/src/main/java/com/example/MainActivity.kt:411` |
| Test Scenario | Top-level navigation attempt to `intent://scan/#Intent;scheme=zxing;end` or `data:text/html,<script>...</script>` inside WebView |

#### How It Was Fixed
`shouldOverrideUrlLoading` now returns `false` only for `https://appassets.androidplatform.net/...` and `about:blank`, and restricts external `ACTION_VIEW` intents strictly to `http`/`https` URIs accompanied by `request.isForMainFrame && request.hasGesture()` and `Intent.CATEGORY_BROWSABLE`.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | WebView receives a navigation request for `intent://...` or `data:text/html,...` | Enters `shouldOverrideUrlLoading` |
| 2 | Checked against `ASSET_HOST`, `about:blank`, and `(scheme == "https" || scheme == "http") && request.isForMainFrame && request.hasGesture()` | All checks fail |
| 3 | Function returns `true` without calling `startActivity` or loading the URL | **Handled Safely** |

#### Conclusion
**Fix Verified** - Neither non-HTTP intents nor top-level `data:`/`blob:`/`file:` payloads can execute in the WebView or launch external apps without an explicit main-frame HTTP/HTTPS user tap.

---

### Backup JSON Prototype / Asset-Overwrite & Font Injection
#### Summary
| Field | Value |
|---|---|
| Issue Type | Untrusted JSON Deserialization & CSS Font-Name Injection |
| Impact | High |
| Affected File | `app/src/main/assets/Nyxen_EPUB_Reader.html:7579` |
| Test Scenario | Importing a crafted `.json` backup containing `"__proto__"` keys, `"color": "red; background:url(https://evil.test)"`, `"name": "Bad'Font;color:red{}"`, or `assetKey: "otherBook::cover"` |

#### How It Was Fixed
Backup import and startup state loading now route themes, configs, highlights, fonts, and book assets through dedicated allowlist sanitizers (`sanitizeReaderConfigPatch`, `sanitizeAppConfigPatch`, `sanitizeHighlightRecord`, `sanitizeFontName`), reject prototype keys, and enforce `${fb.id}::` asset ownership.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | Crafted backup JSON enters `backupJsonInput` `change` handler | Parsed via `JSON.parse` under 150 MB size guard |
| 2 | Settings/themes/highlights/fonts pass through `sanitizeReaderConfigPatch`, `sanitizeHighlightRecord`, and `sanitizeFontName`, while asset keys are checked against `assetKey.startsWith("${fb.id}::")` | Poisoned properties, CSS payloads, prototype keys, and mismatched assets are stripped or skipped |
| 3 | Verified via Node assertion harness on `sanitizeFontName` and `sanitizeCssColor` | **Handled Safely** |

#### Conclusion
**Fix Verified** - Untrusted `.json` backups and custom font filenames cannot inject CSS rules, pollute object keys, or overwrite another book's stored assets.

---

### SVG Entity Obfuscation & EPUB DOM Clobbering
#### Summary
| Field | Value |
|---|---|
| Issue Type | Obfuscated SVG Payloads & DOM ID Clobbering |
| Impact | High |
| Affected File | `app/src/main/assets/modules/sanitizer.js:138` |
| Test Scenario | EPUB content embedding `<div id="panelTypography" name="NyxenStorage">` and `data:image/svg+xml` containing `<a xlink:href="javascript&#x3a;alert(1)">` or `<style>@import ...</style>` |

#### How It Was Fixed
`isSafeSvgMarkupSnippet` now decodes numeric/named HTML entities before scanning and rejects `<style>` and `url(...)`, while `sanitizeEpubDom` strips any `id` colliding with host UI elements outside `#readerContent` and removes `name` on non-anchor tags.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | Payloads enter `NyxenSanitizer.isSafeDataImageUrl` and `NyxenSanitizer.sanitizeEpubDom` | Inspected during EPUB parsing and render sanitization |
| 2 | Entity-decoded SVG check flags `javascript:` and `<style>`; `sanitizeEpubDom` removes `id="panelTypography"` and `name="NyxenStorage"` while keeping `id="fn1"` | Malicious SVG rejected and UI clobbering attributes removed |
| 3 | Verified via Node PoC suite (`DOM clobbering & attribute sanitization PoC passed!`) | **Handled Safely** |

#### Conclusion
**Fix Verified** - Obfuscated SVG payloads are rejected and EPUB markup cannot shadow Nyxen's UI elements or break footnote anchors.

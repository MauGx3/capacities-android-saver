# Share to Capacities

An Android share target. Share a link from any app, stay where you were, and get a
[Capacities](https://capacities.io) Weblink with the readable page text in its notes.
The design is in [docs/design.md](docs/design.md).

## Setup

1. Install the app (below) and open it. Allow notifications: they report saves, failures and
   links you have already saved.
2. In **Capacities on desktop**, open **Settings > Capacities API** and create a token with
   **write access**. A token belongs to one space. Paste it into the app, press **Save**, then
   **Test**. The test only reads, so it also passes for a token without write access.
3. Optional: paste a [Firecrawl](https://www.firecrawl.dev) API key. It is used when the phone
   cannot read a page, or reads under about 150 words (not for a 404 or 410), and when you ask
   for a retry. The address of such a page is then sent to Firecrawl. A request costs one
   credit; a PDF costs one per page, and only the first 20 pages are read. Firecrawl prices some
   sites (such as X and LinkedIn) higher.

   The app does not send an address with a local or private host name, one whose name resolves
   on the phone to a private address (or does not resolve), one with a user name or password, or
   one with a parameter that usually holds a secret (such as `token`, `key`, `code`, `ticket`,
   `invite` or a signature). This goes by names: it cannot spot a secret in the path or under
   another parameter name, and it does not check where the address redirects.
4. In any app, share a link and pick **Save to Capacities**.

## Install

Android 8.0 or later.

From CI: open the latest run of the **CI** workflow under the repository's **Actions** tab,
download the `share-to-capacities-debug-apk` artifact and unzip it. From your own build:
`app/build/outputs/apk/debug/app-debug.apk`.

With ADB (turn on developer options and USB debugging first):

```sh
adb install -r app-debug.apk
```

**Android developer verification.** Since 30 September 2026, certified Android devices in Brazil
(also Indonesia, Singapore and Thailand) restrict installing apps from unregistered developers,
which affects opening an APK directly on the phone. Installing with ADB does not require
verification. The other routes are Android's "advanced flow" or registering a developer
account, including the free limited-distribution kind. See
<https://developer.android.com/developer-verification>.

## Signing

The APK is a debug build. Android installs an update only if it is signed with the same key as
the installed app.

- Builds on your own computer use your `~/.android/debug.keystore`, so they update each other.
- CI signs with the key in the optional repository secret `DEBUG_KEYSTORE_BASE64`. Without
  the secret, **every CI build has a new throwaway key**: to install it over an older one you must
  first uninstall the app, which **erases the saved tokens and the list, including unsent links**.
- Pull requests from forks do not receive the secret, so they always use a throwaway key.
- A CI build and a local build update each other only if both use the same key.

### Create the secret

Make a key outside the repository (the alias and passwords must be exactly these):

```sh
keytool -genkeypair -keystore ~/capacities-debug.keystore \
  -storepass android -keypass android -alias androiddebugkey \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
base64 < ~/capacities-debug.keystore | tr -d '\n'
```

Copy the output into a new secret named `DEBUG_KEYSTORE_BASE64` under the repository's
**Settings > Secrets and variables > Actions**. Keep the file as a backup, and never commit it or
share it: the password is public, so the file alone is enough to sign an update to your app.
To sign local builds with the same key, copy it to `~/.android/debug.keystore` (this replaces the
debug key used by your other Android projects).

## Build and test

`:core` holds everything that does not need Android and is tested with only a JDK (17 or later):

```sh
./gradlew :core:test
```

`:app` is included when an Android SDK is found (`ANDROID_HOME`, `ANDROID_SDK_ROOT` or
`sdk.dir` in `local.properties`), with platform 36:

```sh
./gradlew :app:lintDebug :app:assembleDebug
```

The page reader is [Defuddle](https://github.com/kepano/defuddle) 0.19.13 (MIT), vendored in
`app/src/main/assets` with its license. To check it, or after updating it:

```sh
cd tools/defuddle-test && npm ci && npm test
```

To update it, change the version in `tools/defuddle-test/package.json`, run `npm install` there,
and copy `node_modules/defuddle/dist/index.full.js` to
`app/src/main/assets/defuddle.full.js`.

## How it behaves

- A shared link is written to the phone before anything else. Without a connection it waits,
  and it is retried with increasing delays.
- Every write carries an idempotency key. After more than a day, the app first searches
  Capacities for the object, so a retry does not create a second copy.
- Sharing a saved link again asks first.
- A page that cannot be read is saved as a plain link, marked "link only".
- Keys are encrypted with an Android Keystore key, and nothing is included in backups.
- Page HTML is parsed as an inert document: its scripts do not run and nothing in it loads.
- User names and passwords written into a URL are removed before it is stored.

## Limits

- Pages behind a login or paywall, and pages that need JavaScript to show their text, are often
  "link only" or partial unless Firecrawl can read them.
- Downloads are limited to 5 MB and notes to 200,000 characters.

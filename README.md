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
3. Optional: paste a [Firecrawl](https://www.firecrawl.dev) API key. It is used only when the
   phone cannot read a page, or reads under about 150 words. The address of such a page is sent
   to Firecrawl. Local, private-network and token-carrying addresses never are.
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
- CI keeps its debug key in the GitHub Actions cache, and no key is committed. GitHub deletes a
  cache that has not been used for 7 days. The next build then has a new key: uninstall the app
  and install again, which **erases the saved tokens and the list, including unsent links**.
- Pull request builds use a throwaway key.
- A workflow run can read the cache, so anyone who can open a pull request could copy this key.
  Keep the repository private, or remove the cache step.
- A CI build and a local build have different keys and cannot update each other.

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

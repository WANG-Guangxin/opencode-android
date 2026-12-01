# Building a release APK from this fork

Upstream ships releases to Google Play from `dev` ([releasing.md](releasing.md)): CI builds an
unsigned `:app:bundleRelease` and signs it with the Play upload key. A fork has neither that key
nor Play access, so it sideloads a **self-signed release APK** instead. Everything below is
fork-local and never committed.

## The key (once)

The release is signed with a PKCS12 keystore kept outside the repository:

```
/root/android-keys/opencode-mobilecode-release.jks     # alias opencode-release, 4096-bit RSA, 10000 days
/root/android-keys/opencode-mobilecode-release.password # its store and key password, mode 600
```

`keystore.properties` at the project root (gitignored) points the build at them:

```properties
storeFile=/root/android-keys/opencode-mobilecode-release.jks
storePassword=…
keyAlias=opencode-release
keyPassword=…
```

`app/build.gradle.kts` reads that file when it exists and gives the `release` build type its
signing config; without it the release stays unsigned, exactly as CI builds it.

**Back the keystore up** (it is not in git, and nothing regenerates it): lose it and every later
build is a different app to Android — the phone has to uninstall the old one first, losing its
saved servers and their proxy cookies. The certificate is valid until 2054.

The first install on a phone that has the Play build of `ai.opencode.mobilecode` fails with a
signature mismatch (Play App Signing holds a different key): uninstall Play's build first. The
debug build (`ai.opencode.mobilecode.debug`) is a separate app and installs beside either.

## The build

```sh
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ANDROID_HOME=/opt/android-sdk
OC_VERSION_NAME=0.2.0 OC_VERSION_CODE=2 \
  /opt/gradle-9.8.2/bin/gradle --no-daemon :app:assembleRelease
```

- `OC_VERSION_NAME` is the release's `versionName`; `OC_VERSION_CODE` its `versionCode` (bump it
  for every release: Android refuses to install a lower one over an installed app).
- Output: `app/build/outputs/apk/release/app-release.apk` (about 70 MB: R8 strips and shrinks it).
- Check it before shipping:

  ```sh
  build-tools/37.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
  build-tools/37.0.0/aapt2 dump badging app/build/outputs/apk/release/app-release.apk | head -1
  ```

- Install: `adb install -r app/build/outputs/apk/release/app-release.apk`, or copy the file to the
  phone and open it.

R8 is on for release builds, so a build that compiles can still fail at run time. Smoke-test the
APK on a device or emulator — the connection screen, a connect (through the proxy, when there is
one) and Home — before handing it out.

## Publishing it on the fork (optional)

A GitHub Release is only a download page for the APK. With the GitHub CLI:

```sh
gh release create v0.2.0 app/build/outputs/apk/release/app-release.apk \
  --title "OpenCode 0.2.0 (fork)" --notes "Reverse-proxy sign-in" --target feature/proxy-sign-in
```

Without `gh`, use the repository's *Releases → Draft a new release* page in a browser and attach
the APK. Tag names follow upstream's `vX.Y.Z`, which is also what `versionName` should say.

# Releasing Lumen

## The signing key (keep it safe)

Every Lumen release is signed with one private key. Android only installs an update over an existing Lumen when it is
signed with the same key, so **losing the key means nobody can update Lumen without uninstalling it (and losing their
profiles and play history)**.

- Key: `~/.lumen-keys/lumen-release.jks` (PKCS12, RSA 4096, alias `lumen`, valid 100 years), created 2026-12-05.
- Passwords: `~/.lumen-keys/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).
- SHA-256 fingerprint: `CA:FB:5C:C6:9E:4D:1B:D6:0A:7A:FC:F0:58:F8:96:3E:CF:4B:0B:79:49:81:4D:B0:56:CD:A8:75:B9:D3:79:92`
- Back up **both files** somewhere off this PC (a password manager's file attachment, or an encrypted USB stick).
- Never commit them. Never put them in the public repo or a GitHub secret you don't control.

`app/build.gradle.kts` reads `~/.lumen-keys/keystore.properties` (or the file given with `-Plumen.signing=<path>`). Without
it a release build falls back to the debug key, which is fine for testing but can't update a real install.

## Build a release

```
./gradlew :app:assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`. Check its signature:

```
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

The SHA-256 digest must match the fingerprint above.

## Artwork server

The build's default artwork server is `lumen.artServerUrl` in `gradle.properties` (the Cloudflare Worker in
`server/art-proxy`, free plan, shared rate limit of 120 requests a minute per IP). A player's own SteamGridDB key always
wins over it (Settings > Art and Downloads > Art).

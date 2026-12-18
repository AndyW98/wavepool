# Releasing

Releases are automatic. Every push to `main` runs `.github/workflows/release.yml`:

1. tests and lint must pass;
2. **semantic-release** reads the commits since the last `vX.Y.Z` tag and decides the next version;
3. `scripts/build-release.sh` writes `app/version.properties` and builds **signed** release APKs
   (one per ABI) plus `SHA256SUMS.txt` into `dist/`;
4. `CHANGELOG.md` and `app/version.properties` are committed back (`chore(release): X.Y.Z [skip ci]`);
5. the tag and a **GitHub Release** with the notes and the APKs are published.

If no commit warrants a release (only `docs:`, `chore:`, …), nothing is published.

## Commit messages decide the version

[Conventional Commits](https://www.conventionalcommits.org/):

| Commit | Release | Example |
|---|---|---|
| `fix: …` / `perf: …` / `revert: …` | patch (1.4.**1**) | `fix(player): keep position after rotation` |
| `feat: …` | minor (1.**5**.0) | `feat: subscribe to playlists` |
| `feat!: …` or a `BREAKING CHANGE:` footer | major (**2**.0.0) | `feat!: new backup format` |
| `docs:` `refactor:` `test:` `build:` `ci:` `chore:` | none | `docs: explain watched folders` |

The changelog groups Features, Bug fixes, Performance and Reverts. Pull request titles are checked
by CI because a squash merge uses the title as the commit message.

The app's `versionCode` is derived from the version (`major × 1,000,000 + minor × 1,000 + patch`), so
every release installs over the previous one. The version is shown in **Settings → About**.

## One-time setup

### 1. Signing key (required to publish)

Android only installs an update over an app **signed with the same key**, so releases use one
long-lived key kept in GitHub secrets. Without it, the release workflow skips publishing and shows a
dry run of the release it *would* make.

Create a key once, on your own computer, and **back it up somewhere safe**: losing it means users must
uninstall (and lose their library) to install future versions.

```sh
keytool -genkeypair -v -keystore stillwater-release.jks -alias stillwater \
  -keyalg RSA -keysize 4096 -validity 36500
base64 -w0 stillwater-release.jks > keystore.b64      # macOS: base64 -i stillwater-release.jks -o keystore.b64
```

No Java available (or `keytool` crashes, e.g. in Termux on recent Android)? Create the same kind of
keystore with OpenSSL. Use one password for every prompt:

```sh
openssl req -x509 -newkey rsa:4096 -sha256 -days 36500 -subj "/CN=Wave Pool" -keyout key.pem -out cert.pem
openssl pkcs12 -export -inkey key.pem -in cert.pem -name stillwater -out stillwater-release.jks
rm key.pem cert.pem
base64 -w0 stillwater-release.jks > keystore.b64
```

The result is a PKCS12 keystore with the alias `stillwater`, which Gradle signs with directly. The alias value stays `stillwater` for the existing keystore (it is not re-keyed); only the secret's name is `WAVE_POOL_KEY_ALIAS`.

In GitHub: **Settings → Secrets and variables → Actions → New repository secret**:

| Secret | Value |
|---|---|
| `WAVE_POOL_KEYSTORE_BASE64` | contents of `keystore.b64` |
| `WAVE_POOL_KEYSTORE_PASSWORD` | the keystore password you chose |
| `WAVE_POOL_KEY_ALIAS` | `stillwater` (keep this value: the existing keystore's alias is still `stillwater`) |
| `WAVE_POOL_KEY_PASSWORD` | the key password (same as the keystore password unless you set another) |

Delete `keystore.b64` afterwards. Re-run the **Release** workflow (Actions → Release → Run workflow)
to publish the pending release.

!!! warning "Switching from debug builds"
    APKs built earlier from CI artifacts or sent by hand are signed with a *debug* key. The first
    release-signed APK can't install over them: **back up** (Settings → Backup & restore, with video
    files), uninstall, install the release, and restore. After that, releases update in place.

### 2. Branch protection

The workflow pushes the changelog commit to `main` with the built-in `GITHUB_TOKEN`. If `main` is
protected, allow GitHub Actions to bypass the rule (or the release step fails at the push).

### 3. GitHub Pages

**Settings → Pages → Build and deployment → Source: GitHub Actions.** The `Docs → GitHub Pages`
workflow then publishes on every push to `main`. Pages for **private** repositories needs a paid
GitHub plan; on private repos you can also restrict who can see the site.

## Running a release by hand

```sh
npm ci                                   # Node ≥ 26.13 (semantic-release 26)
export GITHUB_TOKEN=…                    # a token that can push and create releases
export WAVE_POOL_KEYSTORE_FILE=… WAVE_POOL_KEYSTORE_PASSWORD=… WAVE_POOL_KEY_ALIAS=… WAVE_POOL_KEY_PASSWORD=…
npx semantic-release --dry-run           # what would happen
npx semantic-release                     # do it
```

`./scripts/build-release.sh 1.2.3` builds signed APKs for a given version without releasing.

## When a tag exists but its GitHub Release doesn't

semantic-release pushes the tag and the `chore(release)` commit before it creates the GitHub Release.
If GitHub rejects a later push or upload, the run fails with the tag in place, and a re-run won't
help: the tag exists, so there is nothing new to release. Publish the missing release instead:

1. **Actions → Release → Run workflow** on `main`.
2. Set **repair_tag** to the tag (for example `v1.0.1`) and run it.

That run checks out the tag, rebuilds its signed APKs, and publishes them with the tag's section of
`CHANGELOG.md` as the notes. If the release already exists it does nothing.

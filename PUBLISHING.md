# Publishing

Releases are automated from git tags: pushing `vX.Y.Z` runs CI, creates a
GitHub release with the jar, and — when the Modrinth secrets are set —
publishes the same jar to Modrinth.

## One-time Modrinth setup

The Modrinth project does **not** exist until you create it. Two options:

### Option A — scripted (fastest)

1. Create a Personal Access Token at <https://modrinth.com/settings/pats>
   with scopes **Create projects**, **Create versions**, and **Edit projects**.
2. From the repo root:

   ```bash
   MODRINTH_TOKEN=<pat> python3 scripts/modrinth_create.py
   ```

   This creates the `yabm` project with the icon
   (`src/main/resources/assets/yabm/icon.png`) and the listing body
   (`MODRINTH.md`), and prints the project ID.
3. Put the ID in `gradle.properties`:

   ```properties
   modrinth_project_id=<id from the script>
   ```

### Option B — website

1. <https://modrinth.com/mod/create> — name `YABM`, slug `yabm`, type **Mod**,
   loaders **Fabric**, categories **Utility** + **Management**,
   license **Apache-2.0**.
2. Upload `src/main/resources/assets/yabm/icon.png` as the icon.
3. Paste the contents of `MODRINTH.md` into the description.
4. Copy the project ID (Settings → Project ID) into `gradle.properties`.

## Publishing a version

Bump `mod_version` in `gradle.properties`, merge to `main`, then tag:

```bash
git tag -a v0.2.6 -m "YABM 0.2.6"
git push origin v0.2.6
```

### Publish to Modrinth from your machine

```bash
MODRINTH_TOKEN=<pat with Create versions scope> ./gradlew modrinth
```

The Minotaur config in `build.gradle` sets:

- version number/name/type from `mod_version` / `release`
- game versions `26.2`, `26.3`
- loader `fabric`
- required dependency **Fabric API**
- changelog linking to the GitHub release
- description sync source `MODRINTH.md` (`./gradlew modrinthSyncBody`)

### Publish from CI

Add repository secrets (Settings → Secrets and variables → Actions):

| Secret | Value |
|---|---|
| `MODRINTH_TOKEN` | Personal access token (Create versions) |
| `MODRINTH_PROJECT_ID` | The Modrinth project ID |

With both set, every `v*` tag publishes to Modrinth automatically.
Without them the Modrinth step is skipped and GitHub releases still work.

## Listing assets

- Icon: `src/main/resources/assets/yabm/icon.png` (512×512, also bundled in the jar)
- Description: `MODRINTH.md` (Modrinth-flavoured; `README.md` is GitHub-flavoured)

## CurseForge

The jar is a standard Fabric mod and can be uploaded to CurseForge manually:
use `build/libs/yabm-<version>.jar`, select Fabric and versions 26.2/26.3,
and mark Fabric API as a required dependency.

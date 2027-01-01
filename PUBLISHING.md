# Publishing

Releases are automated from git tags: pushing `vX.Y.Z` runs CI, creates a
GitHub release with the jar, and — when the Modrinth secrets are set —
publishes the same jar to Modrinth.

## Modrinth project

The project is live at <https://modrinth.com/mod/yabm> (ID `FRZUx48d`,
recorded as `modrinth_project_id` in `gradle.properties`). New projects on
Modrinth must be created as drafts, have a first version uploaded, and then be
submitted for moderator review; it appears publicly once approved.

The one-time creation has already been done (2027-01-01) and the project was
submitted for review. The scripts are kept for reference/recovery:

1. Create a Personal Access Token at <https://modrinth.com/settings/pats>
   with scopes **Create projects**, **Edit projects**, and **Create versions**.
2. Create the draft project, upload the first version, and submit for review:

   ```bash
   MODRINTH_TOKEN=<pat> python3 scripts/modrinth_create.py
   MODRINTH_TOKEN=<pat> ./gradlew modrinth
   MODRINTH_TOKEN=<pat> python3 scripts/modrinth_submit.py
   ```

   `modrinth_create.py` creates the `yabm` draft with the icon
   (`src/main/resources/assets/yabm/icon.png`) and listing body
   (`MODRINTH.md`) and sets the `dedicated_server_only` environment.
   `modrinth_submit.py` moves the draft into Modrinth's review queue.

## Publishing a version

Bump `mod_version` in `gradle.properties`, merge to `main`, then tag:

```bash
git tag -a v0.2.7 -m "YABM 0.2.7"
git push origin v0.2.7
```

### Publish to Modrinth from your machine

```bash
MODRINTH_TOKEN=<pat with Create versions scope> ./gradlew modrinth
```

The Minotaur config in `build.gradle` sets:

- version number/name/type from `mod_version` / `release`
- game versions `26.2`, `26.3`
- loader `fabric`
- environment `dedicated_server_only`
- required dependency **Fabric API**
- changelog linking to the GitHub release
- description sync source `MODRINTH.md` (`./gradlew modrinthSyncBody`)
- project ID from `MODRINTH_PROJECT_ID` or `modrinth_project_id`

### Publish from CI

Repository secrets (Settings → Secrets and variables → Actions):

| Secret | Value |
|---|---|
| `MODRINTH_TOKEN` | Personal access token (Create versions) |
| `MODRINTH_PROJECT_ID` | `FRZUx48d` |

With both set, every `v*` tag publishes to Modrinth automatically.
Without them the Modrinth step is skipped and GitHub releases still work.

## Listing assets

- Icon: `src/main/resources/assets/yabm/icon.png` (512×512, also bundled in the jar)
- Description: `MODRINTH.md` (Modrinth-flavoured; `README.md` is GitHub-flavoured)

## CurseForge

The jar is a standard Fabric mod and can be uploaded to CurseForge manually:
use `build/libs/yabm-<version>.jar`, select Fabric and versions 26.2/26.3,
and mark Fabric API as a required dependency.

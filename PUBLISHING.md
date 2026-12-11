# Publishing

Releases are automated from git tags: pushing `vX.Y.Z` runs CI, creates a
GitHub release with the jar, and (when configured) publishes the same jar to
Modrinth.

## Versioning

Bump `mod_version` in `gradle.properties`, merge to `main`, then tag:

```bash
git tag -a v0.2.1 -m "YABM 0.2.1"
git push origin v0.2.1
```

## Modrinth setup (one time)

1. Create the project at <https://modrinth.com/mod/create>:
   - Name: `YABM`
   - Project type: `Mod`, loaders: `Fabric`, game versions: `26.2` and `26.3`
   - License: Apache-2.0; link the source repo `tester248/yabm`
2. Copy the **project ID** (project page → Settings → Project ID, or the slug
   from the URL) into `gradle.properties`:
   ```properties
   modrinth_project_id=xxxxxxxx
   ```
3. Create a **Personal Access Token** at
   <https://modrinth.com/settings/pats> with the `Create versions` scope.

## Publishing manually

```bash
MODRINTH_TOKEN=<token> ./gradlew modrinth
```

The version is taken from `mod_version`; the jar, game versions (`26.2`,
`26.3`), loader (`fabric`) and the required Fabric API dependency are declared
in `build.gradle` under `modrinth {}`.

## Publishing from CI

Add repository secrets (Settings → Secrets and variables → Actions):

| Secret | Value |
|---|---|
| `MODRINTH_TOKEN` | the personal access token |
| `MODRINTH_PROJECT_ID` | the Modrinth project ID |

With both set, every `v*` tag publishes to Modrinth automatically after the
GitHub release. Without them the step is skipped.

## Other platforms

The jar is a standard Fabric mod, so it can also be uploaded to CurseForge
manually (CurseForge has no official token API for this flow). Use
`build/libs/yabm-<version>.jar` from `./gradlew build`.

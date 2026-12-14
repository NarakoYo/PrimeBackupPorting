# PrimeBackup Porting Development Rules

- Encoding: UTF-8.
- License: LGPL-3.0-only, matching upstream. Preserve upstream MCDReforged and Prime Backup copyrights, licenses, pinned commit notices, and source snapshots.
- Upstream sources:
  - https://github.com/TISUnion/PrimeBackup
  - https://github.com/MCDReforged/MCDReforged
- Project repository (public open-source): https://github.com/NarakoYo/PrimeBackupPorting
- Versioning rule: unless the user explicitly requests a different major/minor version, only increment the last numeric segment as a small update (for example `0.8.1` -> `0.8.2`). Prereleases use `-alpha` / `-beta` suffixes and must be visibly marked in the mod and web UI.
- Never commit `TestServer/`, runtime caches/stages, build outputs, local databases, manager tokens, personal absolute paths, private email addresses, or GitHub credentials.
- Keep all displayed paths dynamic and derived from the active server/manager configuration.
- Before any GitHub publish, run the repository content audit and verify no personal paths, tokens, world data, or local runtime files are staged.
- Publishing is opt-in only: never create Git tags, GitHub Releases, push commits, change repository visibility, or upload release assets unless the user explicitly asks to publish or release. Local implementation, testing, building, and local deployment do not imply permission to publish.

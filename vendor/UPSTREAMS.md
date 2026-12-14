# Pinned upstream sources

These source snapshots are vendored so builds and runtime packs do not depend on
live GitHub access.

| Component | Version | Commit |
| --- | --- | --- |
| MCDReforged | 2.16.3 | `8522e1f8897602eddd9e782506b46ba350eaee81` |
| Prime Backup | 1.15.0 | `77d32a17143268a44e0b348c74241f084bb61513` |

Both projects are licensed under LGPL-3.0-only. Their complete license files are
kept beside each source snapshot. Local PrimeBackupPorting integration code lives
outside these directories wherever possible; runtime-generated configuration is
not considered an upstream source patch.

Update procedure:

1. Fetch the desired upstream tag into a clean temporary checkout.
2. Verify the commit and run upstream tests.
3. Replace the matching directory under `vendor/`.
4. Update this file and `vendor/checksums.sha256`.
5. Rebuild all runtime packs and rerun the bridge integration tests.


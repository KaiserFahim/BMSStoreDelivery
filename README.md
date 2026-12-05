> **6 December 2026:** Use the clean source/build and downloads described in [SECURITY-CLEANUP.md](SECURITY-CLEANUP.md). Earlier archived server binaries were superseded.

# BMSStoreDelivery archive

Captured 5 December 2026 from the BMS project files and the installed BMS New plugin.

- Plugin version: 2.1.0
- Exact artifact SHA-256: `6c126438cd865af62e2a556450989776c8be04c0db16cc5fb3d5e31b6b330966`
- Source files located: 1
- Source/build equivalence: not established by this archive operation.

Start with `ARCHIVE-MANIFEST.json`, `CHAT-CONTEXT.md`, the original README/build files when present, and `src/`. `source-history/` preserves differing source variants; it is not a compilation input. `recovery-scripts/` retains relevant historical patches. Review paths and supply local dependencies before running scripts.

The archived live JAR is the authoritative installed build. Recovered source may predate bytecode patches; do not replace the server JAR without rebuilding and testing. Runtime databases, player records, credentials, worlds and downloaded commercial dependency JARs are excluded. Existing licenses and notices continue to apply; private storage does not grant an open-source license.

## Automated clean builds

See [BUILD-AND-SCAN.md](BUILD-AND-SCAN.md) for GitHub Actions, the same local build/check command, aj-compatible JavaScript detection, deep LMX checks and verified release artifacts.

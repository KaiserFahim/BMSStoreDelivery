# Clean build — 6 December 2026

Current source and artifacts replace the previous infected server archive. Download `artifacts/BMSStoreDelivery-2.1.0.jar` or the `clean-build-2026-12-06` release. SHA-256: `e7dcbbfcc0f6b50e58960777ea4e2ebee43ba3a9d13346108781bc451abf15cd`.

Build from the repository root using JDK 21: `mvn package`. Then run `python verify_artifact.py target/BMSStoreDelivery-2.1.0.jar`. The verifier checks ZIP CRC, known LMX entry names and class references, including embedded JARs. It does not certify every malware family.

Maven package completed successfully. No unit tests are present in this project. All compiled plugin classes match the clean installed build after excluding debug information.

The former recovered-live-source decompiled files contained an injected constructor call and import. They now mirror the clean original Java in src/main/java; only src/main/java is compiled.

Old commits are retained as history and may contain superseded infected archives. Do not use binaries from historical commits. Current branch artifacts and current release downloads were replaced and checksum verified.

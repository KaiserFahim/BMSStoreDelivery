# Build and scan, locally and in GitHub Actions

Pushes to main, pull requests and manual Actions runs compile with JDK 21 and run tests. Version tags (`v*`) also publish a release after the build and both scans pass. A detection, unreadable/corrupt archive, missing output or failed test blocks verified artifacts and releases. Scan reports are retained even on failure. No server restart or deployment is performed.

The same entry point works on your computer:

```sh
python tools/check_build.py
```

Install JDK 21, Maven, Python 3 and Node 22+ (CI uses Node 24). Set JAVA_HOME to JDK 21. If Maven is not on PATH, set MAVEN_CMD to its executable. MAVEN_REPO_LOCAL optionally selects a local dependency cache. SellGUI's two compile-only API JARs download from official GitHub releases with pinned SHA-256 checksums; they remain excluded from Git.

Checks run before and after Maven clean verify. Successful output is in dist/ (JAR and SHA256SUMS); detailed reports are in scan-reports/. Maven runs the plugin's tests; the eight scanner regression tests verify clean files, a harmless synthetic LMX fixture, nested infection, injected source, class-only references, corrupt files and missing/empty inputs.

## Scanners

- `node tools/aj_lmx_scan.mjs PATH...`: same raw File.text()/includes("l/M/x") rule observed in https://trojan-scanner.ajg0702.us/. Blob.text() uses the same browser Web API decoding. See tools/aj-scanner-provenance.json. This runs entirely locally, needs no website/API availability and sends no JAR to the scanner site.
- `python tools/lmx_guard.py PATH...`: additionally inspects ZIP entries, CRCs, every class reference, embedded JARs and Java sources for the known LMX infection. Bounded inspection fails closed when limits are exceeded.

You can pass a plugin folder to both commands to check local JARs without compiling or running them. These checks target known LMX indicators; they do not guarantee the absence of every malware family or program bug. The website adapter is deliberately pinned to the reviewed rule; future upstream changes require review.

GitHub Actions use immutable action commit pins, read-only build permissions, and a separate write-permission release job. Pull requests do not receive release credentials. JARs are rechecked after downloading into the release job.

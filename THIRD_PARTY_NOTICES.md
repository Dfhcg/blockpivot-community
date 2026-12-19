# Third-party notices and dependency register

Only use third-party dependencies from official project release channels and comply with each artifact's license. This project must not copy or adapt third-party source code or imitate distinctive UI/assets/text/interaction patterns.

| Component | Version | Declared coordinate | License (provisional) | Use | Evidence state |
|---|---|---|---|---|---|
| Jackson Databind | 2.18.2 | `com.fasterxml.jackson.core:jackson-databind` | Apache-2.0 | Strict daemon JSON parsing | Declared in build; artifact/POM not resolved here |
| Jackson Core | 2.18.2 | `com.fasterxml.jackson.core:jackson-core` | Apache-2.0 | JSON parser and read constraints; should arrive transitively from Databind | Declared transitively; no explicit override; artifact not resolved |
| Jackson Annotations | 2.18.2 | `com.fasterxml.jackson.core:jackson-annotations` | Apache-2.0 | Databind annotations; should arrive transitively | Declared transitively; no explicit override; artifact not resolved |
| JUnit Jupiter | 5.11.4 | `org.junit.jupiter:junit-jupiter` | Verify exact metadata from official artifact; commonly EPL-2.0 with additional notices | Tests only | Declared in build; artifact/POM not resolved |

This is a preliminary register, not a release notice bundle. Before release: resolve the complete dependency graph from official repositories, inspect exact POM/license files, verify transitive dependency licenses, generate SBOM, include applicable license texts and notices, and check current vulnerabilities. No download, build, or license verification is claimed yet.

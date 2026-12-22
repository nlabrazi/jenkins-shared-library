# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [v0.8.0] - 2026-12-22

### Added

- Add `flock`-based multi-slot concurrency cap in `runPlaywrightE2e` (`maxConcurrent: 2` by default, `lockDir` under `${JENKINS_HOME}/locks/playwright-e2e`) to prevent VPS CPU saturation during parallel CI / Renovate waves
- Configure automatic weekly Jenkins artifact pruning in `standardNodePipeline` via `buildDiscarder(logRotator(artifactDaysToKeepStr: '7', artifactNumToKeepStr: '10'))` (configurable via `artifactDaysToKeep` / `artifactNumToKeep`)

### Changed

- Default `runPlaywrightE2e` to `archiveReports: 'onFailure'` (also accepting `'always'`/`true` or `'never'`/`false`) and clean up `playwright-report` and `test-results` from the workspace (`cleanupReports: true`) before and after execution

## [v0.7.1] - 2026-12-22

### Changed

- Upgrade default pinned Trivy scanner image in `securityScan` from `aquasec/trivy:0.76.2` to `aquasec/trivy:0.77.0` (aligned with `vps-infra` weekly security watch)

### Added

- Add Renovate `customManagers` regex rules in `renovate.json` to track pinned `gitleaks`, `trivy`, and `semgrep` Docker image versions in `vars/securityScan.groovy`

### Fixed

- Add automatic `3×` retry with linear backoff on `docker push` in `dockerBuildAndPush` (`pushRetries`, `pushRetryDelaySeconds`) to mitigate transient GHCR `unknown blob` errors

## [v0.7.0] - 2026-12-06

### Added

- Add `runPlaywrightE2e` shared step that resolves `@playwright/test` from `package-lock.json` and runs E2E tests inside the matching `mcr.microsoft.com/playwright:v<version>-noble` container without hardcoding Playwright versions in consumer `Jenkinsfile`s
- Integrate `runPlaywrightE2e` directly into `standardNodePipeline` when `e2e: true` (or a config map / `e2eConfig`) is enabled

## [v0.5.2] - 2026-12-04

### Changed

- Enable `failOnSecrets: true` by default in `securityScan` (CVE, misconfig, and SAST findings remain report-only via `failOnFindings: false`)

## [v0.5.1] - 2026-12-04

### Fixed

- Serialize shared Trivy cache access across concurrent Jenkins builds with `flock` in `securityScan` to prevent BoltDB `fscache` lock timeout errors

## [v0.5.0] - 2026-12-04

### Added

- Add `securityScan` shared step running pinned ephemeral Gitleaks, Trivy (`fs` & single/multi `image` via `trivyImage` / `trivyImages`), and Semgrep OSS containers with fail-soft execution and automatic skip on `renovate/*` branches
- Normalize scanner outputs into `.security-reports/security-summary.json` with deterministic SHA-256 fingerprints (repo-relative Gitleaks paths and SHA-stripped Trivy image targets), console summary table, and Jenkins artifact archiving
- Integrate opt-in `securityScan` stage into `standardNodePipeline` with automatic `trivy image` scanning of freshly built images before local SHA tag cleanup

## [v0.4.0] - 2026-11-25

### Added

- Skip started and success notifications on renovate/* branches

## [v0.3.3] - 2026-11-23

### Changed

- Remove local sha tag after build/push to prevent VPS disk bloat

## [v0.3.2] - 2026-11-22

### Fixed

- Namespace helper env vars to avoid reserved DOCKER_CONTEXT collision

## [v0.3.1] - 2026-11-22

### Fixed

- Guard optional env vars unset by Jenkins withEnv under set -u

## [v0.3.0] - 2026-11-22

### Added

- Support optional GHCR Docker build & push in standardNodePipeline
- Add dockerBuildAndPush helper for GHCR publishing

## [v0.2.3] - 2026-11-14

### Changed

- Remove renovate PR notification functionality

## [v0.2.1] - 2026-11-13

### Changed

- Add renovate configuration file

## [v0.2.0] - 2026-11-08

### Added

- Add support for renovate pr notification and improve package published message
- Support package publication Telegram notifications

## [v0.1.1] - 2026-09-19

### Changed

- Improve telegram notification reliability with error handling

## [v0.1.0] - 2026-09-19

### Added

- Enhance Telegram notification with detailed build information
- Add telegram notification shared library

<a id="readme-top"></a>

<!-- PROJECT SHIELDS -->
[![Contributors][contributors-shield]][contributors-url]
[![Forks][forks-shield]][forks-url]
[![Stargazers][stars-shield]][stars-url]
[![Issues][issues-shield]][issues-url]
[![MIT License][license-shield]][license-url]
[![LinkedIn][linkedin-shield]][linkedin-url]

<!-- TABLE OF CONTENTS -->
<details>
  <summary>Table of Contents</summary>
  <ol>
    <li>
      <a href="#about-the-project">About The Project</a>
      <ul>
        <li><a href="#description">Description</a></li>
        <li><a href="#planned-features">Planned Features</a></li>
        <li><a href="#built-with">Built With</a></li>
      </ul>
    </li>
    <li>
      <a href="#getting-started">Getting Started</a>
      <ul>
        <li><a href="#prerequisites">Prerequisites</a></li>
        <li><a href="#installation">Installation</a></li>
        <li><a href="#repository-structure">Repository Structure</a></li>
        <li><a href="#configuration">Jenkins Configuration &amp; Credentials</a></li>
        <li><a href="#usage">Usage</a></li>
        <li><a href="#pipeline-steps-reference">Pipeline Steps Reference</a></li>
        <li><a href="#tests">Validation</a></li>
      </ul>
    </li>
    <li>
      <a href="#contributing">Contributing</a>
      <ul>
        <li><a href="#license">License</a></li>
        <li><a href="#contact">Contact</a></li>
      </ul>
    </li>
  </ol>
</details>

<!-- ABOUT THE PROJECT -->
<a id="about-the-project"></a>
# 🧠 About The Project — Jenkins Shared Library (nabster-ci)

<p align="center">
  <a href="https://github.com/nlabrazi/jenkins-shared-library">
    <img src="docs/banner.jpg" alt="Jenkins Shared Library (nabster-ci) Banner" width="100%" />
  </a>
</p>

<a id="description"></a>
### ℹ️ Description

Jenkins Shared Library (`nabster-ci`) is a reusable Jenkins Pipeline library used to centralize common CI/CD logic across multiple `nlabrazi` repositories.

The goal is to keep individual `Jenkinsfile` files concise and focused on project-specific steps while shared concerns — Telegram build & release notifications, ephemeral GitHub Packages authentication, BuildKit secret injection, GHCR image publishing, and standardized Node/Nuxt pipelines — live in one versioned library.

- ♻️ Reusable global Jenkins Pipeline steps stored under `vars/` and versioned independently from application repositories.
- 🧩 Complete declarative Node/Nuxt pipeline ([`standardNodePipeline`](vars/standardNodePipeline.groovy)) supporting check, typecheck, unit tests, build, dynamic Playwright E2E, optional GHCR image publishing, and optional security scanning.
- 🎭 Lockfile-driven Playwright E2E helper ([`runPlaywrightE2e`](vars/runPlaywrightE2e.groovy)) resolving the exact `@playwright/test` version from `package-lock.json` and running tests inside the matching `mcr.microsoft.com/playwright:v<version>-noble` container — zero hardcoded Playwright versions in application `Jenkinsfile`s.
- 🐳 Docker BuildKit helpers ([`dockerBuildAndPush`](vars/dockerBuildAndPush.groovy) & [`dockerBuildWithPackages`](vars/dockerBuildWithPackages.groovy)) injecting ephemeral `.npmrc` secrets cleanly, publishing OCI-labeled images to **GHCR (`ghcr.io`)**, using isolated `DOCKER_CONFIG`, and cleaning up local SHA tags after build/push to prevent VPS disk bloat.
- 🛡️ Ephemeral container security scanning ([`securityScan`](vars/securityScan.groovy)) running pinned **Gitleaks**, **Trivy** (`fs` & built `image`), and **Semgrep OSS** scans, normalizing findings into a fingerprinted `security-summary.json` archived as Jenkins build artifacts, skipping `renovate/*` branches by default, failing builds on detected secrets (`failOnSecrets: true`), and keeping CVE/SAST findings non-blocking by default.
- 🔐 Ephemeral `npm ci` helper ([`npmCi`](vars/npmCi.groovy)) configuring `@nlabrazi` GitHub Packages authentication with `umask 077` without leaking tokens.
- 📬 Resilient Telegram notifications ([`notifyTelegram`](vars/notifyTelegram.groovy)) for build start/success/failure and package releases — automatically suppressing noisy `started` and `success` notifications on `renovate/*` branches while still alerting on failures.

---

<a id="planned-features"></a>
## 🚀 Planned Features

- 🔄 Add shared helpers for deployment workflows.
- 📊 Integrate deployment status reporting with Sentinel.
- 🔔 Add notification rules such as `fixed` (recovery after failure) and deployment-only events.
- 🛡️ Add optional `docker push` retry (`3x`) for transient GHCR `unknown blob` errors and optional secret-leak alert hooks.

---

<a id="built-with"></a>
### 🏗️ Built With

* [![Jenkins][Jenkins.io]][Jenkins-url]
* [![Groovy][Groovy.io]][Groovy-url]
* [![Docker][Docker.io]][Docker-url]
* [![Telegram][Telegram.io]][Telegram-url]
* [![GitHub Packages][GitHubPackages.io]][GitHubPackages-url]

<p align="right">(<a href="#readme-top">back to top</a>)</p>

<!-- GETTING STARTED -->
<a id="getting-started"></a>
# ✅ Getting Started

This repository is not a standalone application. Jenkins loads it as a **Global Trusted Pipeline Library** and exposes every `.groovy` file in `vars/` as a global Pipeline step.

<a id="prerequisites"></a>
### 📋 Prerequisites

- **Jenkins** with the Pipeline and Docker Pipeline plugins installed
- Docker daemon with **BuildKit** support (`DOCKER_BUILDKIT=1`) for Docker build/push steps
- `curl` available on the Jenkins agent for Telegram notifications

<a id="installation"></a>
### 💻 Installation

```bash
# Clone locally to inspect or develop shared Pipeline steps
git clone https://github.com/nlabrazi/jenkins-shared-library.git
cd jenkins-shared-library
```

To register the library in Jenkins, follow the [Jenkins Configuration & Credentials](#configuration) section below.

<a id="repository-structure"></a>
### 📁 Repository Structure

```text
jenkins-shared-library/
├── docs/
│   └── banner.jpg
├── vars/
│   ├── dockerBuildAndPush.groovy
│   ├── dockerBuildWithPackages.groovy
│   ├── notifyTelegram.groovy
│   ├── npmCi.groovy
│   ├── runPlaywrightE2e.groovy
│   ├── securityScan.groovy
│   └── standardNodePipeline.groovy
├── .env.example
├── CHANGELOG.md
├── LICENSE
├── README.md
└── renovate.json
```

<a id="configuration"></a>
### 🧩 Jenkins Configuration & Credentials

#### Registering the Shared Library

In Jenkins:

```text
Manage Jenkins
→ System
→ Global Trusted Pipeline Libraries
```

Configure the library:

```text
Name: nabster-ci
Default version: master
Retrieval method: Modern SCM
SCM: Git
Repository URL: https://github.com/nlabrazi/jenkins-shared-library.git
```

Any `Jenkinsfile` can then load the library with:

```groovy
@Library('nabster-ci') _
```

#### Required Jenkins Credentials

Secrets are stored in Jenkins Credentials and must never be committed to Git (see [`.env.example`](.env.example) for local reference only):

- `telegram-bot-token` (*Secret text*) — Telegram Bot API token
- `telegram-chat-id` (*Secret text*) — Target Telegram chat ID
- `github-packages-publish` (*Secret text*) — GitHub token with `read:packages` & `write:packages` for `@nlabrazi` npm packages and `ghcr.io` container images

<a id="usage"></a>
### ▶️ Usage

#### 1. Full Standard Node/Nuxt Pipeline (`standardNodePipeline`)

For standardized Node/Nuxt repositories following the `check`, `typecheck`, `test`, `build`, and `test:e2e` npm script contract:

```groovy
@Library('nabster-ci') _

standardNodePipeline(
    typecheck: true,
    unitTests: true,
    build: true,
    e2e: true,
    dockerImage: 'myapp',
    dockerTarget: 'prod',
    securityScan: true
)
```

- `image` defaults to `node:26`, so standard apps do not need to repeat it in their `Jenkinsfile`.
- When `e2e: true` (or a config map) is enabled, `standardNodePipeline` runs a dedicated `End-to-end tests` stage via `runPlaywrightE2e`, automatically selecting `mcr.microsoft.com/playwright:v<version>-noble` from `package-lock.json`.

When `dockerImage` is set:
- On pull requests and `staging`, Jenkins builds the Docker image with BuildKit (`id=npmrc`) to validate the `Dockerfile` without pushing.
- On `master` (configurable via `dockerPushBranches`), Jenkins pushes `ghcr.io/nlabrazi/<dockerImage>:sha-<shortSha>` and `:latest` with OCI `org.opencontainers.image.*` labels using an isolated ephemeral `DOCKER_CONFIG`, then deletes the local `:sha-<shortSha>` tag to keep disk usage clean while preserving BuildKit cache.
- When `securityScan: true` (or a config map) is also enabled, `standardNodePipeline` keeps the local `:sha-<shortSha>` tag long enough to run `trivy image` against the freshly built image, then always cleans it up in `post { always }`.

#### 2. Standalone GHCR Build & Push (`dockerBuildAndPush`)

For custom declarative pipelines (multi-container repositories, Python services, or custom E2E stages):

```groovy
stage('Docker build & push') {
    steps {
        dockerBuildAndPush(
            imageName: 'sentinel',
            target: 'prod'
        )
    }
}
```

With GHCR publishing enabled, VPS deployments require zero `.npmrc` or on-host builds:

```bash
docker compose pull && docker compose up -d --remove-orphans
```

#### 3. Granular Helpers in a Custom Declarative Pipeline

```groovy
@Library('nabster-ci') _

pipeline {
    agent {
        docker {
            image 'node:26'
        }
    }

    stages {
        stage('Notify start') {
            steps {
                notifyTelegram('started')
            }
        }

        stage('Install') {
            steps {
                npmCi()
            }
        }

        stage('Check & Test') {
            steps {
                sh 'npm run check'
                sh 'npm test'
                sh 'npm run build'
            }
        }

        stage('Docker build') {
            steps {
                dockerBuildWithPackages(
                    image: 'myapp:ci',
                    target: 'prod'
                )
            }
        }
    }

    post {
        success {
            notifyTelegram('success')
        }
        failure {
            notifyTelegram('failed')
        }
    }
}
```

#### 4. Standalone Security Scanning (`securityScan`)

For custom declarative pipelines (or Python / multi-container repos), invoke `securityScan` directly in a stage:

```groovy
stage('Security scan') {
    steps {
        securityScan(
            trivyImages: [
                'ghcr.io/nlabrazi/myapp-api:sha-a1b2c3d',
                'ghcr.io/nlabrazi/myapp-ui:sha-a1b2c3d',
            ],
            semgrepConfigs: ['p/owasp-top-ten', 'p/python', 'p/dockerfile'],
            failOnSecrets: true,
            failOnFindings: false
        )
    }
}
```

Key design choices:
- **Pinned ephemeral containers**: defaults to `zricethezav/gitleaks:v8.30.1`, `aquasec/trivy:0.77.0`, and `semgrep/semgrep:1.187.0` with telemetry disabled (`--disable-telemetry`, `--metrics=off`) and sequential execution to bound VPS memory usage.
- **Zero noise on Renovate waves**: skips automatically on `renovate/*` branches (`skipOnRenovate: true`), enforces secret-leak protection by default (`failOnSecrets: true`), and keeps CVE/misconfig/SAST findings report-only (`failOnFindings: false`), preserving fast-forward automerge.
- **Least-privilege Docker-out-of-Docker**: Gitleaks scans tracked files via `git archive HEAD` (avoiding `node_modules` / build artifacts) with `--redact`, Trivy persists its DB cache under `${JENKINS_HOME}/caches/trivy` when writable (serialized across concurrent builds with `flock` to avoid BoltDB cache lock timeouts, falling back to `/tmp/trivy-cache`), and `/var/run/docker.sock:ro` is mounted **only** for `trivy image`.
- **Normalized report contract**: archives `.security-reports/*.json` including `.security-reports/security-summary.json` (`schemaVersion: "1.0"`, counts by severity/category, scanner statuses, and SHA-256 fingerprinted `findings[]` without raw secrets or source snippets) so downstream automation (VPS baseline diffs, Sentinel, or Nexus) can consume one stable schema.

#### 5. Standalone Playwright E2E Runner (`runPlaywrightE2e`)

For custom declarative pipelines (e.g., services with a test PostgreSQL container or multi-language repos), invoke `runPlaywrightE2e` directly without hardcoding any Playwright Docker tag:

```groovy
stage('End-to-end tests') {
    steps {
        runPlaywrightE2e(
            workingDir: 'ui',
            dockerArgs: '--network myapp-ci',
            env: [
                NODE_ENV: 'test',
            ],
            command: 'npm run test:e2e',
            archiveReports: true
        )
    }
}
```

Key design choices:
- **Single source of truth**: resolves `@playwright/test` (falling back to `playwright` / `playwright-core`) from `<workingDir>/package-lock.json` and runs `mcr.microsoft.com/playwright:v<version>-noble` automatically.
- **VPS-safe concurrency cap**: enforces a cross-build `flock` slot semaphore (`maxConcurrent: 2` by default, stored under `${JENKINS_HOME}/locks/playwright-e2e`) with non-blocking slot scanning and `9>&-` child isolation so concurrent Renovate waves or multi-repo pushes never saturate VPS CPU/RAM, while kernel FD cleanup guarantees zero stale locks on abort/timeout.
- **Sensible CI defaults & clean workspaces**: always adds `--ipc=host` (unless `--ipc=` is already passed), injects `CI=true` and `HOME=/tmp` (overridable via `env`), enforces a `20`-minute timeout, archives `playwright-report/**` and `test-results/**` on failure by default (`archiveReports: 'onFailure'`), and removes report directories from the workspace afterwards (`cleanupReports: true`) so Docker builds and security scans stay clean.
- **Automatic weekly artifact cleanup**: `standardNodePipeline` configures Jenkins `buildDiscarder(logRotator(artifactDaysToKeepStr: '7', artifactNumToKeepStr: '10'))` by default so archived reports are pruned automatically without extra VPS crons.

<a id="pipeline-steps-reference"></a>
### 📚 Pipeline Steps Reference

| Step | Source | Key Parameters & Behavior |
|---|---|---|
| `standardNodePipeline` | [`vars/standardNodePipeline.groovy`](vars/standardNodePipeline.groovy) | `image` (`node:26`), `dockerArgs`, `workingDir` (`.`), `useGithubPackages` (`true`), `check` (`true`), `typecheck` (`false`), `unitTests` (`true`), `build` (`true`), `e2e` (`false` or Map), `e2eConfig` (`[:]`), `dockerImage`, `dockerTarget`, `dockerDockerfile`, `dockerContext`, `dockerPushBranches` (`['master']`), `dockerUseGithubPackages`, `dockerTagLatest` (`true`), `dockerOwner` (`nlabrazi`), `dockerRegistry` (`ghcr.io`), `dockerRepoName`, `securityScan` (`false` or Map), `securityScanConfig` (`[:]`), `artifactDaysToKeep` (`'7'`), `artifactNumToKeep` (`'10'`). |
| `runPlaywrightE2e` | [`vars/runPlaywrightE2e.groovy`](vars/runPlaywrightE2e.groovy) | `workingDir` (`.`), `image` (auto-resolved from `package-lock.json`), `imageRepository` (`mcr.microsoft.com/playwright`), `imageSuffix` (`noble`), `dockerArgs` (`''`, auto-appends `--ipc=host`), `command` (`npm run test:e2e`), `env` (`[:]`, defaults `CI=true`, `HOME=/tmp`), `timeoutMinutes` (`20`), `maxConcurrent` (`2`, `0` disables `flock` cap), `lockDir` (`${JENKINS_HOME}/locks/playwright-e2e`), `archiveReports` (`'onFailure'`, also accepts `'always'`/`true` or `'never'`/`false`), `reportArtifacts` (`''`), `cleanupReports` (`true`). |
| `securityScan` | [`vars/securityScan.groovy`](vars/securityScan.groovy) | `workingDir` (`.`), `reportDir` (`.security-reports`), `gitleaks` (`true`), `trivy` (`true`), `trivyImage` (`''`), `trivyImages` (`[]`), `semgrep` (`true`), `skipOnRenovate` (`true`), `failOnFindings` (`false`), `failOnSecrets` (`true`), `archiveReports` (`true`), `cleanupReportDir` (`true`), `scannerTimeoutMinutes` (`10`), `gitleaksDockerImage` (`zricethezav/gitleaks:v8.30.1`), `trivyDockerImage` (`aquasec/trivy:0.77.0`), `semgrepDockerImage` (`semgrep/semgrep:1.187.0`), `gitleaksConfig` (`''`), `trivySeverity` (`HIGH,CRITICAL`), `trivyFsScanners` (`vuln,misconfig` when Gitleaks is enabled, else `vuln,misconfig,secret`), `trivyImageScanners` (`vuln,secret`), `trivyIgnoreUnfixed` (`false`), `trivySkipDirs`, `trivyCacheDir`, `dockerSocketGid`, `semgrepConfigs` (`['p/owasp-top-ten', 'p/typescript', 'p/dockerfile']`), `semgrepExcludes`, `semgrepMemoryLimit` (`2g`). Runs pinned containers sequentially, normalizes findings into `security-summary.json` with stable repo-relative/image-normalized SHA-256 fingerprints, prints a console table, archives JSON reports, and cleans up `reportDir` from the workspace afterwards. |
| `dockerBuildAndPush` | [`vars/dockerBuildAndPush.groovy`](vars/dockerBuildAndPush.groovy) | `imageName` *(required)*, `target`, `dockerfile` (`Dockerfile`), `context` (`.`), `owner` (`nlabrazi`), `registry` (`ghcr.io`), `repoName`, `useGithubPackages` (`true`), `pushBranches` (`['master']`), `push` *(override)*, `tagLatest` (`true`), `cleanupLocalShaTag` (`true`), `tags` (`[]`), `buildArgs` (`[:]`), `secretId` (`npmrc`), `credentialsId` / `ghcrCredentialsId` (`github-packages-publish`). Namespaces helper env vars under `NABSTER_DOCKER_*` to prevent collisions with Docker's reserved `DOCKER_CONTEXT` variable and guards optional vars under `set -u`. |
| `dockerBuildWithPackages` | [`vars/dockerBuildWithPackages.groovy`](vars/dockerBuildWithPackages.groovy) | `image` *(required)*, `target`, `dockerfile` (`Dockerfile`), `context` (`.`), `secretId` (`npmrc`), `credentialsId` (`github-packages-publish`), `scope` (`@nlabrazi`), `registryHost` (`npm.pkg.github.com`). Builds locally with BuildKit and ephemeral `umask 077` `.npmrc` secret mount. |
| `npmCi` | [`vars/npmCi.groovy`](vars/npmCi.groovy) | `workingDir` (`.`), `useGithubPackages` (`true`), `credentialsId` (`github-packages-publish`), `scope` (`@nlabrazi`), `registryHost` (`npm.pkg.github.com`). Runs `npm ci` with an ephemeral `NPM_CONFIG_USERCONFIG` file deleted automatically on exit. |
| `notifyTelegram` | [`vars/notifyTelegram.groovy`](vars/notifyTelegram.groovy) | `notifyTelegram(status, details = [:])`. Supports `'started'`, `'success'`, `'failed'`, `'package_published'` (`packageName`, `version`), and `'renovate_pr'` (`prNumber`, `prUrl`). Automatically skips `'started'` and `'success'` on `renovate/*` branches while preserving `'failed'` alerts; fails soft on network errors so CI never breaks because of Telegram. |

<a id="tests"></a>
### 🧪 Validation

Shared library changes can be validated directly on a Jenkins test branch by pinning the library version in a consuming `Jenkinsfile`:

```groovy
@Library('nabster-ci@staging') _
```

Before promoting changes from `staging` to `master`, verify Groovy syntax, shell quoting (`set -euo pipefail`), and compatibility with consuming pipelines.

<p align="right">(<a href="#readme-top">back to top</a>)</p>

<!-- CONTRIBUTING -->
<a id="contributing"></a>
# 🙌 Contributing

Changes to this repository can affect every Jenkins Pipeline loading `nabster-ci`, so keep modifications small, well-documented, and backward-compatible whenever possible.

1. Fork the repository
2. Create a feature branch (`git checkout -b feat/my-feature`)
3. Commit using [Conventional Commits](https://www.conventionalcommits.org/) (`git commit -m "feat: add my feature"`)
4. Validate pipeline steps on a test branch (`@Library('nabster-ci@<branch>') _`)
5. Push your branch (`git push origin feat/my-feature`)
6. Open a Pull Request

See [`CHANGELOG.md`](CHANGELOG.md) for release history.

<p align="right">(<a href="#readme-top">back to top</a>)</p>

<!-- LICENSE -->
<a id="license"></a>
### 📄 License

Distributed under the **MIT License**. See [`LICENSE`](LICENSE) for full terms.

<p align="right">(<a href="#readme-top">back to top</a>)</p>

<!-- CONTACT -->
<a id="contact"></a>
### 📬 Contact

- 💼 [LinkedIn][linkedin-url]
- 📨 [Open an issue][issues-url]
- 🌐 [Portfolio](https://www.nabster.dev/)

<p align="right">(<a href="#readme-top">back to top</a>)</p>

<!-- MARKDOWN LINKS & IMAGES -->
[contributors-shield]: https://img.shields.io/github/contributors/nlabrazi/jenkins-shared-library.svg?style=for-the-badge
[contributors-url]: https://github.com/nlabrazi/jenkins-shared-library/graphs/contributors
[forks-shield]: https://img.shields.io/github/forks/nlabrazi/jenkins-shared-library.svg?style=for-the-badge
[forks-url]: https://github.com/nlabrazi/jenkins-shared-library/network/members
[stars-shield]: https://img.shields.io/github/stars/nlabrazi/jenkins-shared-library.svg?style=for-the-badge
[stars-url]: https://github.com/nlabrazi/jenkins-shared-library/stargazers
[issues-shield]: https://img.shields.io/github/issues/nlabrazi/jenkins-shared-library.svg?style=for-the-badge
[issues-url]: https://github.com/nlabrazi/jenkins-shared-library/issues
[license-shield]: https://img.shields.io/badge/license-MIT-green?style=for-the-badge
[license-url]: LICENSE
[linkedin-shield]: https://img.shields.io/badge/-LinkedIn-black.svg?style=for-the-badge&logo=linkedin&colorB=555
[linkedin-url]: https://www.linkedin.com/in/nabil-labrazi/
[Jenkins.io]: https://img.shields.io/badge/Jenkins-D24939?style=for-the-badge&logo=jenkins&logoColor=white
[Jenkins-url]: https://www.jenkins.io/
[Groovy.io]: https://img.shields.io/badge/Apache%20Groovy-4298B8?style=for-the-badge&logo=apachegroovy&logoColor=white
[Groovy-url]: https://groovy-lang.org/
[Docker.io]: https://img.shields.io/badge/Docker-2496ED?style=for-the-badge&logo=docker&logoColor=white
[Docker-url]: https://www.docker.com/
[Telegram.io]: https://img.shields.io/badge/Telegram-26A5E4?style=for-the-badge&logo=telegram&logoColor=white
[Telegram-url]: https://core.telegram.org/bots/api
[GitHubPackages.io]: https://img.shields.io/badge/GHCR_%26_GitHub_Packages-181717?style=for-the-badge&logo=github&logoColor=white
[GitHubPackages-url]: https://docs.github.com/en/packages

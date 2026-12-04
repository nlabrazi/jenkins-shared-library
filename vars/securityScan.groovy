def call(Map config = [:]) {
  def workingDir = (config.workingDir ?: '.').toString().trim()
  def reportDir = (config.reportDir ?: '.security-reports').toString().trim()

  def runGitleaks = config.containsKey('gitleaks') ? (config.gitleaks as boolean) : true
  def runTrivyFs = config.containsKey('trivy') ? (config.trivy as boolean) : true
  def runSemgrep = config.containsKey('semgrep') ? (config.semgrep as boolean) : true
  def trivyTargetImage = (config.trivyImage ?: '').toString().trim()

  def skipOnRenovate = config.containsKey('skipOnRenovate') ? (config.skipOnRenovate as boolean) : true
  def failOnFindings = config.containsKey('failOnFindings') ? (config.failOnFindings as boolean) : false
  def failOnSecrets = config.containsKey('failOnSecrets') ? (config.failOnSecrets as boolean) : false
  def scannerTimeoutMinutes = config.containsKey('scannerTimeoutMinutes')
    ? (config.scannerTimeoutMinutes as int)
    : 10

  def gitleaksDockerImage = (config.gitleaksDockerImage ?: 'zricethezav/gitleaks:v8.30.1').toString().trim()
  def trivyDockerImage = (config.trivyDockerImage ?: 'aquasec/trivy:0.76.2').toString().trim()
  def semgrepDockerImage = (config.semgrepDockerImage ?: 'semgrep/semgrep:1.187.0').toString().trim()

  def gitleaksConfig = (config.gitleaksConfig ?: '').toString().trim()
  def trivySeverity = (config.trivySeverity ?: 'HIGH,CRITICAL').toString().trim().toUpperCase()
  def trivyFsScanners = (config.trivyFsScanners ?: (runGitleaks ? 'vuln,misconfig' : 'vuln,misconfig,secret')).toString().trim().toLowerCase()
  def trivyImageScanners = (config.trivyImageScanners ?: 'vuln,secret').toString().trim().toLowerCase()
  def trivyIgnoreUnfixed = config.containsKey('trivyIgnoreUnfixed') ? (config.trivyIgnoreUnfixed as boolean) : false
  def trivyCacheDir = (config.trivyCacheDir ?: '').toString().trim()
  def dockerSocketGid = (config.dockerSocketGid ?: '').toString().trim()
  def semgrepMemoryLimit = config.containsKey('semgrepMemoryLimit')
    ? (config.semgrepMemoryLimit ?: '').toString().trim()
    : '2g'

  def defaultSkipDirs = [
    '**/node_modules',
    '**/.venv',
    '**/.nuxt',
    '**/.output',
    '**/dist',
    '**/.cache',
  ]
  def trivySkipDirs = normalizeStringList(config.containsKey('trivySkipDirs') ? config.trivySkipDirs : defaultSkipDirs)
  def reportDirSkipPattern = "**/${reportDir.replaceAll('^\\./', '')}"
  if (!trivySkipDirs.contains(reportDirSkipPattern)) {
    trivySkipDirs.add(reportDirSkipPattern)
  }

  def defaultSemgrepConfigs = ['p/owasp-top-ten', 'p/typescript', 'p/dockerfile']
  def semgrepConfigs = normalizeStringList(config.containsKey('semgrepConfigs') ? config.semgrepConfigs : defaultSemgrepConfigs)

  def defaultSemgrepExcludes = [
    'node_modules',
    '.venv',
    '.nuxt',
    '.output',
    'dist',
    '.cache',
  ]
  def semgrepExcludes = normalizeStringList(config.containsKey('semgrepExcludes') ? config.semgrepExcludes : defaultSemgrepExcludes)
  def cleanReportDir = reportDir.replaceAll('^\\./', '')
  if (!semgrepExcludes.contains(cleanReportDir)) {
    semgrepExcludes.add(cleanReportDir)
  }

  validateRelativePath('workingDir', workingDir, true)
  validateRelativePath('reportDir', reportDir, false)
  if (gitleaksConfig) {
    validateRelativePath('gitleaksConfig', gitleaksConfig, false)
  }
  validateDockerRef('gitleaksDockerImage', gitleaksDockerImage)
  validateDockerRef('trivyDockerImage', trivyDockerImage)
  validateDockerRef('semgrepDockerImage', semgrepDockerImage)
  if (trivyTargetImage) {
    validateDockerRef('trivyImage', trivyTargetImage)
  }
  if (!(trivySeverity ==~ /^[A-Z]+(,[A-Z]+)*$/)) {
    error "securityScan received an invalid trivySeverity: '${trivySeverity}'."
  }
  if (!(trivyFsScanners ==~ /^[a-z]+(,[a-z]+)*$/)) {
    error "securityScan received an invalid trivyFsScanners: '${trivyFsScanners}'."
  }
  if (!(trivyImageScanners ==~ /^[a-z]+(,[a-z]+)*$/)) {
    error "securityScan received an invalid trivyImageScanners: '${trivyImageScanners}'."
  }
  if (dockerSocketGid && !(dockerSocketGid ==~ /^[0-9]+$/)) {
    error "securityScan received an invalid dockerSocketGid: '${dockerSocketGid}'."
  }
  if (semgrepMemoryLimit && !(semgrepMemoryLimit ==~ /^[0-9]+[kmgKMG]?$/)) {
    error "securityScan received an invalid semgrepMemoryLimit: '${semgrepMemoryLimit}'."
  }
  if (scannerTimeoutMinutes <= 0 || scannerTimeoutMinutes > 60) {
    error "securityScan received an invalid scannerTimeoutMinutes: '${scannerTimeoutMinutes}' (expected 1..60)."
  }
  for (def cfg in semgrepConfigs) {
    if (!(cfg ==~ /^[a-zA-Z0-9._\/:-]+$/) || cfg.contains('..')) {
      error "securityScan received an invalid semgrepConfig: '${cfg}'."
    }
  }
  for (def dirPattern in trivySkipDirs) {
    if (!(dirPattern ==~ /^[a-zA-Z0-9._*\/-]+$/) || dirPattern.contains('..')) {
      error "securityScan received an invalid trivySkipDirs entry: '${dirPattern}'."
    }
  }
  for (def excludePattern in semgrepExcludes) {
    if (!(excludePattern ==~ /^[a-zA-Z0-9._*\/-]+$/) || excludePattern.contains('..')) {
      error "securityScan received an invalid semgrepExcludes entry: '${excludePattern}'."
    }
  }

  def branch = (env.BRANCH_NAME ?: 'unknown').toString().trim()
  if (skipOnRenovate && branch.startsWith('renovate/')) {
    echo "⏭️ Security scan skipped on automated branch '${branch}'."
    return [
      skipped: true,
      branch: branch,
      reportDir: reportDir,
      scanners: [:],
    ]
  }

  withEnv(["NABSTER_SEC_REPORT_DIR=${reportDir}"]) {
    sh '''#!/usr/bin/env bash
      set -euo pipefail
      rm -rf "$NABSTER_SEC_REPORT_DIR"
      mkdir -p "$NABSTER_SEC_REPORT_DIR"
    '''
  }

  def effectiveTrivyCacheDir = trivyCacheDir
  if (!effectiveTrivyCacheDir && env.JENKINS_HOME) {
    effectiveTrivyCacheDir = "${env.JENKINS_HOME}/caches/trivy"
  }
  if (effectiveTrivyCacheDir) {
    withEnv(["NABSTER_SEC_TRIVY_CACHE=${effectiveTrivyCacheDir}"]) {
      sh '''#!/usr/bin/env bash
        set -euo pipefail
        mkdir -p "$NABSTER_SEC_TRIVY_CACHE" 2>/dev/null || true
      '''
    }
  }

  def scannerStatuses = [
    gitleaks: runGitleaks ? 'pending' : 'skipped',
    trivyFs: runTrivyFs ? 'pending' : 'skipped',
    trivyImage: trivyTargetImage ? 'pending' : 'skipped',
    semgrep: (runSemgrep && !semgrepConfigs.isEmpty()) ? 'pending' : 'skipped',
  ]

  def reportFiles = [
    gitleaks: "${reportDir}/gitleaks.json",
    trivyFs: "${reportDir}/trivy-fs.json",
    trivyImage: "${reportDir}/trivy-image.json",
    semgrep: "${reportDir}/semgrep.json",
  ]

  if (runGitleaks) {
    scannerStatuses.gitleaks = runGitleaksScan(
      dockerImage: gitleaksDockerImage,
      workingDir: workingDir,
      reportPath: reportFiles.gitleaks,
      configPath: gitleaksConfig,
      timeoutMinutes: scannerTimeoutMinutes,
    )
  }

  if (runTrivyFs) {
    scannerStatuses.trivyFs = runTrivyFsScan(
      dockerImage: trivyDockerImage,
      workingDir: workingDir,
      reportPath: reportFiles.trivyFs,
      scanners: trivyFsScanners,
      severity: trivySeverity,
      skipDirs: trivySkipDirs,
      ignoreUnfixed: trivyIgnoreUnfixed,
      cacheDir: effectiveTrivyCacheDir,
      timeoutMinutes: scannerTimeoutMinutes,
    )
  }

  if (trivyTargetImage) {
    scannerStatuses.trivyImage = runTrivyImageScan(
      dockerImage: trivyDockerImage,
      targetImage: trivyTargetImage,
      reportPath: reportFiles.trivyImage,
      scanners: trivyImageScanners,
      severity: trivySeverity,
      ignoreUnfixed: trivyIgnoreUnfixed,
      cacheDir: effectiveTrivyCacheDir,
      dockerSocketGid: dockerSocketGid,
      timeoutMinutes: scannerTimeoutMinutes,
    )
  }

  if (runSemgrep && !semgrepConfigs.isEmpty()) {
    scannerStatuses.semgrep = runSemgrepScan(
      dockerImage: semgrepDockerImage,
      workingDir: workingDir,
      reportPath: reportFiles.semgrep,
      configs: semgrepConfigs,
      excludes: semgrepExcludes,
      memoryLimit: semgrepMemoryLimit,
      timeoutMinutes: scannerTimeoutMinutes,
    )
  }

  return [
    skipped: false,
    branch: branch,
    reportDir: reportDir,
    reportFiles: reportFiles,
    scanners: scannerStatuses,
    failOnFindings: failOnFindings,
    failOnSecrets: failOnSecrets,
  ]
}

private List<String> normalizeStringList(def raw) {
  def result = []
  if (raw instanceof List) {
    for (def item in raw) {
      def trimmed = item.toString().trim()
      if (trimmed && !result.contains(trimmed)) {
        result.add(trimmed)
      }
    }
  } else if (raw != null) {
    def trimmed = raw.toString().trim()
    if (trimmed) {
      result.add(trimmed)
    }
  }
  return result
}

private void validateRelativePath(String name, String value, boolean allowDot) {
  if (!value) {
    error "securityScan received an empty ${name}."
  }
  if (value.startsWith('/') || value.contains('..')) {
    error "securityScan received an unsafe ${name}: '${value}'."
  }
  if (allowDot && value == '.') {
    return
  }
  if (!(value ==~ /^[a-zA-Z0-9._\/-]+$/)) {
    error "securityScan received an invalid ${name}: '${value}'."
  }
}

private void validateDockerRef(String name, String value) {
  if (!value || !(value ==~ /^[a-zA-Z0-9][a-zA-Z0-9._\/:@-]*$/)) {
    error "securityScan received an invalid ${name}: '${value}'."
  }
}

private String runGitleaksScan(Map opts) {
  try {
    echo "🔐 Running Gitleaks (${opts.dockerImage})..."
    def exitCode = 1
    timeout(time: opts.timeoutMinutes, unit: 'MINUTES') {
      docker.image(opts.dockerImage).inside('--entrypoint=""') {
        withEnv([
          "NABSTER_SEC_WORKDIR=${opts.workingDir}",
          "NABSTER_SEC_REPORT=${opts.reportPath}",
          "NABSTER_SEC_GITLEAKS_CFG=${opts.configPath ?: ''}",
        ]) {
          exitCode = sh(
            script: '''#!/bin/sh
              set -eu

              SRC_DIR="$NABSTER_SEC_WORKDIR"
              TMP_ARCHIVE=""
              TMP_CFG=""
              cleanup() {
                if [ -n "$TMP_ARCHIVE" ]; then
                  rm -rf "$TMP_ARCHIVE"
                fi
                if [ -n "$TMP_CFG" ]; then
                  rm -f "$TMP_CFG"
                fi
              }
              trap cleanup EXIT

              if command -v git >/dev/null 2>&1 && [ -e .git ]; then
                TMP_ARCHIVE="$(mktemp -d /tmp/nabster-gitleaks-src.XXXXXX)"
                if [ "$NABSTER_SEC_WORKDIR" = "." ]; then
                  if git -c safe.directory='*' archive HEAD | tar -x -C "$TMP_ARCHIVE"; then
                    SRC_DIR="$TMP_ARCHIVE"
                  else
                    rm -rf "$TMP_ARCHIVE"
                    TMP_ARCHIVE=""
                  fi
                else
                  if git -c safe.directory='*' archive HEAD -- "$NABSTER_SEC_WORKDIR" | tar -x -C "$TMP_ARCHIVE" && [ -d "$TMP_ARCHIVE/$NABSTER_SEC_WORKDIR" ]; then
                    SRC_DIR="$TMP_ARCHIVE/$NABSTER_SEC_WORKDIR"
                  else
                    rm -rf "$TMP_ARCHIVE"
                    TMP_ARCHIVE=""
                  fi
                fi
              fi

              CFG_PATH="$NABSTER_SEC_GITLEAKS_CFG"
              if [ -z "$CFG_PATH" ] && [ -f ".gitleaks.toml" ]; then
                CFG_PATH=".gitleaks.toml"
              fi

              if [ -z "$CFG_PATH" ] && [ -z "$TMP_ARCHIVE" ]; then
                TMP_CFG="$(mktemp /tmp/nabster-gitleaks-cfg.XXXXXX.toml)"
                cat > "$TMP_CFG" <<'EOF'
title = "Default nabster-ci Gitleaks configuration"

[extend]
useDefault = true

[allowlist]
description = "Exclude generated build and dependency directories"
paths = [
  '(^|/)node_modules/',
  '(^|/)\\.nuxt/',
  '(^|/)\\.output/',
  '(^|/)dist/',
  '(^|/)\\.venv/',
  '(^|/)\\.cache/',
  '(^|/)\\.security-reports/',
]
EOF
                CFG_PATH="$TMP_CFG"
              fi

              set -- detect --source "$SRC_DIR" --no-git --redact --report-format json --report-path "$NABSTER_SEC_REPORT" --exit-code 2
              if [ -n "$CFG_PATH" ]; then
                set -- "$@" --config "$CFG_PATH"
              fi

              gitleaks "$@"
            ''',
            returnStatus: true,
          )
        }
      }
    }

    if (exitCode == 0) {
      return 'ok'
    }
    if (exitCode == 2) {
      return 'findings'
    }
    echo "⚠️ Gitleaks exited unexpectedly with code ${exitCode} (fail-soft)."
    return 'error'
  } catch (Exception err) {
    echo "⚠️ Gitleaks scan failed (fail-soft): ${err.message}"
    return 'error'
  }
}

private String runTrivyFsScan(Map opts) {
  try {
    echo "📦 Running Trivy filesystem scan (${opts.dockerImage}, scanners=${opts.scanners}, severity=${opts.severity})..."
    def exitCode = 1
    timeout(time: opts.timeoutMinutes, unit: 'MINUTES') {
      docker.image(opts.dockerImage).inside('--entrypoint=""') {
        withEnv([
          "NABSTER_SEC_WORKDIR=${opts.workingDir}",
          "NABSTER_SEC_REPORT=${opts.reportPath}",
          "NABSTER_SEC_TRIVY_SCANNERS=${opts.scanners}",
          "NABSTER_SEC_TRIVY_SEVERITY=${opts.severity}",
          "NABSTER_SEC_TRIVY_SKIP_DIRS=${opts.skipDirs.join('\n')}",
          "NABSTER_SEC_TRIVY_IGNORE_UNFIXED=${opts.ignoreUnfixed ? 'true' : 'false'}",
          "NABSTER_SEC_TRIVY_CACHE=${opts.cacheDir ?: ''}",
        ]) {
          exitCode = sh(
            script: '''#!/bin/sh
              set -eu

              CACHE_DIR="/tmp/trivy-cache"
              if [ -n "${NABSTER_SEC_TRIVY_CACHE:-}" ] && mkdir -p "$NABSTER_SEC_TRIVY_CACHE" 2>/dev/null && [ -w "$NABSTER_SEC_TRIVY_CACHE" ]; then
                CACHE_DIR="$NABSTER_SEC_TRIVY_CACHE"
              else
                mkdir -p "$CACHE_DIR"
              fi

              set -- fs \
                --disable-telemetry \
                --skip-version-check \
                --cache-dir "$CACHE_DIR" \
                --scanners "$NABSTER_SEC_TRIVY_SCANNERS" \
                --severity "$NABSTER_SEC_TRIVY_SEVERITY" \
                --format json \
                --output "$NABSTER_SEC_REPORT" \
                --exit-code 0

              if [ "$NABSTER_SEC_TRIVY_IGNORE_UNFIXED" = "true" ]; then
                set -- "$@" --ignore-unfixed
              fi

              if [ -n "${NABSTER_SEC_TRIVY_SKIP_DIRS:-}" ]; then
                OLD_IFS="$IFS"
                IFS='
'
                set -f
                for skip_dir in $NABSTER_SEC_TRIVY_SKIP_DIRS; do
                  if [ -n "$skip_dir" ]; then
                    set -- "$@" --skip-dirs "$skip_dir"
                  fi
                done
                set +f
                IFS="$OLD_IFS"
              fi

              trivy "$@" "$NABSTER_SEC_WORKDIR"
            ''',
            returnStatus: true,
          )
        }
      }
    }

    if (exitCode == 0) {
      return 'ok'
    }
    echo "⚠️ Trivy fs exited with code ${exitCode} (fail-soft)."
    return 'error'
  } catch (Exception err) {
    echo "⚠️ Trivy fs scan failed (fail-soft): ${err.message}"
    return 'error'
  }
}

private String runTrivyImageScan(Map opts) {
  try {
    echo "🐳 Running Trivy image scan on ${opts.targetImage} (${opts.dockerImage}, scanners=${opts.scanners}, severity=${opts.severity})..."
    def sockGid = opts.dockerSocketGid
    if (!sockGid) {
      sockGid = sh(
        script: 'stat -c "%g" /var/run/docker.sock 2>/dev/null || true',
        returnStdout: true,
      ).trim()
    }
    def dockerArgs = '--entrypoint="" -v /var/run/docker.sock:/var/run/docker.sock:ro'
    if (sockGid && (sockGid ==~ /^[0-9]+$/)) {
      dockerArgs = "${dockerArgs} --group-add ${sockGid}"
    }

    def exitCode = 1
    timeout(time: opts.timeoutMinutes, unit: 'MINUTES') {
      docker.image(opts.dockerImage).inside(dockerArgs) {
        withEnv([
          "NABSTER_SEC_TARGET_IMAGE=${opts.targetImage}",
          "NABSTER_SEC_REPORT=${opts.reportPath}",
          "NABSTER_SEC_TRIVY_SCANNERS=${opts.scanners}",
          "NABSTER_SEC_TRIVY_SEVERITY=${opts.severity}",
          "NABSTER_SEC_TRIVY_IGNORE_UNFIXED=${opts.ignoreUnfixed ? 'true' : 'false'}",
          "NABSTER_SEC_TRIVY_CACHE=${opts.cacheDir ?: ''}",
        ]) {
          exitCode = sh(
            script: '''#!/bin/sh
              set -eu

              CACHE_DIR="/tmp/trivy-cache"
              if [ -n "${NABSTER_SEC_TRIVY_CACHE:-}" ] && mkdir -p "$NABSTER_SEC_TRIVY_CACHE" 2>/dev/null && [ -w "$NABSTER_SEC_TRIVY_CACHE" ]; then
                CACHE_DIR="$NABSTER_SEC_TRIVY_CACHE"
              else
                mkdir -p "$CACHE_DIR"
              fi

              set -- image \
                --disable-telemetry \
                --skip-version-check \
                --cache-dir "$CACHE_DIR" \
                --scanners "$NABSTER_SEC_TRIVY_SCANNERS" \
                --severity "$NABSTER_SEC_TRIVY_SEVERITY" \
                --format json \
                --output "$NABSTER_SEC_REPORT" \
                --exit-code 0

              if [ "$NABSTER_SEC_TRIVY_IGNORE_UNFIXED" = "true" ]; then
                set -- "$@" --ignore-unfixed
              fi

              trivy "$@" "$NABSTER_SEC_TARGET_IMAGE"
            ''',
            returnStatus: true,
          )
        }
      }
    }

    if (exitCode == 0) {
      return 'ok'
    }
    echo "⚠️ Trivy image exited with code ${exitCode} (fail-soft)."
    return 'error'
  } catch (Exception err) {
    echo "⚠️ Trivy image scan failed (fail-soft): ${err.message}"
    return 'error'
  }
}

private String runSemgrepScan(Map opts) {
  try {
    echo "🔎 Running Semgrep (${opts.dockerImage}, configs=${opts.configs.join(', ')})..."
    def dockerArgs = '--entrypoint="" -e HOME=/tmp -e SEMGREP_SETTINGS_FILE=/tmp/.semgrep/settings.yml'
    if (opts.memoryLimit) {
      dockerArgs = "${dockerArgs} --memory=${opts.memoryLimit}"
    }

    def exitCode = 1
    timeout(time: opts.timeoutMinutes, unit: 'MINUTES') {
      docker.image(opts.dockerImage).inside(dockerArgs) {
        withEnv([
          "NABSTER_SEC_WORKDIR=${opts.workingDir}",
          "NABSTER_SEC_REPORT=${opts.reportPath}",
          "NABSTER_SEC_SEMGREP_CONFIGS=${opts.configs.join('\n')}",
          "NABSTER_SEC_SEMGREP_EXCLUDES=${opts.excludes.join('\n')}",
        ]) {
          exitCode = sh(
            script: '''#!/bin/sh
              set -eu

              mkdir -p /tmp/.semgrep

              set -- scan \
                --metrics=off \
                --json \
                --output "$NABSTER_SEC_REPORT"

              OLD_IFS="$IFS"
              IFS='
'
              set -f
              for cfg in $NABSTER_SEC_SEMGREP_CONFIGS; do
                if [ -n "$cfg" ]; then
                  set -- "$@" --config "$cfg"
                fi
              done

              if [ -n "${NABSTER_SEC_SEMGREP_EXCLUDES:-}" ]; then
                for excl in $NABSTER_SEC_SEMGREP_EXCLUDES; do
                  if [ -n "$excl" ]; then
                    set -- "$@" --exclude "$excl"
                  fi
                done
              fi
              set +f
              IFS="$OLD_IFS"

              semgrep "$@" "$NABSTER_SEC_WORKDIR"
            ''',
            returnStatus: true,
          )
        }
      }
    }

    if (exitCode == 0) {
      return 'ok'
    }
    echo "⚠️ Semgrep exited with code ${exitCode} (fail-soft)."
    return 'error'
  } catch (Exception err) {
    echo "⚠️ Semgrep scan failed (fail-soft): ${err.message}"
    return 'error'
  }
}

import com.cloudbees.groovy.cps.NonCPS
import groovy.json.JsonOutput
import groovy.json.JsonSlurperClassic
import java.security.MessageDigest

def call(Map config = [:]) {
  def workingDir = ((config.workingDir ?: '.').toString().trim().replaceAll('/+$', '')) ?: '.'
  def reportDir = (config.reportDir ?: '.security-reports').toString().trim().replaceAll('/+$', '')

  def runGitleaks = config.containsKey('gitleaks') ? (config.gitleaks as boolean) : true
  def runTrivyFs = config.containsKey('trivy') ? (config.trivy as boolean) : true
  def runSemgrep = config.containsKey('semgrep') ? (config.semgrep as boolean) : true
  def trivyTargetImages = normalizeStringList(config.containsKey('trivyImages') ? config.trivyImages : [])
  def singleTrivyImage = (config.trivyImage ?: '').toString().trim()
  if (singleTrivyImage && !trivyTargetImages.contains(singleTrivyImage)) {
    trivyTargetImages.add(0, singleTrivyImage)
  }

  def skipOnRenovate = config.containsKey('skipOnRenovate') ? (config.skipOnRenovate as boolean) : true
  def failOnFindings = config.containsKey('failOnFindings') ? (config.failOnFindings as boolean) : false
  def failOnSecrets = config.containsKey('failOnSecrets') ? (config.failOnSecrets as boolean) : false
  def archiveReports = config.containsKey('archiveReports') ? (config.archiveReports as boolean) : true
  def cleanupReportDir = config.containsKey('cleanupReportDir') ? (config.cleanupReportDir as boolean) : true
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
  for (def targetImg in trivyTargetImages) {
    validateDockerRef('trivyImage', targetImg)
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
      summaryFile: "${reportDir}/security-summary.json",
      counts: [total: 0, critical: 0, high: 0, medium: 0, low: 0, secrets: 0, cve: 0, misconfig: 0, sast: 0],
      scanners: [:],
    ]
  }

  def scannerStatuses = [
    gitleaks: runGitleaks ? 'pending' : 'skipped',
    trivyFs: runTrivyFs ? 'pending' : 'skipped',
    trivyImage: !trivyTargetImages.isEmpty() ? 'pending' : 'skipped',
    semgrep: (runSemgrep && !semgrepConfigs.isEmpty()) ? 'pending' : 'skipped',
  ]

  def trivyImageReportFiles = []
  for (int i = 0; i < trivyTargetImages.size(); i++) {
    if (trivyTargetImages.size() == 1) {
      trivyImageReportFiles.add("${reportDir}/trivy-image.json")
    } else {
      def slug = sanitizeImageSlug(trivyTargetImages[i])
      trivyImageReportFiles.add("${reportDir}/trivy-image-${i + 1}-${slug}.json")
    }
  }

  def reportFiles = [
    gitleaks: "${reportDir}/gitleaks.json",
    trivyFs: "${reportDir}/trivy-fs.json",
    trivyImage: trivyImageReportFiles.size() == 1 ? trivyImageReportFiles[0] : "${reportDir}/trivy-image.json",
    trivyImages: trivyImageReportFiles,
    semgrep: "${reportDir}/semgrep.json",
  ]

  def summaryPath = "${reportDir}/security-summary.json"
  def summary = null

  try {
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

    def trivyImageRuns = []
    if (!trivyTargetImages.isEmpty()) {
      def anyImageError = false
      for (int i = 0; i < trivyTargetImages.size(); i++) {
        def targetImg = trivyTargetImages[i]
        def imgReportPath = trivyImageReportFiles[i]
        def imgStatus = runTrivyImageScan(
          dockerImage: trivyDockerImage,
          targetImage: targetImg,
          reportPath: imgReportPath,
          scanners: trivyImageScanners,
          severity: trivySeverity,
          ignoreUnfixed: trivyIgnoreUnfixed,
          cacheDir: effectiveTrivyCacheDir,
          dockerSocketGid: dockerSocketGid,
          timeoutMinutes: scannerTimeoutMinutes,
        )
        if (imgStatus == 'error') {
          anyImageError = true
        }
        trivyImageRuns.add([
          image: targetImg,
          status: imgStatus,
          reportPath: imgReportPath,
        ])
      }
      scannerStatuses.trivyImage = anyImageError ? 'error' : 'ok'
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

    def trivyImageReports = []
    for (def run in trivyImageRuns) {
      trivyImageReports.add([
        image: run.image,
        status: run.status,
        rawText: readReportIfAvailable(run.status, run.reportPath),
      ])
    }

    def rawReports = [
      gitleaks: readReportIfAvailable(scannerStatuses.gitleaks, reportFiles.gitleaks),
      trivyFs: readReportIfAvailable(scannerStatuses.trivyFs, reportFiles.trivyFs),
      trivyImages: trivyImageReports,
      semgrep: readReportIfAvailable(scannerStatuses.semgrep, reportFiles.semgrep),
    ]

    def repo = (env.JOB_NAME?.tokenize('/')?.first() ?: env.JOB_NAME ?: 'unknown').toString().trim()
    def commit = env.GIT_COMMIT
      ? env.GIT_COMMIT.toString().take(7)
      : sh(script: 'git rev-parse --short HEAD 2>/dev/null || echo unknown', returnStdout: true).trim()
    def generatedAt = sh(script: 'date -u +%Y-%m-%dT%H:%M:%SZ', returnStdout: true).trim()
    def buildUrl = (env.BUILD_URL ?: '').toString().trim()

    summary = buildSecuritySummary(
      repo,
      branch,
      commit,
      generatedAt,
      buildUrl,
      scannerStatuses,
      rawReports,
    )

    writeFile(
      file: summaryPath,
      text: serializeSummaryJson(summary),
      encoding: 'UTF-8',
    )

    echo formatSummaryTable(summary, summaryPath, failOnFindings, failOnSecrets)

    if (archiveReports) {
      try {
        archiveArtifacts(
          artifacts: "${reportDir}/*.json",
          allowEmptyArchive: true,
          fingerprint: false,
        )
      } catch (Exception err) {
        echo "⚠️ Failed to archive security reports (fail-soft): ${err.message}"
      }
    }
  } finally {
    if (cleanupReportDir) {
      try {
        withEnv(["NABSTER_SEC_REPORT_DIR=${reportDir}"]) {
          sh '''#!/usr/bin/env bash
            set -euo pipefail
            rm -rf "$NABSTER_SEC_REPORT_DIR"
          '''
        }
      } catch (Exception err) {
        echo "⚠️ Failed to clean up ${reportDir} (fail-soft): ${err.message}"
      }
    }
  }

  if (failOnSecrets && summary.counts.secrets > 0) {
    error "Security scan failed: ${summary.counts.secrets} secret finding(s) detected (failOnSecrets=true). Inspect ${summaryPath}."
  }
  if (failOnFindings && summary.counts.total > 0) {
    error "Security scan failed: ${summary.counts.total} finding(s) detected (failOnFindings=true). Inspect ${summaryPath}."
  }

  return [
    skipped: false,
    branch: branch,
    reportDir: reportDir,
    summaryFile: summaryPath,
    reportFiles: reportFiles,
    counts: summary.counts,
    scanners: summary.scanners,
  ]
}

String verifyReportProduced(String scannerName, String expectedStatus, String reportPath) {
  if (!fileExists(reportPath)) {
    echo "⚠️ ${scannerName} completed without producing ${reportPath} (fail-soft)."
    return 'error'
  }
  return expectedStatus
}

String readReportIfAvailable(String status, String reportPath) {
  if (!(status in ['ok', 'findings'])) {
    return ''
  }
  if (!fileExists(reportPath)) {
    return ''
  }
  return readFile(file: reportPath, encoding: 'UTF-8')
}

List<String> normalizeStringList(def raw) {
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

void validateRelativePath(String name, String value, boolean allowDot) {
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

void validateDockerRef(String name, String value) {
  if (!value || !(value ==~ /^[a-zA-Z0-9][a-zA-Z0-9._\/:@-]*$/)) {
    error "securityScan received an invalid ${name}: '${value}'."
  }
}

String runGitleaksScan(Map opts) {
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

              WORKSPACE_DIR="$(pwd)"
              REPORT_ABS="$WORKSPACE_DIR/$NABSTER_SEC_REPORT"
              SCAN_ROOT="$WORKSPACE_DIR"
              SCAN_TARGET="$NABSTER_SEC_WORKDIR"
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
                    SCAN_ROOT="$TMP_ARCHIVE"
                    SCAN_TARGET="."
                  else
                    rm -rf "$TMP_ARCHIVE"
                    TMP_ARCHIVE=""
                  fi
                else
                  if git -c safe.directory='*' archive HEAD -- "$NABSTER_SEC_WORKDIR" | tar -x -C "$TMP_ARCHIVE" && [ -d "$TMP_ARCHIVE/$NABSTER_SEC_WORKDIR" ]; then
                    SCAN_ROOT="$TMP_ARCHIVE"
                    SCAN_TARGET="$NABSTER_SEC_WORKDIR"
                  else
                    rm -rf "$TMP_ARCHIVE"
                    TMP_ARCHIVE=""
                  fi
                fi
              fi

              CFG_PATH="${NABSTER_SEC_GITLEAKS_CFG:-}"
              if [ -z "$CFG_PATH" ] && [ -f "$WORKSPACE_DIR/.gitleaks.toml" ]; then
                CFG_PATH="$WORKSPACE_DIR/.gitleaks.toml"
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

              CFG_ABS=""
              if [ -n "$CFG_PATH" ]; then
                case "$CFG_PATH" in
                  /*) CFG_ABS="$CFG_PATH" ;;
                  *) CFG_ABS="$WORKSPACE_DIR/$CFG_PATH" ;;
                esac
              fi

              cd "$SCAN_ROOT"

              set -- detect --source "$SCAN_TARGET" --no-git --redact --report-format json --report-path "$REPORT_ABS" --exit-code 42
              if [ -n "$CFG_ABS" ]; then
                set -- "$@" --config "$CFG_ABS"
              fi

              gitleaks "$@"
            ''',
            returnStatus: true,
          )
        }
      }
    }

    if (exitCode == 0) {
      return verifyReportProduced('Gitleaks', 'ok', opts.reportPath)
    }
    if (exitCode == 42) {
      return verifyReportProduced('Gitleaks', 'findings', opts.reportPath)
    }
    echo "⚠️ Gitleaks exited unexpectedly with code ${exitCode} (fail-soft)."
    return 'error'
  } catch (Exception err) {
    echo "⚠️ Gitleaks scan failed (fail-soft): ${err.message}"
    return 'error'
  }
}

String runTrivyFsScan(Map opts) {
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

              LOCK_FILE="$CACHE_DIR/.nabster-trivy.lock"
              if command -v flock >/dev/null 2>&1; then
                exec 9>>"$LOCK_FILE"
                if ! flock -n -x 9; then
                  echo "⏳ Waiting for shared Trivy cache lock ($LOCK_FILE)..."
                  flock -x 9
                fi
              fi

              trivy "$@" "$NABSTER_SEC_WORKDIR"
            ''',
            returnStatus: true,
          )
        }
      }
    }

    if (exitCode == 0) {
      return verifyReportProduced('Trivy fs', 'ok', opts.reportPath)
    }
    echo "⚠️ Trivy fs exited with code ${exitCode} (fail-soft)."
    return 'error'
  } catch (Exception err) {
    echo "⚠️ Trivy fs scan failed (fail-soft): ${err.message}"
    return 'error'
  }
}

String runTrivyImageScan(Map opts) {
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

              LOCK_FILE="$CACHE_DIR/.nabster-trivy.lock"
              if command -v flock >/dev/null 2>&1; then
                exec 9>>"$LOCK_FILE"
                if ! flock -n -x 9; then
                  echo "⏳ Waiting for shared Trivy cache lock ($LOCK_FILE)..."
                  flock -x 9
                fi
              fi

              trivy "$@" "$NABSTER_SEC_TARGET_IMAGE"
            ''',
            returnStatus: true,
          )
        }
      }
    }

    if (exitCode == 0) {
      return verifyReportProduced('Trivy image', 'ok', opts.reportPath)
    }
    echo "⚠️ Trivy image exited with code ${exitCode} (fail-soft)."
    return 'error'
  } catch (Exception err) {
    echo "⚠️ Trivy image scan failed (fail-soft): ${err.message}"
    return 'error'
  }
}

String runSemgrepScan(Map opts) {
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
      return verifyReportProduced('Semgrep', 'ok', opts.reportPath)
    }
    echo "⚠️ Semgrep exited with code ${exitCode} (fail-soft)."
    return 'error'
  } catch (Exception err) {
    echo "⚠️ Semgrep scan failed (fail-soft): ${err.message}"
    return 'error'
  }
}

@NonCPS
Map buildSecuritySummary(
  String repo,
  String branch,
  String commit,
  String generatedAt,
  String buildUrl,
  Map scannerStatuses,
  Map rawReports
) {
  def allFindings = []
  def scannerSummaries = [:]

  def specs = [
    [key: 'gitleaks', source: 'gitleaks', parser: 'gitleaks'],
    [key: 'trivyFs', source: 'trivy-fs', parser: 'trivy'],
    [key: 'trivyImage', source: 'trivy-image', parser: 'trivy'],
    [key: 'semgrep', source: 'semgrep', parser: 'semgrep'],
  ]

  for (def spec in specs) {
    def key = spec.key
    def status = (scannerStatuses[key] ?: 'skipped').toString()
    def parsedFindings = []

    if (key == 'trivyImage' && rawReports.trivyImages instanceof List) {
      def imageReports = rawReports.trivyImages
      if (imageReports.isEmpty()) {
        status = 'skipped'
      } else {
        def hadError = (status == 'error')
        for (def entry in imageReports) {
          def entryStatus = (entry.status ?: 'error').toString()
          def entryText = (entry.rawText ?: '').toString().trim()
          if (entryStatus in ['ok', 'findings']) {
            try {
              if (entryText) {
                parsedFindings.addAll(parseTrivyFindings(repo, spec.source, entryText))
              }
            } catch (Exception ignored) {
              hadError = true
            }
          } else if (entryStatus == 'error') {
            hadError = true
          }
        }
        status = hadError ? 'error' : (parsedFindings.isEmpty() ? 'ok' : 'findings')
      }
    } else if (status in ['ok', 'findings']) {
      def rawText = (rawReports[key] ?: '').toString().trim()
      try {
        if (rawText) {
          if (spec.parser == 'gitleaks') {
            parsedFindings = parseGitleaksFindings(repo, rawText)
          } else if (spec.parser == 'trivy') {
            parsedFindings = parseTrivyFindings(repo, spec.source, rawText)
          } else if (spec.parser == 'semgrep') {
            parsedFindings = parseSemgrepFindings(repo, rawText)
          }
        }
        status = parsedFindings.isEmpty() ? 'ok' : 'findings'
      } catch (Exception ignored) {
        status = 'error'
        parsedFindings = []
      }
    }

    allFindings.addAll(parsedFindings)
    scannerSummaries[key] = buildScannerEntry(status, parsedFindings)
  }

  def severityRank = [CRITICAL: 0, HIGH: 1, MEDIUM: 2, LOW: 3]
  allFindings.sort { a, b ->
    def ra = severityRank.containsKey(a.severity) ? severityRank[a.severity] : 9
    def rb = severityRank.containsKey(b.severity) ? severityRank[b.severity] : 9
    if (ra != rb) {
      return ra <=> rb
    }
    def srcCmp = (a.source ?: '') <=> (b.source ?: '')
    if (srcCmp != 0) {
      return srcCmp
    }
    def locCmp = (a.location ?: '') <=> (b.location ?: '')
    if (locCmp != 0) {
      return locCmp
    }
    return (a.ruleId ?: '') <=> (b.ruleId ?: '')
  }

  def counts = [
    total: allFindings.size(),
    critical: 0,
    high: 0,
    medium: 0,
    low: 0,
    secrets: 0,
    cve: 0,
    misconfig: 0,
    sast: 0,
  ]

  for (def f in allFindings) {
    switch (f.severity) {
      case 'CRITICAL':
        counts.critical++
        break
      case 'HIGH':
        counts.high++
        break
      case 'MEDIUM':
        counts.medium++
        break
      default:
        counts.low++
        break
    }
    switch (f.category) {
      case 'secret':
        counts.secrets++
        break
      case 'cve':
        counts.cve++
        break
      case 'misconfig':
        counts.misconfig++
        break
      case 'sast':
        counts.sast++
        break
    }
  }

  return [
    schemaVersion: '1.0',
    generatedAt: generatedAt,
    repo: repo,
    branch: branch,
    commit: commit,
    buildUrl: buildUrl,
    counts: counts,
    scanners: scannerSummaries,
    findings: allFindings,
  ]
}

@NonCPS
Map buildScannerEntry(String status, List findings) {
  int critical = 0
  int high = 0
  int medium = 0
  int low = 0
  for (def f in findings) {
    switch (f.severity) {
      case 'CRITICAL':
        critical++
        break
      case 'HIGH':
        high++
        break
      case 'MEDIUM':
        medium++
        break
      default:
        low++
        break
    }
  }
  return [
    status: status,
    count: findings.size(),
    critical: critical,
    high: high,
    medium: medium,
    low: low,
  ]
}

@NonCPS
List parseGitleaksFindings(String repo, String rawText) {
  def trimmed = (rawText ?: '').trim()
  if (!trimmed || trimmed == 'null') {
    return []
  }
  def parsed = new JsonSlurperClassic().parseText(trimmed)
  if (!(parsed instanceof List)) {
    return []
  }

  def findings = []
  for (def item in parsed) {
    if (!(item instanceof Map)) {
      continue
    }
    def ruleId = (item.RuleID ?: 'gitleaks-secret').toString().trim()
    def file = (item.File ?: '').toString().trim().replaceAll('^\\./', '')
    def lineSuffix = item.StartLine ? ":${item.StartLine}" : ''
    def location = "${file}${lineSuffix}"
    def title = truncateText((item.Description ?: ruleId).toString(), 200)

    findings.add([
      fingerprint: sha256Hex("gitleaks|${repo}|${ruleId}|${location}"),
      source: 'gitleaks',
      category: 'secret',
      severity: 'CRITICAL',
      ruleId: ruleId,
      location: location,
      title: title,
    ])
  }
  return findings
}

@NonCPS
List parseTrivyFindings(String repo, String source, String rawText) {
  def parsed = new JsonSlurperClassic().parseText(rawText)
  if (!(parsed instanceof Map) || !(parsed.Results instanceof List)) {
    return []
  }

  def artifactName = (parsed.ArtifactName ?: '').toString().trim()
  def stableArtifact = source == 'trivy-image' ? stripEphemeralImageSuffix(artifactName) : ''

  def findings = []
  for (def result in parsed.Results) {
    if (!(result instanceof Map)) {
      continue
    }
    def target = normalizeTrivyTarget(source, artifactName, stableArtifact, (result.Target ?: '').toString().trim())

    if (result.Vulnerabilities instanceof List) {
      for (def v in result.Vulnerabilities) {
        if (!(v instanceof Map)) {
          continue
        }
        def ruleId = (v.VulnerabilityID ?: 'UNKNOWN-CVE').toString().trim()
        def pkg = (v.PkgName ?: '').toString().trim()
        def installedVersion = (v.InstalledVersion ?: '').toString().trim()
        def fixedVersion = (v.FixedVersion ?: '').toString().trim()
        def severity = normalizeSeverity(v.Severity)
        def title = truncateText((v.Title ?: "${pkg} ${ruleId}").toString(), 200)
        def url = (v.PrimaryURL ?: '').toString().trim()

        def entry = [
          fingerprint: sha256Hex("${source}|${repo}|${ruleId}|${pkg}|${target}"),
          source: source,
          category: 'cve',
          severity: severity,
          ruleId: ruleId,
          'package': pkg,
          installedVersion: installedVersion,
          fixedVersion: fixedVersion,
          location: target,
          title: title,
        ]
        if (url) {
          entry.url = url
        }
        findings.add(entry)
      }
    }

    if (result.Misconfigurations instanceof List) {
      for (def m in result.Misconfigurations) {
        if (!(m instanceof Map)) {
          continue
        }
        def mStatus = (m.Status ?: 'FAIL').toString().trim().toUpperCase()
        if (mStatus != 'FAIL') {
          continue
        }
        def ruleId = (m.ID ?: m.AVDID ?: 'TRIVY-MISCONFIG').toString().trim()
        def startLine = (m.CauseMetadata instanceof Map && m.CauseMetadata.StartLine)
          ? ":${m.CauseMetadata.StartLine}"
          : ''
        def location = "${target}${startLine}"
        def severity = normalizeSeverity(m.Severity)
        def title = truncateText((m.Title ?: m.Message ?: ruleId).toString(), 200)
        def resolution = truncateText((m.Resolution ?: '').toString(), 200)
        def url = (m.PrimaryURL ?: '').toString().trim()

        def entry = [
          fingerprint: sha256Hex("${source}|${repo}|${ruleId}|${location}"),
          source: source,
          category: 'misconfig',
          severity: severity,
          ruleId: ruleId,
          location: location,
          title: title,
        ]
        if (resolution) {
          entry.resolution = resolution
        }
        if (url) {
          entry.url = url
        }
        findings.add(entry)
      }
    }

    if (result.Secrets instanceof List) {
      for (def s in result.Secrets) {
        if (!(s instanceof Map)) {
          continue
        }
        def ruleId = (s.RuleID ?: 'trivy-secret').toString().trim()
        def startLine = s.StartLine ? ":${s.StartLine}" : ''
        def location = "${target}${startLine}"
        def severity = normalizeSeverity(s.Severity ?: 'HIGH')
        def title = truncateText((s.Title ?: s.Category ?: ruleId).toString(), 200)

        findings.add([
          fingerprint: sha256Hex("${source}|${repo}|${ruleId}|${location}"),
          source: source,
          category: 'secret',
          severity: severity,
          ruleId: ruleId,
          location: location,
          title: title,
        ])
      }
    }
  }
  return findings
}

@NonCPS
List parseSemgrepFindings(String repo, String rawText) {
  def parsed = new JsonSlurperClassic().parseText(rawText)
  if (!(parsed instanceof Map) || !(parsed.results instanceof List)) {
    return []
  }

  def findings = []
  for (def r in parsed.results) {
    if (!(r instanceof Map)) {
      continue
    }
    def ruleId = (r.check_id ?: 'semgrep-rule').toString().trim()
    def path = (r.path ?: '').toString().trim()
    def startLine = (r.start instanceof Map && r.start.line) ? ":${r.start.line}" : ''
    def location = "${path}${startLine}"
    def extra = (r.extra instanceof Map) ? r.extra : [:]
    def severity = normalizeSeverity(extra.severity ?: 'WARNING')
    def title = truncateText((extra.message ?: ruleId).toString(), 220)
    def owasp = ''
    if (extra.metadata instanceof Map) {
      owasp = extractFirstString(extra.metadata.owasp)
    }

    def entry = [
      fingerprint: sha256Hex("semgrep|${repo}|${ruleId}|${location}"),
      source: 'semgrep',
      category: 'sast',
      severity: severity,
      ruleId: ruleId,
      location: location,
      title: title,
    ]
    if (owasp) {
      entry.owasp = owasp
    }
    findings.add(entry)
  }
  return findings
}

@NonCPS
String sanitizeImageSlug(String imageRef) {
  def withoutDigest = (imageRef ?: '').replaceAll('@sha256:[0-9a-fA-F]+$', '')
  def lastSlash = withoutDigest.lastIndexOf('/')
  def namePart = lastSlash >= 0 ? withoutDigest.substring(lastSlash + 1) : withoutDigest
  def colonIdx = namePart.indexOf(':')
  if (colonIdx >= 0) {
    namePart = namePart.substring(0, colonIdx)
  }
  def slug = namePart.toLowerCase().replaceAll('[^a-z0-9]+', '-').replaceAll('^-+|-+$', '')
  if (!slug) {
    return 'image'
  }
  return slug.length() > 40 ? slug.substring(0, 40) : slug
}

@NonCPS
String stripEphemeralImageSuffix(String imageRef) {
  def clean = (imageRef ?: '').trim()
  clean = clean.replaceAll('@sha256:[0-9a-fA-F]+$', '')
  clean = clean.replaceAll(':sha-[0-9a-fA-F]+$', '')
  return clean
}

@NonCPS
String normalizeTrivyTarget(String source, String artifactName, String stableArtifact, String rawTarget) {
  if (source != 'trivy-image') {
    return rawTarget
  }
  if (artifactName && rawTarget.startsWith(artifactName)) {
    return stableArtifact + rawTarget.substring(artifactName.length())
  }
  if (stableArtifact) {
    return rawTarget ? "${stableArtifact}::${rawTarget}" : stableArtifact
  }
  return rawTarget
}

@NonCPS
String normalizeSeverity(def raw) {
  def sev = (raw ?: '').toString().trim().toUpperCase()
  switch (sev) {
    case 'CRITICAL':
      return 'CRITICAL'
    case 'HIGH':
    case 'ERROR':
      return 'HIGH'
    case 'MEDIUM':
    case 'WARNING':
    case 'MODERATE':
      return 'MEDIUM'
    case 'LOW':
    case 'INFO':
    case 'NOTE':
      return 'LOW'
    default:
      return 'MEDIUM'
  }
}

@NonCPS
String extractFirstString(def value) {
  if (value instanceof List && !value.isEmpty()) {
    return value[0].toString().trim()
  }
  if (value != null) {
    return value.toString().trim()
  }
  return ''
}

@NonCPS
String truncateText(String text, int maxLen) {
  def clean = (text ?: '').replaceAll('\\s+', ' ').trim()
  if (clean.length() <= maxLen) {
    return clean
  }
  return "${clean.substring(0, maxLen - 3)}..."
}

@NonCPS
String sha256Hex(String input) {
  def md = MessageDigest.getInstance('SHA-256')
  byte[] digest = md.digest(input.getBytes('UTF-8'))
  def sb = new StringBuilder(digest.length * 2)
  for (byte b : digest) {
    sb.append(String.format('%02x', b & 0xff))
  }
  return sb.toString()
}

@NonCPS
String serializeSummaryJson(Map summary) {
  return JsonOutput.prettyPrint(JsonOutput.toJson(summary)) + '\n'
}

@NonCPS
String formatSummaryTable(Map summary, String summaryPath, boolean failOnFindings, boolean failOnSecrets) {
  def rows = [
    [label: 'gitleaks', data: summary.scanners.gitleaks],
    [label: 'trivy-fs', data: summary.scanners.trivyFs],
    [label: 'trivy-image', data: summary.scanners.trivyImage],
    [label: 'semgrep', data: summary.scanners.semgrep],
  ]

  def sb = new StringBuilder()
  sb.append("\n🛡️ SECURITY SCAN SUMMARY (${summary.repo} @ ${summary.branch} · ${summary.commit})\n")
  sb.append("┌──────────────┬──────────┬───────┬──────┬──────┬──────┬──────┐\n")
  sb.append("│ Scanner      │ Status   │ Total │ Crit │ High │ Med  │ Low  │\n")
  sb.append("├──────────────┼──────────┼───────┼──────┼──────┼──────┼──────┤\n")
  for (def row in rows) {
    def d = row.data ?: [status: 'skipped', count: 0, critical: 0, high: 0, medium: 0, low: 0]
    sb.append(String.format(
      '│ %-12s │ %-8s │ %5d │ %4d │ %4d │ %4d │ %4d │%n',
      row.label,
      d.status,
      d.count as int,
      d.critical as int,
      d.high as int,
      d.medium as int,
      d.low as int,
    ))
  }
  sb.append("└──────────────┴──────────┴───────┴──────┴──────┴──────┴──────┘\n")
  sb.append("📦 Summary: ${summaryPath} (total=${summary.counts.total}, secrets=${summary.counts.secrets}, cve=${summary.counts.cve}, misconfig=${summary.counts.misconfig}, sast=${summary.counts.sast})\n")
  sb.append("ℹ️ Mode: failOnFindings=${failOnFindings}, failOnSecrets=${failOnSecrets}\n")
  return sb.toString()
}

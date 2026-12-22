import com.cloudbees.groovy.cps.NonCPS
import groovy.json.JsonSlurperClassic

def call(Map config = [:]) {
  def workingDir = ((config.workingDir ?: '.').toString().trim().replaceAll('/+$', '')) ?: '.'
  def explicitImage = (config.image ?: '').toString().trim()
  def imageRepository = (config.imageRepository ?: 'mcr.microsoft.com/playwright').toString().trim()
  def imageSuffix = config.containsKey('imageSuffix')
    ? (config.imageSuffix ?: '').toString().trim()
    : 'noble'
  def dockerArgs = (config.dockerArgs ?: '').toString().trim()
  def command = (config.command ?: 'npm run test:e2e').toString().trim()
  def timeoutMinutes = config.containsKey('timeoutMinutes')
    ? (config.timeoutMinutes as int)
    : 20
  def maxConcurrent = config.containsKey('maxConcurrent')
    ? (config.maxConcurrent as int)
    : 2
  def lockDir = (config.lockDir ?: '').toString().trim().replaceAll('/+$', '')
  def reportArtifacts = (config.reportArtifacts ?: '').toString().trim()
  def archiveMode = resolveArchiveMode(
    config.containsKey('archiveReports'),
    config.archiveReports,
    reportArtifacts != ''
  )
  def cleanupReports = config.containsKey('cleanupReports')
    ? (config.cleanupReports as boolean)
    : true

  validateRelativePath('workingDir', workingDir, true)
  if (!command) {
    error 'runPlaywrightE2e requires a non-empty command.'
  }
  if (dockerArgs.contains('\n') || dockerArgs.contains('\r')) {
    error 'runPlaywrightE2e received invalid multiline dockerArgs.'
  }
  if (timeoutMinutes <= 0 || timeoutMinutes > 120) {
    error "runPlaywrightE2e received an invalid timeoutMinutes: '${timeoutMinutes}' (expected 1..120)."
  }
  if (maxConcurrent < 0 || maxConcurrent > 16) {
    error "runPlaywrightE2e received an invalid maxConcurrent: '${maxConcurrent}' (expected 0..16)."
  }
  if (lockDir) {
    validateAbsolutePath('lockDir', lockDir)
  }

  def effectiveLockDir = lockDir
  if (!effectiveLockDir) {
    def jenkinsHome = (env.JENKINS_HOME ?: '').toString().trim().replaceAll('/+$', '')
    effectiveLockDir = jenkinsHome
      ? "${jenkinsHome}/locks/playwright-e2e"
      : '/tmp/nabster-playwright-e2e-locks'
  }
  validateAbsolutePath('lockDir', effectiveLockDir)

  def playwrightImage = explicitImage
  if (!playwrightImage) {
    def lockfilePath = workingDir == '.' ? 'package-lock.json' : "${workingDir}/package-lock.json"
    if (!fileExists(lockfilePath)) {
      error "runPlaywrightE2e could not find '${lockfilePath}' to resolve the Playwright version."
    }

    def lockfileContent = readFile(file: lockfilePath, encoding: 'UTF-8')
    def playwrightVersion = extractPlaywrightVersion(lockfileContent)
    if (!playwrightVersion) {
      error "runPlaywrightE2e could not resolve @playwright/test (or playwright/playwright-core) version from '${lockfilePath}'."
    }
    if (!(playwrightVersion ==~ /^[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z.-]+)?$/)) {
      error "runPlaywrightE2e resolved an invalid Playwright version '${playwrightVersion}' from '${lockfilePath}'."
    }

    validateDockerRef('imageRepository', imageRepository)
    if (imageSuffix && !(imageSuffix ==~ /^[a-zA-Z0-9._-]+$/)) {
      error "runPlaywrightE2e received an invalid imageSuffix: '${imageSuffix}'."
    }

    def imageTag = imageSuffix ? "v${playwrightVersion}-${imageSuffix}" : "v${playwrightVersion}"
    playwrightImage = "${imageRepository}:${imageTag}"
    echo "🎭 Resolved Playwright ${playwrightVersion} from ${lockfilePath} -> ${playwrightImage}"
  } else {
    echo "🎭 Using explicit Playwright image -> ${playwrightImage}"
  }

  validateDockerRef('image', playwrightImage)

  def effectiveDockerArgs = dockerArgs.contains('--ipc=')
    ? dockerArgs
    : (dockerArgs ? "${dockerArgs} --ipc=host" : '--ipc=host')

  def envList = buildEnvList(config.containsKey('env') ? config.env : [:])
  def artifactPrefix = workingDir == '.' ? '' : "${workingDir}/"
  def effectiveReportArtifacts = reportArtifacts ?: "${artifactPrefix}playwright-report/**, ${artifactPrefix}test-results/**"

  def e2eFailed = false

  try {
    timeout(time: timeoutMinutes, unit: 'MINUTES') {
      docker.image(playwrightImage).inside(effectiveDockerArgs) {
        withEnv(envList) {
          dir(workingDir) {
            withEnv([
              "NABSTER_PW_COMMAND=${command}",
              "NABSTER_PW_MAX_CONCURRENT=${maxConcurrent}",
              "NABSTER_PW_LOCK_DIR=${effectiveLockDir}",
              "NABSTER_PW_CLEANUP_REPORTS=${cleanupReports ? 'true' : 'false'}",
            ]) {
              sh '''#!/usr/bin/env bash
                set -euo pipefail

                PW_CMD="$NABSTER_PW_COMMAND"
                MAX_SLOTS="$NABSTER_PW_MAX_CONCURRENT"
                LOCK_DIR="$NABSTER_PW_LOCK_DIR"
                CLEANUP_REPORTS="$NABSTER_PW_CLEANUP_REPORTS"
                unset NABSTER_PW_COMMAND NABSTER_PW_MAX_CONCURRENT NABSTER_PW_LOCK_DIR NABSTER_PW_CLEANUP_REPORTS

                if [ "$CLEANUP_REPORTS" = "true" ]; then
                  rm -rf playwright-report test-results
                fi

                if [ "$MAX_SLOTS" -gt 0 ]; then
                  if command -v flock >/dev/null 2>&1; then
                    if ! mkdir -p "$LOCK_DIR" 2>/dev/null || [ ! -w "$LOCK_DIR" ]; then
                      LOCK_DIR="/tmp/nabster-playwright-e2e-locks"
                      mkdir -p "$LOCK_DIR"
                    fi

                    SLOT_ACQUIRED=""
                    WAIT_START="$(date +%s)"
                    LAST_LOG="$WAIT_START"
                    WAITED=0

                    cleanup_lock() {
                      exec 9>&- 2>/dev/null || true
                    }
                    trap cleanup_lock EXIT

                    while [ -z "$SLOT_ACQUIRED" ]; do
                      for slot in $(seq 1 "$MAX_SLOTS"); do
                        lock_file="${LOCK_DIR}/slot-${slot}.lock"
                        exec 9>>"$lock_file"
                        if flock -n -x 9; then
                          SLOT_ACQUIRED="$slot"
                          break
                        fi
                        exec 9>&-
                      done

                      if [ -z "$SLOT_ACQUIRED" ]; then
                        now="$(date +%s)"
                        elapsed=$((now - WAIT_START))
                        if [ "$WAITED" -eq 0 ]; then
                          echo "⏳ Waiting for Playwright E2E slot (max ${MAX_SLOTS} concurrent, dir=${LOCK_DIR})..."
                          WAITED=1
                          LAST_LOG="$now"
                        elif [ $((now - LAST_LOG)) -ge 60 ]; then
                          echo "⏳ Still waiting for Playwright E2E slot (${elapsed}s elapsed, max ${MAX_SLOTS} concurrent)..."
                          LAST_LOG="$now"
                        fi
                        sleep 2
                      fi
                    done

                    if [ "$WAITED" -eq 1 ]; then
                      elapsed=$(($(date +%s) - WAIT_START))
                      echo "🔒 Acquired Playwright E2E slot ${SLOT_ACQUIRED}/${MAX_SLOTS} after ${elapsed}s (${LOCK_DIR}/slot-${SLOT_ACQUIRED}.lock)"
                    else
                      echo "🔒 Acquired Playwright E2E slot ${SLOT_ACQUIRED}/${MAX_SLOTS} (${LOCK_DIR}/slot-${SLOT_ACQUIRED}.lock)"
                    fi

                    rc=0
                    bash -e -c "$PW_CMD" 9>&- || rc=$?
                    exit "$rc"
                  else
                    echo "⚠️ flock not available in container; running Playwright E2E without concurrency lock."
                  fi
                fi

                bash -e -c "$PW_CMD"
              '''
            }
          }
        }
      }
    }
  } catch (Throwable err) {
    e2eFailed = true
    throw err
  } finally {
    def shouldArchiveNow = (archiveMode == 'always') || (archiveMode == 'onFailure' && e2eFailed)
    if (shouldArchiveNow) {
      try {
        archiveArtifacts artifacts: effectiveReportArtifacts, allowEmptyArchive: true
      } catch (Exception archiveErr) {
        echo "⚠️ Failed to archive Playwright reports (fail-soft): ${archiveErr.message}"
      }
    }
    if (cleanupReports) {
      try {
        dir(workingDir) {
          sh '''#!/usr/bin/env bash
            set -euo pipefail
            rm -rf playwright-report test-results
          '''
        }
      } catch (Exception cleanupErr) {
        echo "⚠️ Failed to clean up Playwright report directories (fail-soft): ${cleanupErr.message}"
      }
    }
  }
}

String resolveArchiveMode(boolean hasArchiveReports, Object rawValue, boolean hasCustomArtifacts) {
  if (!hasArchiveReports) {
    return hasCustomArtifacts ? 'always' : 'onFailure'
  }
  if (rawValue instanceof Boolean) {
    return rawValue ? 'always' : 'never'
  }
  def normalized = (rawValue ?: '').toString().trim().toLowerCase()
  switch (normalized) {
    case 'always':
    case 'true':
      return 'always'
    case 'onfailure':
    case 'on-failure':
    case 'failure':
      return 'onFailure'
    case 'never':
    case 'false':
      return 'never'
    default:
      error "runPlaywrightE2e received an invalid archiveReports value: '${rawValue}' (expected 'onFailure', 'always'/'true', or 'never'/'false')."
  }
}

void validateAbsolutePath(String name, String value) {
  if (!value || !value.startsWith('/') || value.contains('..') || !(value ==~ /^\/[a-zA-Z0-9._\/-]+$/)) {
    error "runPlaywrightE2e received an unsafe ${name}: '${value}'."
  }
}

void validateRelativePath(String name, String value, boolean allowDot) {
  if (!value) {
    error "runPlaywrightE2e received an empty ${name}."
  }
  if (value == '.' && allowDot) {
    return
  }
  if (value.startsWith('/') || value.contains('..') || !(value ==~ /^[a-zA-Z0-9._\/-]+$/)) {
    error "runPlaywrightE2e received an unsafe ${name}: '${value}'."
  }
}

void validateDockerRef(String name, String value) {
  if (!value || !(value ==~ /^[a-zA-Z0-9][a-zA-Z0-9._\/:@-]*$/)) {
    error "runPlaywrightE2e received an invalid ${name}: '${value}'."
  }
}

@NonCPS
String extractPlaywrightVersion(String lockfileContent) {
  if (!lockfileContent) {
    return ''
  }

  def parsed = new JsonSlurperClassic().parseText(lockfileContent)
  if (!(parsed instanceof Map)) {
    return ''
  }

  def packages = parsed.get('packages')
  if (packages instanceof Map) {
    def directKeys = [
      'node_modules/@playwright/test',
      'node_modules/playwright',
      'node_modules/playwright-core',
    ]
    for (def key in directKeys) {
      def entry = packages.get(key)
      if (entry instanceof Map) {
        def ver = entry.get('version')?.toString()?.trim()
        if (ver) {
          return ver
        }
      }
    }

    for (def entry in packages.entrySet()) {
      def key = entry.key?.toString() ?: ''
      if (
        key.endsWith('/node_modules/@playwright/test') ||
        key.endsWith('/node_modules/playwright') ||
        key.endsWith('/node_modules/playwright-core')
      ) {
        def val = entry.value
        if (val instanceof Map) {
          def ver = val.get('version')?.toString()?.trim()
          if (ver) {
            return ver
          }
        }
      }
    }
  }

  def dependencies = parsed.get('dependencies')
  if (dependencies instanceof Map) {
    for (def name in ['@playwright/test', 'playwright', 'playwright-core']) {
      def entry = dependencies.get(name)
      if (entry instanceof Map) {
        def ver = entry.get('version')?.toString()?.trim()
        if (ver) {
          return ver
        }
      }
    }
  }

  return ''
}

@NonCPS
List<String> buildEnvList(Object customEnv) {
  def merged = new LinkedHashMap<String, String>()
  merged.put('CI', 'true')
  merged.put('HOME', '/tmp')

  if (customEnv instanceof Map) {
    for (def entry in ((Map) customEnv).entrySet()) {
      def key = entry.key?.toString()?.trim()
      if (!key) {
        continue
      }
      if (!(key ==~ /^[A-Za-z_][A-Za-z0-9_]*$/)) {
        throw new IllegalArgumentException("runPlaywrightE2e received an invalid environment variable name: '${key}'.")
      }
      merged.put(key, entry.value == null ? '' : entry.value.toString())
    }
  } else if (customEnv instanceof Collection) {
    for (def item in customEnv) {
      def raw = item?.toString()
      if (!raw) {
        continue
      }
      def idx = raw.indexOf('=')
      if (idx <= 0) {
        throw new IllegalArgumentException("runPlaywrightE2e received an invalid environment entry (expected KEY=VALUE): '${raw}'.")
      }
      def key = raw.substring(0, idx).trim()
      if (!(key ==~ /^[A-Za-z_][A-Za-z0-9_]*$/)) {
        throw new IllegalArgumentException("runPlaywrightE2e received an invalid environment variable name: '${key}'.")
      }
      merged.put(key, raw.substring(idx + 1))
    }
  } else if (customEnv != null) {
    throw new IllegalArgumentException('runPlaywrightE2e expected env to be a Map or List of KEY=VALUE strings.')
  }

  def result = new ArrayList<String>()
  for (def entry in merged.entrySet()) {
    result.add("${entry.key}=${entry.value}".toString())
  }
  return result
}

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
  def archiveReports = config.containsKey('archiveReports')
    ? (config.archiveReports as boolean)
    : false
  def reportArtifacts = (config.reportArtifacts ?: '').toString().trim()
  def shouldArchive = archiveReports || (reportArtifacts != '')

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

  try {
    timeout(time: timeoutMinutes, unit: 'MINUTES') {
      docker.image(playwrightImage).inside(effectiveDockerArgs) {
        withEnv(envList) {
          dir(workingDir) {
            sh command
          }
        }
      }
    }
  } finally {
    if (shouldArchive) {
      archiveArtifacts artifacts: effectiveReportArtifacts, allowEmptyArchive: true
    }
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

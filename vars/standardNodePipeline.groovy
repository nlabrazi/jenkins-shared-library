def call(Map config = [:]) {
  def nodeImage = config.image ?: 'node:26'
  def nodeArgs = config.dockerArgs ?: ''
  def workingDir = config.workingDir ?: '.'
  def useGithubPackages = config.containsKey('useGithubPackages') ? config.useGithubPackages : true
  def runCheck = config.containsKey('check') ? config.check : true
  def runTypecheck = config.containsKey('typecheck') ? config.typecheck : false
  def runUnitTests = config.containsKey('unitTests') ? config.unitTests : true
  def runBuild = config.containsKey('build') ? config.build : true
  def runE2e = false
  def e2eConfig = [:]
  if (config.e2e instanceof Map) {
    runE2e = true
    e2eConfig = new LinkedHashMap(config.e2e)
  } else if (config.containsKey('e2e')) {
    runE2e = (config.e2e as boolean)
  }
  if (config.e2eConfig instanceof Map) {
    e2eConfig.putAll(config.e2eConfig)
  }

  def dockerImage = (config.dockerImage ?: '').toString().trim()
  def dockerTarget = (config.dockerTarget ?: '').toString().trim()
  def dockerDockerfile = (config.dockerDockerfile ?: 'Dockerfile').toString().trim()
  def dockerContext = (config.dockerContext ?: '.').toString().trim()
  def dockerPushBranches = config.dockerPushBranches ?: ['master']
  def dockerUseGithubPackages = config.containsKey('dockerUseGithubPackages')
    ? config.dockerUseGithubPackages
    : useGithubPackages
  def dockerTagLatest = config.containsKey('dockerTagLatest') ? config.dockerTagLatest : true
  def dockerOwner = config.dockerOwner ?: 'nlabrazi'
  def dockerRegistry = config.dockerRegistry ?: 'ghcr.io'
  def dockerRepoName = config.dockerRepoName ?: ''

  def runSecurityScan = false
  def securityScanConfig = [:]
  if (config.securityScan instanceof Map) {
    runSecurityScan = true
    securityScanConfig = new LinkedHashMap(config.securityScan)
  } else if (config.containsKey('securityScan')) {
    runSecurityScan = (config.securityScan as boolean)
  }
  if (config.securityScanConfig instanceof Map) {
    securityScanConfig.putAll(config.securityScanConfig)
  }

  def securityReportDir = (securityScanConfig.reportDir ?: '.security-reports').toString().trim().replaceAll('/+$', '')
  if (runSecurityScan) {
    if (!securityReportDir || securityReportDir.startsWith('/') || securityReportDir.contains('..') || !(securityReportDir ==~ /^[a-zA-Z0-9._\/-]+$/)) {
      error "standardNodePipeline received an unsafe securityScanConfig.reportDir: '${securityReportDir}'."
    }
  }

  def artifactDaysToKeep = config.containsKey('artifactDaysToKeep')
    ? (config.artifactDaysToKeep == null ? '' : config.artifactDaysToKeep.toString().trim())
    : '7'
  def artifactNumToKeep = config.containsKey('artifactNumToKeep')
    ? (config.artifactNumToKeep == null ? '' : config.artifactNumToKeep.toString().trim())
    : '10'
  if (artifactDaysToKeep && !(artifactDaysToKeep ==~ /^[1-9][0-9]*$/)) {
    error "standardNodePipeline received an invalid artifactDaysToKeep: '${artifactDaysToKeep}'."
  }
  if (artifactNumToKeep && !(artifactNumToKeep ==~ /^[1-9][0-9]*$/)) {
    error "standardNodePipeline received an invalid artifactNumToKeep: '${artifactNumToKeep}'."
  }

  def builtDockerShaTag = ''

  pipeline {
    agent any

    options {
      timestamps()
      disableConcurrentBuilds()
      buildDiscarder(logRotator(
        artifactDaysToKeepStr: artifactDaysToKeep,
        artifactNumToKeepStr: artifactNumToKeep
      ))
    }

    stages {
      stage('Notify start') {
        steps {
          notifyTelegram('started')
          script {
            if (runSecurityScan) {
              withEnv(["NABSTER_SEC_REPORT_DIR=${securityReportDir}"]) {
                sh '''#!/usr/bin/env bash
                  set -euo pipefail
                  rm -rf "$NABSTER_SEC_REPORT_DIR"
                '''
              }
            }
          }
        }
      }

      stage('Node CI') {
        agent {
          docker {
            image nodeImage
            args nodeArgs
            reuseNode true
          }
        }

        stages {
          stage('Install') {
            steps {
              npmCi(
                workingDir: workingDir,
                useGithubPackages: useGithubPackages
              )
            }
          }

          stage('Check') {
            when {
              expression { return runCheck }
            }
            steps {
              dir(workingDir) {
                sh 'npm run check'
              }
            }
          }

          stage('Typecheck') {
            when {
              expression { return runTypecheck }
            }
            steps {
              dir(workingDir) {
                sh 'npm run typecheck'
              }
            }
          }

          stage('Unit tests') {
            when {
              expression { return runUnitTests }
            }
            steps {
              dir(workingDir) {
                sh 'npm test'
              }
            }
          }

          stage('Build') {
            when {
              expression { return runBuild }
            }
            steps {
              dir(workingDir) {
                sh 'npm run build'
              }
            }
          }
        }
      }

      stage('End-to-end tests') {
        when {
          expression { return runE2e }
        }
        steps {
          script {
            def e2eOpts = new LinkedHashMap(e2eConfig)
            if (!e2eOpts.containsKey('workingDir')) {
              e2eOpts.workingDir = workingDir
            }
            runPlaywrightE2e(e2eOpts)
          }
        }
      }

      stage('Docker build & push') {
        when {
          expression { return dockerImage != '' }
        }
        steps {
          script {
            def dockerOpts = [
              imageName: dockerImage,
              owner: dockerOwner,
              registry: dockerRegistry,
              target: dockerTarget,
              dockerfile: dockerDockerfile,
              context: dockerContext,
              useGithubPackages: dockerUseGithubPackages,
              pushBranches: dockerPushBranches,
              tagLatest: dockerTagLatest,
              cleanupLocalShaTag: !runSecurityScan,
            ]
            if (dockerRepoName) {
              dockerOpts.repoName = dockerRepoName
            }
            def dockerResult = dockerBuildAndPush(dockerOpts)
            if (runSecurityScan && dockerResult?.shaTag) {
              builtDockerShaTag = dockerResult.shaTag.toString().trim()
            }
          }
        }
      }

      stage('Security scan') {
        when {
          expression { return runSecurityScan }
        }
        steps {
          script {
            def scanOpts = new LinkedHashMap(securityScanConfig)
            if (!scanOpts.containsKey('trivyImage') && !scanOpts.containsKey('trivyImages') && builtDockerShaTag) {
              scanOpts.trivyImage = builtDockerShaTag
            }
            securityScan(scanOpts)
          }
        }
      }
    }

    post {
      always {
        script {
          if (builtDockerShaTag) {
            withEnv(["NABSTER_DOCKER_CLEANUP_TAG=${builtDockerShaTag}"]) {
              sh '''#!/usr/bin/env bash
                set -euo pipefail
                echo "🧹 Removing local tag ${NABSTER_DOCKER_CLEANUP_TAG} (BuildKit cache preserved)..."
                docker rmi "${NABSTER_DOCKER_CLEANUP_TAG}" >/dev/null 2>&1 || true
              '''
            }
          }
        }
      }

      success {
        notifyTelegram('success')
      }

      failure {
        notifyTelegram('failed')
      }
    }
  }
}

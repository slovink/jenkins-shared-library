// vars/terratestPipeline.groovy - shared library "slovink-terratest"
// One pipeline definition for every terraform-google-* module (plan Section 11).
//
// Module Jenkinsfile:
//   @Library('slovink-terratest@v1') _
//   terratestPipeline(
//       testProject          : 'slovink-terratest-int',
//       integrationTimeoutMin: 90,
//       lockLabel            : 'gcp-terratest-slot',
//   )
//
// Stages: Static checks -> Unit (plan only) -> Integration (real apply) -> E2E (real apply).
// Each stage runs a Makefile target in the module repo: static, unit, integration, e2e.
// The E2E stage runs only when the repo has a test/e2e/ directory.
//
// Jenkins runs on GKE, so stages run in the "terratest" Kubernetes pod template (defined in the
// Jenkins Helm values) instead of a docker agent. Override with podTemplate: '<name>'.
def call(Map cfg = [:]) {
    def project     = cfg.testProject ?: 'slovink-terratest-int'
    def itTimeout   = (cfg.integrationTimeoutMin ?: 90) as Integer
    def e2eTimeout  = (cfg.e2eTimeoutMin ?: itTimeout) as Integer
    def lockLabel   = cfg.lockLabel ?: 'gcp-terratest-slot'
    def agentTpl    = cfg.podTemplate ?: 'terratest'
    def slackChan   = cfg.slackChannel ?: '#infra-ci'
    // External full-stack E2E job triggered after a release-tag build. Off unless set.
    def e2eJob      = cfg.e2eJob ?: ''
    def unitCred    = cfg.containsKey('unitCredentialsId') ? cfg.unitCredentialsId : 'gcp-terratest-readonly'
    def itCred      = cfg.containsKey('integrationCredentialsId') ? cfg.integrationCredentialsId : 'gcp-terratest-int'

    pipeline {
        agent {
            kubernetes {
                inheritFrom agentTpl
                defaultContainer 'terratest'
            }
        }

        parameters {
            choice(name: 'SUITE', choices: ['auto', 'unit', 'integration', 'e2e', 'all'],
                   description: 'auto = static + unit on branches; + integration on PRs, main, tags and nightly; + e2e on tags and nightly. unit/integration/e2e = only that test stage now. all = every stage now.')
            string(name: 'TEST_CASE', defaultValue: '',
                   description: 'Run only the Go tests matching this name (passed to go test -run), e.g. TestNetworkIntegration')
            booleanParam(name: 'SKIP_TEARDOWN', defaultValue: false,
                   description: 'Keep the deployed infrastructure after the run to inspect it (terratest-janitor deletes it after 6h)')
        }

        // Nightly full run (integration + e2e) on main only
        triggers { cron(env.BRANCH_NAME == 'main' ? 'H 2 * * *' : '') }

        options {
            timestamps()
            ansiColor('xterm')
            // > go -timeout of both apply stages so deferred destroys can finish
            timeout(time: itTimeout + e2eTimeout + 30, unit: 'MINUTES')
            disableConcurrentBuilds()                        // never abort a run mid-apply
            buildDiscarder(logRotator(numToKeepStr: '30'))
        }

        environment {
            GOOGLE_CLOUD_PROJECT = "${project}"
            TF_IN_AUTOMATION     = 'true'
            TF_INPUT             = '0'
            TF_PLUGIN_CACHE_DIR  = '/cache/terraform-plugins'
            GOMODCACHE           = '/cache/go-mod'
            GOFLAGS              = '-mod=mod'
        }

        stages {
            stage('Prepare') {
                steps { sh 'mkdir -p "$TF_PLUGIN_CACHE_DIR" "$GOMODCACHE" reports' }
            }

            stage('Static checks') {
                steps { sh 'make static' }
            }

            stage('Unit (plan only)') {
                when { expression { suite() in ['auto', 'unit', 'all'] } }
                steps {
                    withGcp(unitCred) {
                        withEnv(["TEST_CASE=${params.TEST_CASE ?: ''}"]) {
                            sh 'make unit'
                        }
                    }
                }
            }

            stage('Integration (real apply)') {
                when { expression { shouldRunIntegration() } }
                steps {
                    // `resource: null` is required: the Declarative validator treats LockStep's
                    // constructor arg `resource` as mandatory even when locking by label.
                    lock(resource: null, label: lockLabel, quantity: 1) {
                        withGcp(itCred) {
                            withEnv(applyTestEnv(itTimeout)) {
                                sh 'make integration'
                            }
                        }
                    }
                }
            }

            stage('E2E (real apply)') {
                when { expression { shouldRunE2E() } }
                steps {
                    lock(resource: null, label: lockLabel, quantity: 1) {
                        withGcp(itCred) {
                            withEnv(applyTestEnv(e2eTimeout)) {
                                sh 'make e2e'
                            }
                        }
                    }
                }
            }
        }

        post {
            always {
                junit allowEmptyResults: true, testResults: 'reports/*.xml'
                archiveArtifacts allowEmptyArchive: true, artifacts: 'reports/**'
            }
            success {
                script {
                    // Upstream release -> run the external full-stack E2E job at the new tag (Section 12).
                    if (env.TAG_NAME && e2eJob) {
                        try {
                            build job: e2eJob, wait: false, propagate: false,
                                  parameters: [string(name: 'UPSTREAM_MODULE', value: env.JOB_NAME.tokenize('/')[1]),
                                               string(name: 'UPSTREAM_REF',    value: env.TAG_NAME)]
                        } catch (err) {
                            echo "E2E trigger skipped: ${err.message}"
                        }
                    }
                }
            }
            failure {
                script {
                    if (env.BRANCH_NAME == 'main' || isTimerBuild()) {
                        notifySlack(slackChan, 'danger',
                            "Terratest FAILED: ${env.JOB_NAME} #${env.BUILD_NUMBER} (${env.BUILD_URL})")
                    }
                }
            }
            cleanup { cleanWs() }
        }
    }
}

// params are empty on the very first build of a new branch, so default to 'auto'.
def suite() {
    return params.SUITE ?: 'auto'
}

def isTimerBuild() {
    return !currentBuild.getBuildCauses('hudson.triggers.TimerTrigger$TimerTriggerCause').isEmpty()
}

// Environment for the stages that apply real infrastructure.
// Terratest skips a stage when SKIP_<stage name> is set to ANY value (even "false"), and the
// name is case-sensitive, so export SKIP_teardown only when it is wanted.
// Setting any SKIP_* var also makes Terratest run in the repo folder instead of a temp copy.
def applyTestEnv(Integer timeoutMin) {
    def e = ["TEST_CASE=${params.TEST_CASE ?: ''}", "IT_TIMEOUT=${timeoutMin}m"]
    if (params.SKIP_TEARDOWN) {
        e << 'SKIP_teardown=true'
    }
    return e.collect { it.toString() }
}

// Run integration (real apply) on:
//   - every pull request (full test before merge)
//   - main, release tags and the nightly timer
//   - any branch when asked: SUITE=integration|all, or a commit message containing [integration]
// Plain branch pushes run static + unit only; SUITE=unit|e2e skips integration.
def shouldRunIntegration() {
    def s = suite()
    if (s in ['integration', 'all']) return true
    if (s in ['unit', 'e2e']) return false
    if (env.CHANGE_ID) return true                      // pull request
    if (env.BRANCH_NAME == 'main' || env.TAG_NAME) return true
    if (isTimerBuild()) return true
    return sh(script: 'git log -1 --pretty=%B', returnStdout: true).contains('[integration]')
}

// Run E2E (module composed with its upstream/downstream modules) when the repo has test/e2e/ and:
//   - release tags and the nightly timer
//   - any branch when asked: SUITE=e2e|all, or a commit message containing [e2e]
// PRs and main pushes skip it: it is the slowest stage.
def shouldRunE2E() {
    if (!fileExists('test/e2e')) {
        echo 'No test/e2e directory in this repo: skipping E2E.'
        return false
    }
    def s = suite()
    if (s in ['e2e', 'all']) return true
    if (s in ['unit', 'integration']) return false
    if (env.TAG_NAME) return true
    if (isTimerBuild()) return true
    return sh(script: 'git log -1 --pretty=%B', returnStdout: true).contains('[e2e]')
}

// Authenticate terraform + gcloud. Preferred: Workload Identity on the agent pod
// (GCP_USE_ATTACHED_SA=true) - nothing is injected. Fallback: secret-file credential.
def withGcp(String credId, Closure body) {
    if (!credId || env.GCP_USE_ATTACHED_SA == 'true') { body(); return }
    withCredentials([file(credentialsId: credId, variable: 'GOOGLE_APPLICATION_CREDENTIALS')]) {
        sh 'gcloud auth activate-service-account --key-file="$GOOGLE_APPLICATION_CREDENTIALS" --quiet'
        body()
    }
}

def notifySlack(String channel, String color, String message) {
    try {
        slackSend channel: channel, color: color, message: message
    } catch (err) {
        echo "Slack notification failed: ${err.message}"
    }
}

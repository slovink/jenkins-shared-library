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
// Jenkins runs on GKE, so stages run in the "terratest" Kubernetes pod template (defined in the
// Jenkins Helm values) instead of a docker agent. Override with podTemplate: '<name>'.
def call(Map cfg = [:]) {
    def project     = cfg.testProject ?: 'slovink-terratest-int'
    def itTimeout   = (cfg.integrationTimeoutMin ?: 90) as Integer
    def lockLabel   = cfg.lockLabel ?: 'gcp-terratest-slot'
    def agentTpl    = cfg.podTemplate ?: 'terratest'
    def slackChan   = cfg.slackChannel ?: '#infra-ci'
    def e2eJob      = cfg.e2eJob ?: 'slovink/terraform-google-e2e/main'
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
            choice(name: 'SUITE', choices: ['auto', 'unit', 'integration', 'all'],
                   description: 'auto = static + unit on branches; full test (integration) on PRs, main, tags and nightly. integration/all = full test on this branch now.')
            string(name: 'TEST_CASE', defaultValue: '',
                   description: 'Run only this integration case from test.yml (by name)')
            booleanParam(name: 'SKIP_TEARDOWN', defaultValue: false,
                   description: 'Keep the deployed infrastructure after the run to inspect it (terratest-janitor deletes it after 6h)')
        }

        // Nightly full integration run on main only
        triggers { cron(env.BRANCH_NAME == 'main' ? 'H 2 * * *' : '') }

        options {
            timestamps()
            ansiColor('xterm')
            timeout(time: itTimeout + 30, unit: 'MINUTES')   // > go -timeout so deferred destroys can finish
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
                        sh 'make unit'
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
                            withEnv(["TEST_CASE=${params.TEST_CASE ?: ''}",
                                     "SKIP_TEARDOWN=${params.SKIP_TEARDOWN ?: false}",
                                     "IT_TIMEOUT=${itTimeout}m"]) {
                                sh 'make integration'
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
                    // Upstream release -> run the full-stack E2E job at the new tag (Section 12).
                    if (env.TAG_NAME) {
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

// Run integration (real apply) on:
//   - every pull request (full test before merge)
//   - main, release tags and the nightly timer
//   - any branch when asked: SUITE=integration|all, or a commit message containing [integration]
// Plain branch pushes run static + unit only; SUITE=unit always skips integration.
def shouldRunIntegration() {
    def s = suite()
    if (s in ['integration', 'all']) return true
    if (s == 'unit') return false
    if (env.CHANGE_ID) return true                      // pull request
    if (env.BRANCH_NAME == 'main' || env.TAG_NAME) return true
    if (isTimerBuild()) return true
    return sh(script: 'git log -1 --pretty=%B', returnStdout: true).contains('[integration]')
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

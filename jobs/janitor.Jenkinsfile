// terratest-janitor - created by JCasC (cicd/jenkins/values.yaml), runs every 6 hours.
pipeline {
    agent {
        kubernetes {
            inheritFrom 'terratest'
            defaultContainer 'terratest'
        }
    }
    parameters {
        booleanParam(name: 'DRY_RUN', defaultValue: false, description: 'Only print what would be deleted')
    }
    triggers { cron('H */6 * * *') }
    options {
        timestamps()
        disableConcurrentBuilds()
        timeout(time: 90, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '50'))
    }
    environment {
        GOOGLE_CLOUD_PROJECT = 'slovink-terratest-int'
        MAX_AGE              = 'P6H'
    }
    stages {
        stage('Clean up leftovers') {
            steps {
                script {
                    def body = { sh "DRY_RUN=${params.DRY_RUN ?: false} bash ci/janitor.sh" }
                    if (env.GCP_USE_ATTACHED_SA == 'true') {
                        body()
                    } else {
                        withCredentials([file(credentialsId: 'gcp-terratest-int', variable: 'GOOGLE_APPLICATION_CREDENTIALS')]) {
                            sh 'gcloud auth activate-service-account --key-file="$GOOGLE_APPLICATION_CREDENTIALS" --quiet'
                            body()
                        }
                    }
                }
            }
        }
    }
}

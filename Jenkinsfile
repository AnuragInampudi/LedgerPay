// LedgerPay CI/CD pipeline (declarative).
//
// Runs in the local Jenkins of ci/jenkins. Jenkins itself is only the conductor: every stage
// calls the same commands a developer runs by hand (./mvnw, docker, helm), so a failure can be
// reproduced on a laptop.

// The modules that become container images.
def deployables = ['config-server', 'discovery-server', 'api-gateway', 'auth-service',
                   'account-service', 'payment-service', 'notification-service', 'batch-service']

pipeline {
    agent any

    options {
        timestamps()                                   // a time in front of every console line
        disableConcurrentBuilds()                      // one build at a time: they share Docker and ports
        timeout(time: 60, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '10'))
    }

    triggers {
        // A laptop has no public address for a GitHub webhook, so Jenkins asks the repository
        // every 5 minutes whether something changed. "H" spreads the exact minute.
        pollSCM('H/5 * * * *')
    }

    parameters {
        booleanParam(name: 'DEPLOY', defaultValue: false,
                description: 'Also deploy to the local kind cluster and run the smoke test (needs the cluster of Phase 11)')
    }

    environment {
        REGISTRY = 'localhost:5001'
        // Testcontainers normally starts a helper container ("Ryuk") that removes test containers
        // afterwards. It needs the Docker socket mounted a second time, which is fragile when the
        // build itself runs in a container. Switched off; the "post" section cleans up instead.
        TESTCONTAINERS_RYUK_DISABLED = 'true'
    }

    stages {
        stage('Checkout') {
            steps {
                checkout scm
                script {
                    // the first 7 characters of the commit become the image tag
                    env.IMAGE_TAG = sh(script: 'git rev-parse --short=7 HEAD', returnStdout: true).trim()
                }
                echo "Building commit ${env.IMAGE_TAG}"
            }
        }

        stage('Build & Unit Tests') {
            steps {
                sh './mvnw -B -ntp clean verify -DskipITs'
            }
            post {
                always {
                    junit testResults: '**/target/surefire-reports/TEST-*.xml', allowEmptyResults: true
                }
            }
        }

        stage('Integration Tests') {
            steps {
                // No "clean": the classes of the previous stage are reused. Testcontainers starts
                // Oracle, ActiveMQ and Mailpit on the host's Docker daemon through the mounted socket.
                sh './mvnw -B -ntp verify -Pit'
            }
            post {
                always {
                    junit testResults: '**/target/failsafe-reports/TEST-*.xml', allowEmptyResults: true
                }
            }
        }

        stage('Coverage Gate') {
            steps {
                // The gate itself is Maven's (jacoco:check, 80 % lines on domain + service): a module
                // below it has already failed the build above. This stage publishes the numbers.
                script {
                    // where the plugin finds the .java files, so the UI can show covered lines in colour
                    def sources = (deployables + ['platform-common', 'event-contracts'])
                            .collect { module -> [path: "${module}/src/main/java"] }
                    recordCoverage(tools: [[parser: 'JACOCO', pattern: '**/target/site/jacoco/jacoco.xml']],
                            id: 'jacoco', name: 'JaCoCo coverage', sourceDirectories: sources)
                }
            }
        }

        stage('Package Images') {
            steps {
                script {
                    for (module in deployables) {
                        def image = "${env.REGISTRY}/ledgerpay/${module}:${env.IMAGE_TAG}"
                        // One Dockerfile for all services; the jar was built by the stages above.
                        sh "docker build --build-arg MODULE=${module} -t ${image} ."
                        sh "docker push ${image}"
                    }
                }
            }
        }

        stage('Deploy to kind') {
            when { expression { params.DEPLOY } }
            steps {
                sh "./scripts/k8s-deploy.sh ${env.IMAGE_TAG}"
            }
        }

        stage('Smoke Test') {
            when { expression { params.DEPLOY } }
            environment {
                // Jenkins is a container on the same Docker network as the cluster nodes, so it
                // reaches the NodePorts on a node directly ("localhost" would be Jenkins itself).
                K8S_GATEWAY_URL = 'http://ledgerpay-control-plane:30080'
                K8S_MAILPIT_URL = 'http://ledgerpay-control-plane:30025'
            }
            steps {
                sh './scripts/k8s-smoke.sh'
            }
        }
    }

    post {
        failure {
            script {
                if (params.DEPLOY) {
                    // what an engineer would look at first
                    sh 'kubectl --context kind-ledgerpay -n ledgerpay get pods -o wide || true'
                    sh 'kubectl --context kind-ledgerpay -n ledgerpay logs -l app.kubernetes.io/part-of=ledgerpay --tail=40 --prefix || true'
                }
            }
        }
        always {
            archiveArtifacts artifacts: '**/target/surefire-reports/*.xml, **/target/failsafe-reports/*.xml, **/target/site/jacoco/jacoco.xml',
                    allowEmptyArchive: true
            // Containers the tests left behind (Ryuk is disabled above). Testcontainers labels all of its containers.
            sh 'docker ps -aq --filter label=org.testcontainers=true | xargs -r docker rm -f || true'
            cleanWs()
        }
    }
}

# Jenkins for the LedgerPay lab: the official image plus the command-line tools the pipeline calls.
#
#   docker CLI   builds images and lets Testcontainers start containers (through the host's Docker socket)
#   kubectl      talks to the kind cluster           (Phase 11)
#   helm         installs the chart                  (Phase 11)
#   kind         creates the local Kubernetes cluster (Phase 11)
#
# Only the Docker CLIENT is installed. There is no Docker daemon inside this container: the
# client uses the socket of the host's daemon, which docker-compose.jenkins.yml mounts.
FROM jenkins/jenkins:lts-jdk21

# Tool versions, checked on 2026-11-30.
ARG KUBECTL_VERSION=v1.37.3
ARG HELM_VERSION=v4.3.2
ARG KIND_VERSION=v0.33.0

USER root

# Docker's own package repository for Debian (the image is Debian based)
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl \
 && install -m 0755 -d /etc/apt/keyrings \
 && curl -fsSL https://download.docker.com/linux/debian/gpg -o /etc/apt/keyrings/docker.asc \
 && chmod a+r /etc/apt/keyrings/docker.asc \
 && echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/debian $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
      > /etc/apt/sources.list.d/docker.list \
 && apt-get update \
 && apt-get install -y --no-install-recommends docker-ce-cli docker-buildx-plugin docker-compose-plugin \
 && rm -rf /var/lib/apt/lists/*

RUN ARCH="$(dpkg --print-architecture)" \
 && curl -fsSL -o /usr/local/bin/kubectl "https://dl.k8s.io/release/${KUBECTL_VERSION}/bin/linux/${ARCH}/kubectl" \
 && curl -fsSL -o /usr/local/bin/kind "https://kind.sigs.k8s.io/dl/${KIND_VERSION}/kind-linux-${ARCH}" \
 && curl -fsSL "https://get.helm.sh/helm-${HELM_VERSION}-linux-${ARCH}.tar.gz" | tar -xz -C /tmp \
 && mv "/tmp/linux-${ARCH}/helm" /usr/local/bin/helm \
 && rm -rf "/tmp/linux-${ARCH}" \
 && chmod +x /usr/local/bin/kubectl /usr/local/bin/kind /usr/local/bin/helm

USER jenkins

# Plugins are installed while the image is built, so a new container starts ready to use.
COPY plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt

# Configuration as Code: Jenkins reads this file at start-up instead of being clicked together.
COPY casc.yaml /usr/share/jenkins/ref/casc.yaml
ENV CASC_JENKINS_CONFIG=/usr/share/jenkins/ref/casc.yaml
# No setup wizard: users and jobs come from casc.yaml.
ENV JAVA_OPTS="-Djenkins.install.runSetupWizard=false"

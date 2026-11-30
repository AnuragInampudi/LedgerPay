# ADR-0015: A local Jenkins in Docker that uses the host's Docker socket

- Status: Accepted
- Date: 2026-11-30
- Phase: 10

## Context

The spec asks for a Jenkins pipeline that builds, tests (with Testcontainers), packages images
and later deploys to a local Kubernetes cluster. Everything runs on one laptop. The repository is
on GitHub; the laptop has no public address, so GitHub cannot call a webhook.

## Decision

- **Jenkins runs as a container** built from `jenkins/jenkins:lts-jdk21` plus the Docker client,
  kubectl, Helm and kind (`ci/jenkins/Dockerfile`).
- **The host's Docker socket is mounted into it.** There is no Docker daemon inside Jenkins:
  image builds and Testcontainers use the host's daemon ("Docker outside of Docker").
- **Configuration as Code**: user, security and the pipeline job come from `ci/jenkins/casc.yaml`;
  plugins from `plugins.txt`. The job only points at the repository; the pipeline is the
  `Jenkinsfile` in it.
- **Poll SCM every 5 minutes** instead of a webhook. The repository is public, so Jenkins needs
  no GitHub credentials at all.
- **Images are tagged with the short commit hash** and pushed to a local registry
  (`localhost:5001`, container `kind-registry`) that the kind cluster reads.
- **The coverage gate stays in Maven** (`jacoco:check`). Jenkins publishes the report; it does
  not define a second threshold that could drift from the first.
- **Builds run on the built-in node**, one at a time.

## Consequences

- **Security: mounting the Docker socket gives every build root-equivalent control of the
  host** (a build can start a container that mounts the host's disk). Acceptable for a
  single-user lab bound to `127.0.0.1`; not acceptable on a shared Jenkins. There, builds would
  run on disposable agents and build images without a daemon (Kaniko, BuildKit rootless).
- Containers started by a build are siblings of Jenkins on the host, not children. Tests reach
  them through `host.docker.internal` (`TESTCONTAINERS_HOST_OVERRIDE`), and Testcontainers'
  clean-up helper (Ryuk) is switched off; the pipeline removes leftover test containers itself.
- Polling means up to 5 minutes between a push and a build, and a little load every 5 minutes.
- The admin password is generated into the gitignored `ci/jenkins/.env`. Plugin versions are not
  pinned, so rebuilding the image later can bring newer plugins.
- A build and the running application stack compete for the laptop's memory (Jenkins ~0.8 GB,
  plus an Oracle container per integration-test module).

## Alternatives considered

- **GitHub Actions**: no local infrastructure, but the spec asks for Jenkins, and it could not
  deploy to a cluster on the laptop.
- **Docker-in-Docker** (a daemon inside Jenkins): better isolation, but needs a privileged
  container - no safer on a laptop - and loses the host's image cache.
- **Webhook through a tunnel** (ngrok or similar): instant builds, but needs an account with an
  outside service, which this project avoids.

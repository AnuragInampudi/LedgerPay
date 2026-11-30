# ADR-0005: Build container images with one Dockerfile and Spring Boot layered jars

- **Status:** Accepted
- **Date:** 2026-11-29
- **Phase:** 2

## Context

All eight services need a container image for Docker Compose, Jenkins and Kubernetes. The spec
offers two ways and asks to pick one: `./mvnw spring-boot:build-image` (Cloud Native Buildpacks)
or a multi-stage `Dockerfile` using layered jars.

## Decision

We will use **one `Dockerfile` at the repository root for every service**, selected with the
build argument `MODULE`. The jar is built on the host first (`./mvnw package`); the Dockerfile
then

1. unpacks the jar into layers with Spring Boot's tools mode
   (`java -Djarmode=tools -jar app.jar extract --layers`), and
2. copies the layers into an `eclipse-temurin:21-jre` image in the order
   dependencies → loader → snapshot dependencies → application, running as a non-root user.

A `.dockerignore` excludes everything except `*/target/*.jar`, so secrets and `.git` can never
enter an image. `scripts/build-images` runs both steps.

## Alternatives considered

| Option | Why not |
|---|---|
| `spring-boot:build-image` (buildpacks) | No Dockerfile to maintain, good defaults, reproducible. But it downloads a builder image of more than a gigabyte, is slow on a laptop, and what happens inside is hard to explain line by line. The parent POM still configures an image name for it, so it remains available. |
| Dockerfile that runs Maven inside the image | Fully self-contained build, but every image build re-downloads all Maven dependencies unless cache mounts are set up; eight services would take very long. |
| Copy the fat jar as a single layer | Simplest Dockerfile. Any code change then rewrites one ~80 MB layer per service instead of a few hundred kilobytes. |
| JDK base image | Larger and adds a compiler nobody needs at runtime. |

## Consequences

- **Good:** after a code change only the small application layer is rebuilt and pushed; the
  Dockerfile is short and fully commented; one file serves all services.
- **Bad:** the image build depends on a host build having run first; forgetting it gives a
  "file not found" error. `scripts/build-images` exists to prevent that.
- **Bad:** we own the Dockerfile (base-image updates, user setup) instead of getting them from buildpacks.
- **Measured (2026-11-29):** `config-server` image 572 MB, `discovery-server` 594 MB as reported
  by `docker images`; most of that is the shared base image.
- **Follow-up (Phase 10):** Jenkins tags the images with the Git commit and pushes them to the
  local registry.

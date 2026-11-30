# ADR-0016: Kubernetes deployment — kind, one generic Helm template, no Eureka

- Status: Accepted
- Date: 2026-11-30
- Phase: 11

## Context

The spec asks for a deployment to a local Kubernetes cluster with Helm, driven by the Jenkins
pipeline. Docker Desktop's built-in Kubernetes is switched off on purpose; the cluster must be
our own. Kubernetes already provides things the Docker Compose set-up gets from Spring Cloud.

## Decision

- **Cluster: kind** (Kubernetes in Docker), one control-plane and one worker node
  (`deploy/kind-config.yaml`). The gateway's NodePort 30080 is published as `localhost:8080`.
- **Images come from a local registry** (`localhost:5001`, container `kind-registry`) that the
  nodes are told about through containerd's `certs.d` configuration.
- **One Helm chart, one generic service template.** `templates/services.yaml` is rendered once
  per entry of `values.yaml` → `services`. A new service is a few lines of values, not a new
  template.
- **No Eureka in Kubernetes.** discovery-server is not deployed. A Kubernetes `Service` gives
  every application a stable DNS name and spreads calls over its ready pods. The `k8s` profile
  sets `eureka.client.enabled=false`; the gateway routes and the Feign clients get plain URLs
  (`http://account-service:8082`).
- **The Config Server stays.** The contents of `config-repo/` are a ConfigMap mounted into it.
- **Secrets are not in the chart and not in Git.** `scripts/k8s-deploy` creates two `Secret`s
  from the gitignored `infra/.env` and `infra/keys`: one with every key of `.env` (given to pods
  with `envFrom`), one with the JWT key pair, mounted as files into auth-service only.
- **Start-up order by init containers.** Each pod waits until its dependencies (Config Server,
  Oracle, ActiveMQ) accept a connection. Docker Compose did this with `depends_on`.
- **Three probes per service**: `startupProbe` (up to 5 minutes), `livenessProbe`
  (`/actuator/health/liveness`), `readinessProbe` (`/actuator/health/readiness`, includes
  database and broker).
- **`enableServiceLinks: false`**: Kubernetes would inject `ORACLE_PORT=tcp://…` and similar
  variables that collide with the applications' own `ORACLE_PORT`, `ACTIVEMQ_PORT`, `MAIL_PORT`.
- **Oracle, ActiveMQ and Mailpit are in the same chart behind `enabled` flags**: Oracle as a
  `StatefulSet` with a `PersistentVolumeClaim`.

## Consequences

- Two service-discovery mechanisms exist in the project (Eureka in Compose, DNS in Kubernetes),
  selected by profile. That is extra configuration, and exactly the difference worth being able
  to explain.
- **Every pod receives every secret** (one Secret, `envFrom`): payment-service can read the
  password of the batch schema. Simple, and what the spec describes; not least privilege. A real
  set-up has one Secret per service.
- Kubernetes Secrets are only base64-encoded, not encrypted, unless the cluster is configured
  for it.
- The Config Server ConfigMap and the Secrets are created by a script before `helm upgrade`, so
  the chart alone is not a complete description of the deployment.
- Jenkins cannot create the Secrets (it has no `.env`); they must exist from a first deployment
  made on the developer machine.
- One replica of everything, one worker node: this shows the mechanics, not high availability.
- The in-cluster Oracle is for development only: no backup, and `kind delete cluster` removes it.

## Alternatives considered

- **Keep Eureka in Kubernetes**: one mechanism everywhere, but a second registry beside the one
  the platform already has, and clients that bypass Kubernetes' readiness-aware load balancing.
- **Spring Cloud Kubernetes** (config from ConfigMaps, discovery through the API server): more
  "native", but a new technology that is not in the spec and needs cluster permissions.
- **One template per service**: easier to read at first, eight near-identical files to keep in step.
- **Secrets as Helm values**: a single command, but secrets end up in shell history and in the
  release data Helm stores in the cluster.
- **Docker Desktop's Kubernetes or minikube**: both work; the spec names kind, which also runs
  inside CI and supports multi-node clusters.

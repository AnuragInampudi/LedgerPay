# Phase 11 — Kubernetes with kind and Helm

## What was built

| File | Purpose |
|---|---|
| `deploy/kind-config.yaml` | the local cluster: 1 control-plane + 1 worker, registry wiring, port mappings |
| `deploy/helm/ledgerpay/` | the Helm chart: `values.yaml` + two templates |
| `templates/services.yaml` | ONE generic template → a Deployment and a Service for each of the 7 services |
| `templates/infrastructure.yaml` | dev-only Oracle (StatefulSet + PVC), ActiveMQ, Mailpit |
| `scripts/k8s-up.*` | create the cluster, connect it to the registry and to Jenkins |
| `scripts/k8s-deploy.*` | build + push images, create Secrets and ConfigMaps, `helm upgrade --install` |
| `scripts/k8s-smoke.*` | health → register → login → accounts → deposit → payment → mail |
| `scripts/k8s-down.*` | delete the cluster |
| `Jenkinsfile` | stages *Deploy to kind* and *Smoke Test* now run with `DEPLOY=true` |

## Deploy to local Kubernetes in 5 commands

```powershell
.\scripts\down.ps1          # 1. stop Docker Compose: the cluster uses the same port 8080
.\scripts\k8s-up.ps1        # 2. create the kind cluster (about 1 minute)
.\scripts\k8s-deploy.ps1    # 3. build, push and deploy (first time: Oracle image download)
.\scripts\k8s-smoke.ps1     # 4. is it alive?
kubectl --context kind-ledgerpay -n ledgerpay get pods     # 5. look
```

Measured on this laptop: a clean install with images already in the registry brought all
**10 pods to Ready in 62 seconds with 0 restarts**; the smoke test (8 checks) passed.

## The objects, and what each is for

```
                      localhost:8080
                            │  (kind publishes NodePort 30080 of the control-plane node)
                 ┌──────────▼──────────┐
                 │ Service api-gateway │  type NodePort
                 └──────────┬──────────┘
                            │ selects pods by label app.kubernetes.io/name=api-gateway
                 ┌──────────▼──────────┐       Service auth-service ──> Deployment auth-service ──> Pod
                 │ Deployment          │──────>Service account-service ...                  (ClusterIP:
                 │  └─ ReplicaSet      │       Service payment-service ...                   only inside
                 │      └─ Pod         │       ...                                           the cluster)
                 └─────────────────────┘
   Secret ledgerpay-secrets ──envFrom──> every pod        ConfigMap config-repo ──volume──> config-server
   Secret ledgerpay-jwt-keys ──volume──> auth-service     StatefulSet oracle ──> PersistentVolumeClaim
```

| Object | One sentence |
|---|---|
| **Pod** | one or more containers that share network and storage; the unit Kubernetes schedules and restarts |
| **Deployment** | "keep N copies of this pod template running"; replaces pods one by one when the template changes (rolling update) |
| **Service** | a stable name and virtual IP in front of the pods with a matching label; sends traffic only to *ready* pods |
| **ConfigMap** | non-secret configuration as key/values or files, mounted or injected as env |
| **Secret** | the same for sensitive values (base64-encoded, access-controlled; not encrypted by default) |
| **StatefulSet** | like a Deployment for things with identity and their own disk: stable pod name (`oracle-0`), one PersistentVolumeClaim per pod |
| **PersistentVolumeClaim** | "I need 5 GiB of disk"; survives pod restarts |
| **Namespace** | a named area of the cluster (`ledgerpay`) |

### Service types

- **ClusterIP** (default): reachable only inside the cluster, as `http://account-service:8082`.
- **NodePort**: additionally opened on a port (30000–32767) of every node. The gateway uses 30080;
  kind maps that to `localhost:8080`.
- **LoadBalancer**: asks the cloud for an external load balancer. Not available on a laptop.

Only the gateway (and Mailpit's inbox) are reachable from outside. That is the same rule as in
Docker Compose: one entry point.

## Why there is no Eureka here

In Docker Compose the services find each other through Eureka. Kubernetes already does that job:
a Service gives a DNS name and load-balances over ready pods. Running Eureka as well would be a
second registry that knows less than the platform. So the `k8s` profile switches it off:

| | Docker Compose (`docker` profile) | Kubernetes (`k8s` profile) |
|---|---|---|
| Who knows where a service is | Eureka | Kubernetes DNS + Service |
| Gateway route target | `lb://account-service` | `http://account-service:8082` |
| Feign client | name → Eureka → instance | `ACCOUNT_SERVICE_URL=http://account-service:8082` |
| Load balancing | client side (Spring Cloud LoadBalancer) | server side (the Service) |
| Unhealthy instance | drops out after missed heartbeats (tens of seconds) | removed when the readiness probe fails (seconds) |

The application code did not change. Only configuration did (`config-repo/application-k8s.yml`,
`api-gateway-k8s.yml`, two environment variables). That is what profiles are for.

## Probes: three questions

```yaml
startupProbe:   /actuator/health/liveness    every 5 s, up to 60 times   "has it finished starting?"
livenessProbe:  /actuator/health/liveness    every 10 s                  "is it stuck?"      no -> RESTART
readinessProbe: /actuator/health/readiness   every 5 s                   "can it serve now?" no -> take out of the Service
```

- **Liveness must not include dependencies.** If the database is down, restarting the application
  does not help; all pods would restart in a loop. Liveness = "is this JVM healthy".
- **Readiness does include them** (database, broker). A pod that cannot reach its database gets
  no traffic until it can — without being restarted.
- **Startup** protects a slow start: until it succeeds, the liveness probe is not evaluated. A
  JVM that needs 40 seconds is not killed for being "dead".

## Helm in five ideas

1. A **chart** is a folder of templates plus default **values**.
2. `helm upgrade --install NAME CHART` renders the templates with the values and applies the
   result. The same command installs the first time and upgrades afterwards (idempotent).
3. Values are overridden per environment: `--set image.tag=e079602`.
4. A **release** is one installation of a chart; Helm keeps its history, so `helm rollback
   ledgerpay 3` returns to revision 3.
5. `--wait` makes the command return only when all pods are Ready — exactly what a pipeline needs.

The generic template is the interesting part:

```yaml
{{- range .Values.services }}      # once per service in values.yaml
kind: Deployment
metadata:
  name: {{ .name }}                # "." is the current service ...
spec:
  ...
          image: "{{ $.Values.image.registry }}/{{ .name }}:{{ $.Values.image.tag }}"   # ... "$" is the root
{{- end }}
```

Adding a service = six lines in `values.yaml`. `helm template deploy/helm/ledgerpay` prints the
generated YAML without touching the cluster — use it to see what a template really produces.

## How an image gets from Jenkins into the cluster

```
Jenkins: docker build -t localhost:5001/ledgerpay/payment-service:e079602 . ; docker push
                                   │
                        container "kind-registry" (port 5001 on the host)
                                   │
kind node: "localhost:5001" is redirected to "kind-registry:5000" (containerd certs.d/hosts.toml)
                                   │
Pod: image: localhost:5001/ledgerpay/payment-service:e079602
```

Inside a node, `localhost` is the node itself, not the laptop. The small `hosts.toml` file that
`k8s-up` writes into every node is what makes the same image name work on both sides.

## Secrets

Nothing secret is in the chart or in Git. `k8s-deploy` runs

```
kubectl create secret generic ledgerpay-secrets --from-env-file=infra/.env
kubectl create secret generic ledgerpay-jwt-keys --from-file=private.pem=... --from-file=public.pem=...
```

- `envFrom` turns every key of the first Secret into an environment variable of each pod.
- The key pair is **mounted as files into auth-service only** — the one service that signs tokens.
- Jenkins has no `.env`. It can deploy only into a cluster where the Secrets already exist.

Honest weakness: one Secret for everybody means payment-service also receives the batch
database password. Per-service Secrets would be the next step.

## Four problems hit on the way (the real lessons)

1. **`ORACLE_PORT` was not a port.** Kubernetes injects variables like
   `ORACLE_PORT=tcp://10.96.0.12:1521` for every Service in the namespace (a Docker-links
   legacy). The applications read `ORACLE_PORT`, `ACTIVEMQ_PORT`, `MAIL_PORT` as numbers.
   Fix: `enableServiceLinks: false`. Never name your own variable `<SERVICE>_PORT` in Kubernetes.
2. **The database files were gone.** The Oracle image carries a ready database in
   `/opt/oracle/oradata`. Docker copies an image directory into a *new named volume*
   automatically; Kubernetes mounts the empty disk over it. Fix: an init container copies the
   files into the empty volume once.
3. **Oracle was OOM-killed 14 seconds after start** (`kubectl get pod -o jsonpath` showed
   `reason: OOMKilled, exitCode: 137`). The same 2 GiB limit works in Docker Compose; Kubernetes
   counts Oracle's 1.6 GB of shared memory against the limit. Fix: 3 GiB. The follow-on error on
   every restart (`ORA-01081: cannot start already-running ORACLE`) was a red herring: containers
   of one pod share shared-memory, so the killed instance's segments were still there.
   **Lesson: read the reason of the FIRST failure** (`lastState`, `kubectl logs --previous`), not
   the noise of the restarts after it.
4. **Start-up order.** `depends_on` does not exist. An init container waits until each
   dependency accepts a connection — which, because a Service only has endpoints for *ready* pods,
   means "is ready". Without it a service started before the Config Server and ran with half
   its configuration.

## Commands worth knowing

```bash
kubectl -n ledgerpay get pods                         # state and restart counts
kubectl -n ledgerpay describe pod <pod>               # events: why is it not starting?
kubectl -n ledgerpay logs deploy/payment-service      # logs; add --previous for the crashed container
kubectl -n ledgerpay exec -it deploy/api-gateway -- bash
kubectl -n ledgerpay rollout status deploy/api-gateway
kubectl -n ledgerpay rollout undo deploy/api-gateway  # back to the previous ReplicaSet
kubectl -n ledgerpay scale deploy/account-service --replicas=2
helm -n ledgerpay history ledgerpay ; helm -n ledgerpay rollback ledgerpay 1
```

## Interview questions

1. **Pod, Deployment, Service — how do they relate?**
   A Deployment keeps N pods of a template running. A Service gives the pods with a matching label one stable name and spreads traffic over the ready ones.
2. **Liveness vs readiness vs startup probe?**
   Liveness fails → restart. Readiness fails → no traffic, no restart. Startup holds the other two back until the application has started.
3. **Why must liveness not check the database?**
   A database outage would restart every pod in a loop and make recovery slower. Dependencies belong in readiness.
4. **How do services find each other in Kubernetes? Why did you remove Eureka?**
   Through the DNS name of a Service. Kubernetes already has discovery and readiness-aware load balancing; a second registry adds nothing.
5. **ConfigMap vs Secret?**
   Both carry configuration into pods as env or files. Secrets are for sensitive values: access-controlled and kept out of plain view, but only base64-encoded unless encryption at rest is switched on.
6. **Deployment vs StatefulSet?**
   Deployment: interchangeable pods. StatefulSet: stable names and one persistent volume per pod — databases, brokers.
7. **What does Helm add over plain YAML?**
   Templates with values per environment, one command to install or upgrade, release history and rollback.
8. **What happens during a rolling update?**
   A new ReplicaSet is scaled up pod by pod; an old pod is removed only after a new one is Ready. A bad image never becomes Ready, so the old version keeps serving.
9. **ClusterIP, NodePort, LoadBalancer?**
   Inside only; plus a port on every node; plus an external load balancer from the cloud.
10. **What are requests and limits?**
    Requests are what the scheduler reserves; limits are the ceiling. Over the memory limit the container is OOM-killed (exit code 137).
11. **A pod is in CrashLoopBackOff. What do you do?**
    `describe pod` for events and the last state (OOMKilled?), `logs --previous` for the crashed container, and look for the FIRST failure.
12. **How do secrets get into your cluster, and what is weak about it?**
    Created by a script from a gitignored file, never from Git or Helm values. Weak: one shared Secret for all services, and no encryption at rest in this lab.

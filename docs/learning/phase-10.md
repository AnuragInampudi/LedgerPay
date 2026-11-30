# Phase 10 — CI/CD with Jenkins

## What was built

| File | Purpose |
|---|---|
| `Jenkinsfile` | the pipeline: what happens on every commit |
| `ci/jenkins/Dockerfile` | Jenkins + Docker client + kubectl + Helm + kind |
| `ci/jenkins/plugins.txt` | the Jenkins plugins, installed when the image is built |
| `ci/jenkins/casc.yaml` | Configuration as Code: admin user, security, the pipeline job |
| `ci/jenkins/docker-compose.jenkins.yml` | Jenkins (port 8090) and a local image registry (port 5001) |
| `scripts/jenkins-up.*` | create the password file, build, start, wait |
| `scripts/jenkins-build.*` | start a build from the terminal and print the stage results |
| `.github/pull_request_template.md` | the checklist every pull request starts with |

```powershell
.\scripts\jenkins-up.ps1        # http://localhost:8090  user admin, password in ci\jenkins\.env
.\scripts\jenkins-build.ps1     # run the pipeline now instead of waiting for the next poll
```

Stop the application stack first (`.\scripts\down.ps1`) if memory is tight: the build starts its
own Oracle containers.

## CI and CD in one paragraph

**Continuous Integration**: every change is built and tested automatically, on a machine that
is not the developer's, so "it works on my laptop" is checked within minutes.
**Continuous Delivery**: every change that passes is packaged into something deployable (here:
container images with a unique tag) and can be deployed by pressing a button — or automatically
(continuous *deployment*).

## The pipeline

| # | Stage | Command | Why it is a separate stage |
|---|---|---|---|
| 1 | Checkout | `checkout scm` | get the commit; its short hash becomes the image tag |
| 2 | Build & Unit Tests | `./mvnw -B -ntp clean verify -DskipITs` | fast feedback: compile errors and unit tests fail in under a minute |
| 3 | Integration Tests | `./mvnw -B -ntp verify -Pit` | slow (Oracle, ActiveMQ containers); only worth running if stage 2 passed |
| 4 | Coverage Gate | `recordCoverage` | publish JaCoCo's report; the gate itself already ran inside Maven |
| 5 | Package Images | `docker build` + `docker push` per service | turn the tested jars into images, tagged with the commit |
| 6 | Deploy to kind | Helm (Phase 11) | only when the build is started with `DEPLOY=true` |
| 7 | Smoke Test | a few HTTP calls against the deployed system | "is it alive?" after a deployment |
| — | Post | archive reports, remove test containers, `cleanWs()` | runs always, also after a failure |

The measured run on this laptop (build #2, warm Maven cache):

```
Build & Unit Tests      51 s
Integration Tests      222 s
Package Images          67 s        665 tests, 0 failures      line coverage 93.0 %
```

### Ideas worth being able to explain

- **Fail fast.** Stages are ordered from cheap to expensive. A typo fails in stage 2 after 50
  seconds, not after the 4 minutes of integration tests.
- **Build once, deploy the same thing.** The jar that was tested is the jar inside the image.
  The image tag is the commit hash (`e079602`), never `latest`: you can always say which code is
  running, and rolling back means deploying an older tag.
- **The pipeline is code.** The `Jenkinsfile` lives in the repository, is reviewed in pull
  requests, and changes together with the code it builds. The Jenkins job only says "use the
  Jenkinsfile of this repository".
- **The gate is in the build tool, not in the CI server.** `jacoco:check` fails `mvnw verify`
  below 80 % line coverage on `domain` and `service` packages — on a laptop exactly as in
  Jenkins. Jenkins shows the numbers; it does not have its own threshold.
- **`post { always { ... } }`** is the pipeline's `finally`: reports are archived and the
  workspace cleaned whether the build passed or not.

### Declarative pipeline syntax in 10 lines

```groovy
pipeline {
    agent any                          // where it runs
    options { timestamps() }           // behaviour of the whole run
    triggers { pollSCM('H/5 * * * *') }// when it starts by itself
    parameters { booleanParam(name: 'DEPLOY', defaultValue: false) }
    stages {
        stage('Build') { steps { sh './mvnw -B verify' } post { always { junit '**/TEST-*.xml' } } }
        stage('Deploy') { when { expression { params.DEPLOY } } steps { ... } }
    }
    post { always { cleanWs() } }
}
```

`H/5 * * * *` = every 5 minutes; `H` lets Jenkins pick the exact minute from a hash of the job
name, so many jobs do not all poll in the same second.

**Why polling and not a webhook?** A webhook means GitHub calls Jenkins. GitHub cannot reach a
laptop behind a home router. So Jenkins asks GitHub instead. A team's Jenkins with a public
address would use the webhook: builds start at once and nothing is polled.

## Jenkins itself, as code

Nobody clicked this Jenkins together:

- **`plugins.txt`** → installed by `jenkins-plugin-cli` while the image is built.
- **`casc.yaml`** (Configuration as Code plugin) → the admin user (password from an environment
  variable), "logged-in users can do anything", and a **Job DSL** script that creates the
  `ledgerpay` pipeline job.
- The setup wizard is switched off.

Delete the container and its volume, run `jenkins-up` again, and the same Jenkins comes back.
That is the point: a CI server that only exists as someone's memory of clicks cannot be rebuilt.

## Docker from inside a container (the part that needs care)

Jenkins runs in a container but must build images and let Testcontainers start Oracle. It has
only the Docker *client*; the host's Docker *socket* (`/var/run/docker.sock`) is mounted into it.
Every `docker` command in the pipeline is executed by the host's daemon.

Three consequences that cost time when you do not know them:

1. **Test containers are siblings, not children.** Oracle is started next to Jenkins on the
   host. From inside Jenkins, `localhost:<port>` is Jenkins itself. Testcontainers is told to
   use the host instead: `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal`.
2. **The socket belongs to root.** The `jenkins` user gets the socket's group (`group_add: "0"`).
3. **It is a security hole by design.** Whoever can run a build controls the host's Docker and
   therefore the host. Fine for a lab on `127.0.0.1`; never on a shared Jenkins (ADR-0015).

One more, found while building this: the Docker client package alone uses the old image
builder, which reads `.dockerignore` differently. The build context was empty
(`COPY failed: no source files were specified`). Installing `docker-buildx-plugin` (BuildKit,
what Docker Desktop uses) fixed it. A build that works on the laptop and fails in CI is very
often a tool-version difference like this one.

## Where to look in the Jenkins UI

- **Stage View** on the job page: one column per stage, one row per build, with durations.
- **Test Result**: all 665 tests, by module and class; failed tests show their stack trace.
- **JaCoCo coverage**: per package and class; click a class to see covered lines in green.
- **Console Output**: the raw log with a timestamp on every line.

## Branch rules (also in the README)

Trunk-based: `main` is always releasable. Work happens on short-lived `feature/*` branches, goes
through a pull request with the checklist (tests, ADR if architectural, no secrets) and is merged
when the build is green. Commit messages follow Conventional Commits.

## Interview questions

1. **What is the difference between continuous integration, delivery and deployment?**
   Integration: build and test every change automatically. Delivery: every passing change is packaged and *could* be released with one click. Deployment: it *is* released automatically.
2. **Walk me through your pipeline.**
   Checkout → build and unit tests → integration tests with Testcontainers → publish coverage → build and push images tagged with the commit → (optional) Helm deploy and smoke test → always archive and clean up.
3. **Why are unit and integration tests separate stages?**
   Fail fast and cheap. Unit tests answer in under a minute; integration tests need containers and take minutes.
4. **Why tag images with the commit hash instead of `latest`?**
   Traceability and rollback. `latest` says nothing about what is running and changes under your feet.
5. **What is a Jenkinsfile, and why keep it in the repository?**
   The pipeline as code. It is versioned and reviewed with the application, and an old commit builds with the pipeline of its time.
6. **Declarative vs scripted pipeline?**
   Declarative has a fixed structure (`pipeline`, `stages`, `post`) that is validated and easy to read; scripted is free Groovy. Use declarative, with a `script {}` block where a loop is needed.
7. **Webhook or polling?**
   Webhook when the SCM can reach Jenkins: immediate, no wasted requests. Polling when it cannot, as on a laptop.
8. **How do Testcontainers tests run inside a Jenkins container?**
   Through the host's Docker socket. The containers are siblings; the tests must reach them through the host address, not `localhost`.
9. **What is the risk of mounting the Docker socket?**
   Root-equivalent access to the host for every build. In production use isolated, disposable agents and daemonless image builds.
10. **Where is your quality gate, and why there?**
    In Maven (`jacoco:check`), so it is identical on every machine and cannot be skipped by running the build outside Jenkins.
11. **What is Configuration as Code for Jenkins?**
    Jenkins' own settings, users and jobs in a YAML file in Git, applied at start-up — the CI server can be rebuilt from scratch.

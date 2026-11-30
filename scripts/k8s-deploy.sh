#!/usr/bin/env bash
# Deploys LedgerPay to the kind cluster with Helm.
#
#   scripts/k8s-deploy.sh            build the jars and images here, push them, deploy them
#   scripts/k8s-deploy.sh e079602    deploy images that are already in the registry under that tag
#                                    (this is what the Jenkins pipeline does)
set -euo pipefail
cd "$(dirname "$0")/.."

CONTEXT=kind-ledgerpay
NAMESPACE=ledgerpay
REGISTRY=localhost:5001/ledgerpay
SERVICES="config-server api-gateway auth-service account-service payment-service notification-service batch-service"
kube() { kubectl --context "$CONTEXT" -n "$NAMESPACE" "$@"; }
# "create ... --dry-run | apply" = create the object, or update it if it already exists
apply() { kubectl --context "$CONTEXT" -n "$NAMESPACE" apply -f - >/dev/null; }

TAG="${1:-}"
if [[ -z "$TAG" ]]; then
  # A new tag on every run: Kubernetes only replaces pods when the image reference changes.
  TAG="local-$(date +%Y%m%d%H%M%S)"
  echo "Building jars and images with tag $TAG"
  ./mvnw -B -ntp -q -DskipTests package
  for service in $SERVICES; do
    docker build -q --build-arg MODULE="$service" -t "$REGISTRY/$service:$TAG" . >/dev/null
    docker push -q "$REGISTRY/$service:$TAG" >/dev/null
    echo "  pushed $service"
  done
fi

echo "Namespace, Secrets and ConfigMaps"
kubectl --context "$CONTEXT" create namespace "$NAMESPACE" --dry-run=client -o yaml | kubectl --context "$CONTEXT" apply -f - >/dev/null

# Secrets never come from the repository. On a developer machine they are created from the
# gitignored infra/.env and infra/keys. Jenkins has neither file, so there the Secrets must
# already exist in the cluster (created by an earlier run of this script on the developer machine).
if [[ -f infra/.env && -f infra/keys/private.pem ]]; then
  kube create secret generic ledgerpay-secrets --from-env-file=infra/.env --dry-run=client -o yaml | apply
  kube create secret generic ledgerpay-jwt-keys \
    --from-file=private.pem=infra/keys/private.pem --from-file=public.pem=infra/keys/public.pem \
    --dry-run=client -o yaml | apply
elif ! kube get secret ledgerpay-secrets ledgerpay-jwt-keys >/dev/null 2>&1; then
  echo "The Secrets are missing in the cluster and infra/.env is not here to create them." >&2
  echo "Run scripts/k8s-deploy.sh once on the developer machine first." >&2
  exit 1
fi

# Plain files from the repository, handed to the pods as ConfigMaps.
kube create configmap ledgerpay-config-repo --from-file=config-repo --dry-run=client -o yaml | apply
kube create configmap ledgerpay-oracle-init --from-file=infra/oracle/init --dry-run=client -o yaml | apply
kube create configmap ledgerpay-activemq-config --from-file=activemq.xml=infra/activemq/activemq.xml --dry-run=client -o yaml | apply

echo "helm upgrade --install (waits until every pod is Ready; the first time Oracle needs a few minutes)"
helm upgrade --install ledgerpay deploy/helm/ledgerpay \
  --kube-context "$CONTEXT" --namespace "$NAMESPACE" \
  --set image.tag="$TAG" \
  --wait --timeout 20m

echo
for service in $SERVICES; do
  kube rollout status "deployment/$service" --timeout=120s
done
echo
kube get pods
echo
echo "Deployed tag $TAG. Next: scripts/k8s-smoke.sh"

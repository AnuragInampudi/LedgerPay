#!/usr/bin/env bash
# Creates the local Kubernetes cluster ("kind" = Kubernetes in Docker) and wires it to the local
# image registry. Safe to run again: every step first checks whether it is already done.
#
# Needs: Docker, kind, kubectl, helm.  Stop the Docker Compose stack first (scripts/down.sh):
# the cluster publishes the gateway on the same port 8080.
set -euo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1   # Git Bash on Windows: do not rewrite /paths passed to "docker exec"

CLUSTER=ledgerpay
REGISTRY_NAME=kind-registry
REGISTRY_PORT=5001

for tool in docker kind kubectl helm; do
  command -v "$tool" >/dev/null 2>&1 || { echo "$tool is not installed or not on the PATH" >&2; exit 1; }
done

echo "1/4 Local registry on localhost:$REGISTRY_PORT"
if [[ "$(docker inspect -f '{{.State.Running}}' "$REGISTRY_NAME" 2>/dev/null || true)" != "true" ]]; then
  if docker inspect "$REGISTRY_NAME" >/dev/null 2>&1; then
    docker start "$REGISTRY_NAME" >/dev/null
  else
    docker run -d --restart=unless-stopped -p "127.0.0.1:${REGISTRY_PORT}:5000" --name "$REGISTRY_NAME" registry:2 >/dev/null
  fi
fi

echo "2/4 Cluster \"$CLUSTER\" (1 control-plane + 1 worker)"
if ! kind get clusters 2>/dev/null | grep -qx "$CLUSTER"; then
  kind create cluster --config deploy/kind-config.yaml
fi

echo "3/4 Tell every node where localhost:$REGISTRY_PORT is"
# Inside a node "localhost" is the node itself. This file redirects the name to the registry container.
for node in $(kind get nodes --name "$CLUSTER"); do
  docker exec "$node" mkdir -p "/etc/containerd/certs.d/localhost:${REGISTRY_PORT}"
  docker exec -i "$node" sh -c "cat > /etc/containerd/certs.d/localhost:${REGISTRY_PORT}/hosts.toml" <<EOF
[host."http://${REGISTRY_NAME}:5000"]
EOF
done
# The nodes live on the Docker network "kind"; the registry must be on it too.
if [[ "$(docker inspect -f '{{json .NetworkSettings.Networks.kind}}' "$REGISTRY_NAME")" == "null" ]]; then
  docker network connect kind "$REGISTRY_NAME"
fi


echo "4/4 Give the local Jenkins (if it runs) access to the cluster"
if [[ "$(docker inspect -f '{{.State.Running}}' ledgerpay-jenkins 2>/dev/null || true)" == "true" ]]; then
  if [[ "$(docker inspect -f '{{json .NetworkSettings.Networks.kind}}' ledgerpay-jenkins)" == "null" ]]; then
    docker network connect kind ledgerpay-jenkins
  fi
  # "--internal" = a kubeconfig that uses the address of the API server INSIDE the Docker network
  kind get kubeconfig --internal --name "$CLUSTER" \
    | docker exec -i ledgerpay-jenkins sh -c 'mkdir -p /var/jenkins_home/.kube && cat > /var/jenkins_home/.kube/config && chmod 600 /var/jenkins_home/.kube/config'
  echo "    Jenkins can now deploy (build with DEPLOY=true)"
else
  echo "    Jenkins is not running - skipped"
fi

echo
kubectl --context "kind-$CLUSTER" get nodes
echo
echo "Cluster is ready. Next: scripts/k8s-deploy.sh"

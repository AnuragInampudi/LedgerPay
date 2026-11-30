#!/usr/bin/env bash
# Deletes the kind cluster with everything in it (also the database of the cluster).
# The registry container and its images are kept; remove them with: docker rm -f kind-registry
set -euo pipefail
kind delete cluster --name ledgerpay

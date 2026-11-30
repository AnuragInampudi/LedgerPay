# Deploys LedgerPay to the kind cluster with Helm.
#
#   .\scripts\k8s-deploy.ps1            build the jars and images here, push them, deploy them
#   .\scripts\k8s-deploy.ps1 e079602    deploy images that are already in the registry under that tag
$context = 'kind-ledgerpay'
$namespace = 'ledgerpay'
$registry = 'localhost:5001/ledgerpay'
$services = 'config-server', 'api-gateway', 'auth-service', 'account-service', 'payment-service',
            'notification-service', 'batch-service'

function Stop-OnError($what) { if ($LASTEXITCODE -ne 0) { Write-Host "$what failed"; exit 1 } }

Push-Location (Join-Path $PSScriptRoot '..')
try {
    $tag = if ($args.Count -gt 0) { $args[0] } else { $null }
    if (-not $tag) {
        # A new tag on every run: Kubernetes only replaces pods when the image reference changes.
        $tag = 'local-' + (Get-Date -Format 'yyyyMMddHHmmss')
        Write-Host "Building jars and images with tag $tag"
        & .\mvnw.cmd -B -ntp -q -DskipTests package
        Stop-OnError 'The Maven build'
        foreach ($service in $services) {
            docker build -q --build-arg "MODULE=$service" -t "$registry/${service}:$tag" . | Out-Null
            Stop-OnError "docker build of $service"
            docker push -q "$registry/${service}:$tag" | Out-Null
            Stop-OnError "docker push of $service"
            Write-Host "  pushed $service"
        }
    }

    Write-Host 'Namespace, Secrets and ConfigMaps'
    # "create ... --dry-run | apply" = create the object, or update it if it already exists
    kubectl --context $context create namespace $namespace --dry-run=client -o yaml | kubectl --context $context apply -f - | Out-Null

    # Secrets never come from the repository: they are created from the gitignored infra\.env and infra\keys.
    if ((Test-Path 'infra\.env') -and (Test-Path 'infra\keys\private.pem')) {
        kubectl --context $context -n $namespace create secret generic ledgerpay-secrets --from-env-file=infra/.env --dry-run=client -o yaml |
            kubectl --context $context -n $namespace apply -f - | Out-Null
        kubectl --context $context -n $namespace create secret generic ledgerpay-jwt-keys `
            --from-file=private.pem=infra/keys/private.pem --from-file=public.pem=infra/keys/public.pem --dry-run=client -o yaml |
            kubectl --context $context -n $namespace apply -f - | Out-Null
    } else {
        kubectl --context $context -n $namespace get secret ledgerpay-secrets ledgerpay-jwt-keys 2>$null | Out-Null
        if ($LASTEXITCODE -ne 0) {
            Write-Host 'The Secrets are missing in the cluster and infra\.env is not here to create them.'; exit 1
        }
    }

    # Plain files from the repository, handed to the pods as ConfigMaps.
    kubectl --context $context -n $namespace create configmap ledgerpay-config-repo --from-file=config-repo --dry-run=client -o yaml |
        kubectl --context $context -n $namespace apply -f - | Out-Null
    kubectl --context $context -n $namespace create configmap ledgerpay-oracle-init --from-file=infra/oracle/init --dry-run=client -o yaml |
        kubectl --context $context -n $namespace apply -f - | Out-Null
    kubectl --context $context -n $namespace create configmap ledgerpay-activemq-config --from-file=activemq.xml=infra/activemq/activemq.xml --dry-run=client -o yaml |
        kubectl --context $context -n $namespace apply -f - | Out-Null

    Write-Host 'helm upgrade --install (waits until every pod is Ready; the first time Oracle needs a few minutes)'
    helm upgrade --install ledgerpay deploy/helm/ledgerpay --kube-context $context --namespace $namespace `
        --set "image.tag=$tag" --wait --timeout 20m
    Stop-OnError 'helm upgrade'

    Write-Host ''
    foreach ($service in $services) {
        kubectl --context $context -n $namespace rollout status "deployment/$service" --timeout=120s
    }
    Write-Host ''
    kubectl --context $context -n $namespace get pods
    Write-Host ''
    Write-Host "Deployed tag $tag. Next: .\scripts\k8s-smoke.ps1"
} finally {
    Pop-Location
}

# Creates the local Kubernetes cluster ("kind" = Kubernetes in Docker) and wires it to the local
# image registry. Safe to run again: every step first checks whether it is already done.
#
# Needs: Docker, kind, kubectl, helm.  Stop the Docker Compose stack first (scripts\down.ps1):
# the cluster publishes the gateway on the same port 8080.
$cluster = 'ledgerpay'
$registryName = 'kind-registry'
$registryPort = 5001

Push-Location (Join-Path $PSScriptRoot '..')
try {
    foreach ($tool in 'docker', 'kind', 'kubectl', 'helm') {
        if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
            Write-Host "$tool is not installed or not on the PATH (open a new terminal after installing it)"; exit 1
        }
    }

    Write-Host "1/4 Local registry on localhost:$registryPort"
    $running = docker inspect -f '{{.State.Running}}' $registryName 2>$null
    if ($running -ne 'true') {
        if ($running -eq 'false') {
            docker start $registryName | Out-Null
        } else {
            docker run -d --restart=unless-stopped -p "127.0.0.1:${registryPort}:5000" --name $registryName registry:2 | Out-Null
        }
    }

    Write-Host "2/4 Cluster `"$cluster`" (1 control-plane + 1 worker)"
    if ((kind get clusters 2>$null) -notcontains $cluster) {
        kind create cluster --config deploy/kind-config.yaml
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    Write-Host "3/4 Tell every node where localhost:$registryPort is"
    # Inside a node "localhost" is the node itself. This file redirects the name to the registry container.
    $directory = "/etc/containerd/certs.d/localhost:$registryPort"
    foreach ($node in (kind get nodes --name $cluster)) {
        docker exec $node mkdir -p $directory
        docker exec $node sh -c "printf '[host.\`"http://${registryName}:5000\`"]\n' > $directory/hosts.toml"
    }
    # The nodes live on the Docker network "kind"; the registry must be on it too.
    if ((docker inspect -f '{{json .NetworkSettings.Networks.kind}}' $registryName) -eq 'null') {
        docker network connect kind $registryName
    }

    Write-Host '4/4 Give the local Jenkins (if it runs) access to the cluster'
    if ((docker inspect -f '{{.State.Running}}' ledgerpay-jenkins 2>$null) -eq 'true') {
        if ((docker inspect -f '{{json .NetworkSettings.Networks.kind}}' ledgerpay-jenkins) -eq 'null') {
            docker network connect kind ledgerpay-jenkins
        }
        # "--internal" = a kubeconfig that uses the address of the API server INSIDE the Docker network.
        # Written to a file and copied, because piping text into "docker exec" from PowerShell 5.1 adds a byte-order mark.
        $kubeconfig = Join-Path $env:TEMP 'ledgerpay-kubeconfig-internal'
        $text = (kind get kubeconfig --internal --name $cluster) -join "`n"
        [IO.File]::WriteAllText($kubeconfig, $text + "`n", (New-Object Text.UTF8Encoding($false)))
        docker exec ledgerpay-jenkins mkdir -p /var/jenkins_home/.kube
        docker cp $kubeconfig ledgerpay-jenkins:/var/jenkins_home/.kube/config | Out-Null
        docker exec -u root ledgerpay-jenkins sh -c 'chown jenkins:jenkins /var/jenkins_home/.kube/config && chmod 600 /var/jenkins_home/.kube/config'
        Remove-Item $kubeconfig
        Write-Host '    Jenkins can now deploy (build with DEPLOY=true)'
    } else {
        Write-Host '    Jenkins is not running - skipped'
    }

    Write-Host ''
    kubectl --context "kind-$cluster" get nodes
    Write-Host ''
    Write-Host 'Cluster is ready. Next: .\scripts\k8s-deploy.ps1'
} finally {
    Pop-Location
}

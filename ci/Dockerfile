# ci/Dockerfile - Jenkins agent image for Terratest (plan Appendix C).
# Used as the "terratest" container of the Kubernetes pod template.
# Build + push to Docker Hub:
#   docker login
#   docker build --platform linux/amd64 -t docker.io/slovink/terratest-agent:1.0 ci/
#   docker push docker.io/slovink/terratest-agent:1.0
FROM golang:1.24-bookworm

ARG TF_VERSION=1.9.5
ARG TFLINT_VERSION=v0.53.0
ARG GOTESTSUM_VERSION=v1.12.0

RUN apt-get update && apt-get install -y --no-install-recommends \
      unzip curl git make jq ca-certificates gnupg apt-transport-https \
 && curl -fsSL https://releases.hashicorp.com/terraform/${TF_VERSION}/terraform_${TF_VERSION}_linux_amd64.zip -o /tmp/tf.zip \
 && unzip /tmp/tf.zip -d /usr/local/bin && rm /tmp/tf.zip \
 && curl -fsSL https://github.com/terraform-linters/tflint/releases/download/${TFLINT_VERSION}/tflint_linux_amd64.zip -o /tmp/tflint.zip \
 && unzip /tmp/tflint.zip -d /usr/local/bin && rm /tmp/tflint.zip \
 && curl -fsSL https://packages.cloud.google.com/apt/doc/apt-key.gpg | gpg --dearmor -o /usr/share/keyrings/cloud.google.gpg \
 && echo "deb [signed-by=/usr/share/keyrings/cloud.google.gpg] https://packages.cloud.google.com/apt cloud-sdk main" \
      > /etc/apt/sources.list.d/google-cloud-sdk.list \
 && apt-get update && apt-get install -y --no-install-recommends \
      google-cloud-cli google-cloud-cli-gke-gcloud-auth-plugin kubectl \
 && rm -rf /var/lib/apt/lists/*

RUN GOBIN=/usr/local/bin go install gotest.tools/gotestsum@${GOTESTSUM_VERSION}

ENV TF_PLUGIN_CACHE_DIR=/cache/terraform-plugins \
    GOMODCACHE=/cache/go-mod \
    USE_GKE_GCLOUD_AUTH_PLUGIN=True
RUN mkdir -p /cache/terraform-plugins /cache/go-mod && chmod -R 777 /cache

# shellcheck shell=bash
# Per-repository settings of the CI scripts. Each can be overridden by an environment variable of
# the same name in the CI tool.

# Image name in the GitOps repository's kustomization (images[].name).
APP_NAME="${APP_NAME:-meal-api}"
# Registry and image repository the image is pushed to and pulled from.
REGISTRY="${REGISTRY:-ghcr.io}"
IMAGE_REPO="${IMAGE_REPO:-ghcr.io/quangnguyen-pnj/meal-api}"
# Link shown in the registry; GHCR also uses it to connect the package to this repository.
SOURCE_URL="${SOURCE_URL:-https://github.com/quangnguyen-pnj/meal-ordering-backend}"
# GitOps repository Argo CD watches (https URL, no credentials) and its branch.
GITOPS_REPO="${GITOPS_REPO:-https://github.com/quangnguyen-pnj/meal-ordering-gitops.git}"
GITOPS_BRANCH="${GITOPS_BRANCH:-main}"

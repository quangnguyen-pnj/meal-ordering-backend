#!/usr/bin/env bash
# Stage 3 – deploy by GitOps: write the new image tag into envs/<env>/kustomization.yaml of the
# GitOps repository and push. Argo CD sees the commit and rolls the cluster out; CI never talks to
# the cluster, so it can run anywhere that reaches the Git server.
#   GITOPS_TOKEN=… ci/deploy.sh uat
# GITOPS_USERNAME: "x-access-token" for a GitHub token (default); the account name for a Bitbucket
# app password or a GitLab token.
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
source "$ROOT/ci/config.sh"

env="${1:-${DEPLOY_ENV:-uat}}"
[[ "$env" =~ ^[a-z0-9-]+$ ]] || die "bad environment name: $env"
require GITOPS_REPO GITOPS_TOKEN
GITOPS_USERNAME="${GITOPS_USERNAME:-x-access-token}"

# The token goes in a header, never in the URL, so it cannot show up in git's messages.
auth="Authorization: Basic $(printf '%s:%s' "$GITOPS_USERNAME" "$GITOPS_TOKEN" | base64 | tr -d '\n')"
git_remote() { git -c "http.extraHeader=$auth" "$@"; }

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
log "clone $GITOPS_REPO ($GITOPS_BRANCH)"
git_remote clone --quiet --depth 1 --branch "$GITOPS_BRANCH" "$GITOPS_REPO" "$work"
cd "$work"
git config user.name "${GIT_AUTHOR_NAME:-meal-ci}"
git config user.email "${GIT_AUTHOR_EMAIL:-meal-ci@users.noreply.github.com}"

file="envs/$env/kustomization.yaml"
[[ -f "$file" ]] || die "$file not found in the GitOps repository"

# Rewrite newTag of the images[] entry named $APP_NAME. The tag is quoted: a commit such as
# 1234e5678901 would otherwise be read as a number.
set_tag() {
  awk -v name="$APP_NAME" -v tag="$IMAGE_TAG" '
    $0 ~ "^[[:space:]]*-[[:space:]]+name:[[:space:]]*\"?" name "\"?[[:space:]]*$" { inblock = 1; print; next }
    inblock && /^[[:space:]]*-[[:space:]]/ { inblock = 0 }
    inblock && /^[[:space:]]*newTag:/ { sub(/newTag:.*/, "newTag: \"" tag "\""); found = 1; inblock = 0 }
    { print }
    END { if (!found) exit 3 }
  ' "$file" > "$file.new" || die "no images entry with name $APP_NAME and a newTag in $file"
  mv "$file.new" "$file"
}

for attempt in 1 2 3 4 5; do
  set_tag
  if git diff --quiet; then
    log "$env already runs $APP_NAME:$IMAGE_TAG"
    exit 0
  fi
  git commit --quiet -am "deploy($env): $APP_NAME $IMAGE_TAG" \
    -m "Source: $SOURCE_URL/commit/$GIT_SHA"
  if git_remote push --quiet origin "HEAD:$GITOPS_BRANCH"; then
    log "$env -> $APP_NAME:$IMAGE_TAG (Argo CD syncs it)"
    exit 0
  fi
  # Another pipeline (the other app) pushed first: start again from its commit.
  log "push rejected, retrying ($attempt/5)"
  git_remote fetch --quiet --depth 1 origin "$GITOPS_BRANCH"
  git reset --quiet --hard FETCH_HEAD
  sleep $((attempt * 2))
done
die "could not push to $GITOPS_REPO"

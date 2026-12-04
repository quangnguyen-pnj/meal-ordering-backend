#!/usr/bin/env bash
# Stage 2 – build the runtime image and push it, tagged with the commit (IMAGE_TAG).
#   REGISTRY_USERNAME=… REGISTRY_PASSWORD=… ci/build-push.sh
# Without REGISTRY_PASSWORD it builds only (useful locally); PUSH=false does the same.
# EXTRA_TAGS="a b" adds more tags (e.g. a release version) to the same image.
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
source "$ROOT/ci/config.sh"

image="$IMAGE_REPO:$IMAGE_TAG"
tags=(-t "$image")
for t in ${EXTRA_TAGS:-}; do tags+=(-t "$IMAGE_REPO:$t"); done

log "build $image"
docker build --progress=plain "${tags[@]}" \
  --label "org.opencontainers.image.source=$SOURCE_URL" \
  --label "org.opencontainers.image.revision=$GIT_SHA" \
  --label "org.opencontainers.image.created=$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  .

if [[ "${PUSH:-true}" != "true" || -z "${REGISTRY_PASSWORD:-}" ]]; then
  log "built only, no push (PUSH=${PUSH:-true}; REGISTRY_PASSWORD $([[ -n "${REGISTRY_PASSWORD:-}" ]] && echo set || echo unset))"
  exit 0
fi

require REGISTRY_USERNAME
printf '%s' "$REGISTRY_PASSWORD" | docker login "$REGISTRY" -u "$REGISTRY_USERNAME" --password-stdin
docker push "$image"
for t in ${EXTRA_TAGS:-}; do docker push "$IMAGE_REPO:$t"; done
log "pushed $image"

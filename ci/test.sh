#!/usr/bin/env bash
# Stage 1 – checks. Builds the Dockerfile's "test" target, which runs every check of the
# repository inside the build, so the runner needs Docker only (no JDK, Node or database).
#   ci/test.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
source "$ROOT/ci/config.sh"

log "checks of $APP_NAME at ${GIT_SHA:0:12}"
docker build --target test --progress=plain -t "$APP_NAME:test-$IMAGE_TAG" .
log "checks passed"

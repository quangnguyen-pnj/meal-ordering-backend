# shellcheck shell=bash
# Shared helpers for the CI scripts. Every CI tool (GitHub Actions, Bitbucket Pipelines, Jenkins,
# GitLab CI, a laptop…) runs the same scripts; the pipeline files only set variables and call them.
# A runner needs: bash, git, and Docker with BuildKit. Nothing else.
set -euo pipefail

export DOCKER_BUILDKIT=1

log() { printf '\033[1;34m[ci]\033[0m %s\n' "$*" >&2; }
die() { printf '\033[1;31m[ci] ERROR:\033[0m %s\n' "$*" >&2; exit 1; }

require() {
  local name
  for name in "$@"; do
    [[ -n "${!name:-}" ]] || die "variable $name is required"
  done
}

# Repository root, whatever the directory the CI tool starts in.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# The commit being built: each CI tool names it differently; fall back to git.
GIT_SHA="${GIT_SHA:-${GITHUB_SHA:-${BITBUCKET_COMMIT:-${CI_COMMIT_SHA:-${GIT_COMMIT:-$(git rev-parse HEAD)}}}}}"
# Immutable image tag: the first 12 characters of the commit. Same value in every job of a run.
IMAGE_TAG="${IMAGE_TAG:-${GIT_SHA:0:12}}"

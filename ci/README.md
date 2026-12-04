# CI/CD – meal-api

Pipeline không phụ thuộc công cụ CI: toàn bộ logic nằm trong các script `ci/*.sh`. File pipeline của từng
công cụ (`.github/workflows/ci-cd.yml`, `bitbucket-pipelines.yml`) chỉ đặt biến môi trường rồi gọi script.
Muốn chuyển sang Jenkins, GitLab CI, Azure DevOps… chỉ cần gọi đúng 3 lệnh dưới đây.

Runner chỉ cần **bash, git và Docker (BuildKit)**: không cần JDK, Node hay database.

| Bước | Lệnh | Việc làm |
| ---- | ---- | -------- |
| 1. Checks | `ci/test.sh` | `docker build --target test`: Spotless, compile, unit + integration tests (`./mvnw verify`, embedded PostgreSQL) |
| 2. Image | `ci/build-push.sh` | build image runtime, tag = 12 ký tự đầu của commit, push lên registry |
| 3. Deploy | `ci/deploy.sh uat` | ghi tag mới vào `envs/uat/kustomization.yaml` của repo GitOps và push; Argo CD tự sync |

Pull request: chỉ bước 1. Push lên `main`: cả 3 bước. CI **không** cần truy cập cluster
(192.168.5.28 nằm trong mạng nội bộ): Argo CD trong cluster tự kéo thay đổi từ repo GitOps.

## Biến môi trường

| Biến | Bước | Mặc định / ghi chú |
| ---- | ---- | ------------------ |
| `REGISTRY_USERNAME`, `REGISTRY_PASSWORD` | 2 | Tài khoản push image. GitHub Actions: `github.actor` + `GITHUB_TOKEN`. Công cụ khác: một GitHub PAT (classic) có quyền `write:packages` (secured). Không đặt mật khẩu thì chỉ build, không push. |
| `GITOPS_TOKEN` | 3 | Token ghi được repo GitOps (secured). GitHub: fine-grained PAT, chỉ repo `meal-ordering-gitops`, quyền *Contents: Read and write*. |
| `GITOPS_USERNAME` | 3 | `x-access-token` (GitHub). Repo GitOps trên Bitbucket/GitLab: tên tài khoản của app password/token. |
| `GITOPS_REPO`, `GITOPS_BRANCH` | 3 | Xem `ci/config.sh` (`https://github.com/quangnguyen-pnj/meal-ordering-gitops.git`, `main`). |
| `REGISTRY`, `IMAGE_REPO`, `APP_NAME`, `SOURCE_URL` | 2, 3 | Xem `ci/config.sh` (`ghcr.io/quangnguyen-pnj/meal-api`). |
| `IMAGE_TAG` | 2, 3 | 12 ký tự đầu của commit (tự đọc `GITHUB_SHA`, `BITBUCKET_COMMIT`, `CI_COMMIT_SHA`, `GIT_COMMIT` hoặc `git rev-parse`). |
| `EXTRA_TAGS` | 2 | Tag bổ sung, ví dụ `EXTRA_TAGS=v1.2.0` khi release. |

## Chạy trên máy cá nhân

```bash
ci/test.sh                      # checks giống hệt CI
PUSH=false ci/build-push.sh     # build image, không push
```

## Thêm một công cụ CI khác (ví dụ Jenkins)

```groovy
pipeline {
  agent { label 'docker' }
  stages {
    stage('Checks') { steps { sh 'ci/test.sh' } }
    stage('Image')  { when { branch 'main' }
      environment { GHCR = credentials('ghcr') }   // GHCR_USR / GHCR_PSW
      steps { sh 'REGISTRY_USERNAME=$GHCR_USR REGISTRY_PASSWORD=$GHCR_PSW ci/build-push.sh' } }
    stage('Deploy UAT') { when { branch 'main' }
      environment { GITOPS_TOKEN = credentials('gitops-token') }
      steps { sh 'ci/deploy.sh uat' } }
  }
}
```

Hướng dẫn đầy đủ (Kubernetes, Argo CD, secret, TLS, domain UAT): README của repo `meal-ordering-gitops`.

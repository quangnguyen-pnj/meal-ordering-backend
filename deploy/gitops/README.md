# meal-ordering-gitops

Trạng thái mong muốn (Kubernetes manifests, Kustomize) của hệ thống đặt cơm PNJP. **Argo CD** theo dõi
repo này và tự áp vào cluster; CI của hai repo ứng dụng chỉ sửa image tag ở đây. Không ai cần
`kubectl apply` tay, ngoại trừ các secret (mục 3.4).

| Môi trường | Địa chỉ | Thành phần |
| ---------- | ------- | ---------- |
| UAT – web  | `https://pnjp-datcom-uat.pnj.com.vn:8010` (192.168.5.28:8010) | `/` → web, `/api` → API |
| UAT – API  | `https://pnjp-datcom-api-uat.pnj.com.vn:8011` (192.168.5.28:8011) | mọi đường dẫn → API |

## 1. Kiến trúc

```
 meal-ordering-backend ─┐  ci/test.sh → ci/build-push.sh ──► ghcr.io/quangnguyen-pnj/meal-api:<sha>
 meal-ordering-frontend ┘                └─ ci/deploy.sh ──► ghcr.io/quangnguyen-pnj/meal-web:<sha>
          (GitHub Actions | Bitbucket |        │
           Jenkins | máy cá nhân…)             ▼ commit "newTag: <sha>"
                                     meal-ordering-gitops (repo này)
                                               │ Argo CD kéo về (pull), tự sync
                                               ▼
 ┌──────────────────── cluster K8s, namespace meal-uat ──────────────────────────┐
 │  Service meal-gateway (externalIPs 192.168.5.28 :8010, :8011)                  │
 │      └► nginx (TLS) ── /      ─► meal-web :3000 ──(SSR)──┐                      │
 │                     └─ /api/  ─► meal-api :3001 ◄────────┘──► meal-postgres     │
 └───────────────────────────────────────────────────────────────────────────────┘
```

Vì sao có gateway nginx: API không bật CORS và cookie phiên là `SameSite=Lax`, nên trình duyệt phải gọi
web và `/api` **cùng một origin** (`pnjp-datcom-uat…:8010`). Domain API riêng (`:8011`) vẫn mở cho kiểm
thử API trực tiếp / tích hợp khác, nhưng web không dùng nó.

Vì sao CI không deploy thẳng vào cluster: cluster ở mạng nội bộ 192.168.x, runner cloud (GitHub,
Bitbucket) không vào được. Với GitOps, CI chỉ cần tới được Git và registry; Argo CD trong cluster tự kéo.
Đổi công cụ CI không ảnh hưởng gì phía cluster.

## 2. Cấu trúc repo

| Đường dẫn | Nội dung |
| --------- | -------- |
| `base/` | Deployment + Service của `meal-api`, `meal-web`, `meal-gateway` – giống nhau ở mọi môi trường |
| `components/postgres/` | PostgreSQL 17 (StatefulSet + PVC 10Gi) trong cluster – tuỳ chọn theo môi trường |
| `envs/uat/kustomization.yaml` | Namespace, **image tag (CI sửa)**, bật postgres, ConfigMap, patch Service |
| `envs/uat/api.env` | Cấu hình không bí mật của API (`NODE_ENV=production`, `APP_BASE_URL`, `ENTRA_MODE`…) |
| `envs/uat/gateway.conf` | nginx của gateway: TLS, server_name, định tuyến |
| `envs/uat/gateway-service.yaml` | Cách publish ra 192.168.5.28:8010/8011 |
| `argocd/` | `AppProject` `meal` và `Application` `meal-uat` |

## 3. Cài đặt lần đầu

Thứ tự: repo → Argo CD → secret → Application → CI. Các lệnh `kubectl` chạy bằng tài khoản admin cluster.

### 3.1. Repo GitOps

Tạo repo **private** `quangnguyen-pnj/meal-ordering-gitops` (rỗng), rồi đẩy nội dung thư mục này lên
nhánh `main`.

### 3.2. Argo CD

Nếu cluster chưa có Argo CD:

```bash
kubectl create namespace argocd
kubectl apply -n argocd --server-side -f https://raw.githubusercontent.com/argoproj/argo-cd/stable/manifests/install.yaml
kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d; echo
kubectl -n argocd port-forward svc/argocd-server 8443:443    # UI: https://localhost:8443 (admin)
```

Cho Argo CD đọc repo private: tạo một **fine-grained PAT chỉ đọc** (repo `meal-ordering-gitops`,
*Contents: Read-only*), rồi:

```bash
argocd login localhost:8443 --username admin --insecure
argocd repo add https://github.com/quangnguyen-pnj/meal-ordering-gitops.git \
  --username x-access-token --password '<PAT chỉ đọc>'
```

Cluster cần ra được Internet tới `github.com` (Argo CD) và `ghcr.io` (kéo image).

### 3.3. Namespace

```bash
kubectl create namespace meal-uat
```

### 3.4. Secret (tạo tay, không bao giờ commit)

Tạo các file tạm trên máy admin, `chmod 600`, xoá ngay sau khi tạo secret.

**a. Kéo image từ GHCR** – PAT (classic) chỉ có quyền `read:packages`:

```bash
kubectl -n meal-uat create secret docker-registry ghcr-pull \
  --docker-server=ghcr.io --docker-username=<github-user> --docker-password='<PAT read:packages>'
```

**b. Chứng chỉ TLS** cho 2 domain (file `.crt` gồm cả chain trung gian). Dùng chung một cert wildcard
`*.pnj.com.vn` thì chỉ định cùng file cho cả hai:

```bash
kubectl -n meal-uat create secret tls meal-web-tls --cert=pnjp-datcom-uat.crt     --key=pnjp-datcom-uat.key
kubectl -n meal-uat create secret tls meal-api-tls --cert=pnjp-datcom-api-uat.crt --key=pnjp-datcom-api-uat.key
```

**c. PostgreSQL trong cluster** (bỏ qua nếu dùng DB ngoài, xem mục 4.2). Dùng mật khẩu hex để không
phải URL-encode trong `DATABASE_URL`:

```bash
PG_PASSWORD="$(openssl rand -hex 24)"
kubectl -n meal-uat create secret generic meal-postgres \
  --from-literal=POSTGRES_USER=meal --from-literal=POSTGRES_PASSWORD="$PG_PASSWORD" --from-literal=POSTGRES_DB=meal
```

**d. Secret của API** – mọi biến bí mật / chưa biết trước (tên biến như `.env.example` của backend):

```bash
cat > meal-api.env <<EOF
DATABASE_URL=postgresql://meal:${PG_PASSWORD}@meal-postgres:5432/meal?schema=public
SESSION_SECRET=$(openssl rand -hex 32)
ENTRA_TENANT_ID=<tenant id>
ENTRA_CLIENT_ID=<client id của app registration UAT>
ENTRA_CLIENT_SECRET=<client secret>
DMP_BASE_URL=<url DMP>
DMP_SERVICE_EMAIL=<tài khoản dịch vụ DMP>
DMP_SERVICE_PASSWORD=<mật khẩu>
DMP_COMPANY_CODE=<mã công ty>
EOF
chmod 600 meal-api.env
kubectl -n meal-uat create secret generic meal-api-env --from-env-file=meal-api.env
shred -u meal-api.env
```

Không viết giá trị trong dấu nháy: `--from-env-file` giữ nguyên dấu nháy. Đổi một giá trị sau này:
tạo lại secret (`kubectl -n meal-uat delete secret meal-api-env` rồi lệnh trên) và
`kubectl -n meal-uat rollout restart deploy/meal-api`.

### 3.5. Entra ID (đăng nhập Microsoft)

Trong app registration của UAT, thêm Redirect URI (Web):
`https://pnjp-datcom-uat.pnj.com.vn:8010/api/auth/entra/callback` – phải trùng **đúng** giá trị
`ENTRA_REDIRECT_URI` trong `envs/uat/api.env`.

### 3.6. Application Argo CD

```bash
kubectl apply -f argocd/project.yaml -f argocd/meal-uat.yaml
```

Từ đây Argo CD tự sync `envs/uat`. Trước khi CI chạy lần đầu, tag là `set-by-ci` nên pod `meal-api` /
`meal-web` báo `ImagePullBackOff` – bình thường, chạy pipeline (3.7) là hết.

### 3.7. CI

Chi tiết biến: `ci/README.md` của mỗi repo ứng dụng. Cần cho **cả hai** repo:

**GitHub Actions** (`.github/workflows/ci-cd.yml` đã có sẵn):
1. Tạo fine-grained PAT *chỉ cho repo `meal-ordering-gitops`*, quyền *Contents: Read and write*.
2. Repo → Settings → Environments → tạo `uat` → thêm secret `GITOPS_TOKEN` = PAT trên.
   (Tuỳ chọn: *Required reviewers* để mỗi lần deploy UAT phải có người duyệt.)
3. Push image dùng `GITHUB_TOKEN` sẵn có, không cần cấu hình. Sau lần push đầu, vào package
   `meal-api` / `meal-web` trên GitHub để kiểm tra quyền (mặc định private).

**Bitbucket Pipelines** (`bitbucket-pipelines.yml` đã có sẵn, dùng khi repo được mirror/chuyển sang Bitbucket):
1. Repository settings → Pipelines → bật Pipelines.
2. Repository variables: `REGISTRY_USERNAME` (user GitHub), `REGISTRY_PASSWORD` (*secured*, PAT classic
   `write:packages`).
3. Deployments → tạo môi trường `uat` → biến `GITOPS_TOKEN` (*secured*). Nếu repo GitOps cũng ở
   Bitbucket: `GITOPS_REPO=https://bitbucket.org/<workspace>/meal-ordering-gitops.git`,
   `GITOPS_USERNAME=<user Bitbucket>`, `GITOPS_TOKEN=<app password, quyền Repositories: Write>` và
   đổi `repoURL` trong `argocd/`.

## 4. Lựa chọn hạ tầng

### 4.1. Cách mở 192.168.5.28:8010/8011

Mặc định (`envs/uat/gateway-service.yaml`) dùng **`externalIPs`**: kube-proxy nhận lưu lượng tới
192.168.5.28:8010/8011 trên node có IP đó và chuyển tới pod gateway ở bất kỳ node nào. Không phải đổi cấu
hình cluster. Điều kiện: 192.168.5.28 là IP của một node, không tiến trình nào trên node đó đang chiếm
8010/8011 (ví dụ bản Docker Compose cũ), và cluster không bật admission plugin
`DenyServiceExternalIPs` (Cilium không kube-proxy: cần `externalIPs.enabled=true`).

Kiểm tra: `kubectl -n meal-uat get svc meal-gateway` phải thấy `EXTERNAL-IP 192.168.5.28`, rồi
`curl -k https://192.168.5.28:8010/api/health`.

Phương án khác – thay nội dung `envs/uat/gateway-service.yaml`:

- **MetalLB / LoadBalancer**: bỏ `externalIPs`, thêm `type: LoadBalancer` và
  `loadBalancerIP: 192.168.5.28` (hoặc annotation `metallb.universe.tf/loadBalancerIPs: 192.168.5.28`).
  192.168.5.28 không được là IP của node khi dùng MetalLB L2.
- **NodePort**: chỉ dùng được khi kube-apiserver có `--service-node-port-range` chứa 8010–8011; thêm
  `type: NodePort` và `nodePort: 8010` / `8011` cho từng port.
- **hostPort**: thêm vào Deployment gateway `hostPort: 8010/8011` cho 2 container port và
  `nodeSelector: {kubernetes.io/hostname: <tên node 192.168.5.28>}`; khi đó đặt
  `strategy: {type: Recreate}` vì hai pod không giữ chung một hostPort được.

### 4.2. Database

Mặc định PostgreSQL chạy trong cluster (`components/postgres`, PVC 10Gi theo StorageClass mặc định – cần
cluster có StorageClass). Argo CD không bao giờ xoá StatefulSet này (`Prune=false`) và PVC luôn được giữ.
Nên có backup định kỳ (`pg_dump` qua CronJob hoặc snapshot volume).

Dùng PostgreSQL 17 ngoài cluster: xoá dòng `- ../../components/postgres` trong
`envs/uat/kustomization.yaml`, bỏ bước 3.4c, và đặt `DATABASE_URL` trỏ tới server đó.

### 4.3. Domain và port

`APP_BASE_URL` / `ENTRA_REDIRECT_URI` trong `envs/uat/api.env` đang có `:8010` vì người dùng vào thẳng
192.168.5.28:8010. Nếu sau này có reverse proxy/F5 nhận cổng 443 rồi chuyển tới 8010, bỏ `:8010` ở hai
biến này, ở Redirect URI của Entra và ở `error_page 497` trong `gateway.conf`.

## 5. Vận hành

| Việc | Cách làm |
| ---- | -------- |
| Xem trạng thái | UI Argo CD, hoặc `argocd app get meal-uat`, `kubectl -n meal-uat get pods` |
| Log | `kubectl -n meal-uat logs deploy/meal-api -f` (tương tự `meal-web`, `meal-gateway`) |
| Rollback | `git revert <commit deploy(uat): …>` trong repo này rồi push – Argo CD đưa về tag cũ |
| Deploy một tag cụ thể | Sửa `newTag` trong `envs/uat/kustomization.yaml` rồi push, hoặc `IMAGE_TAG=<tag> ci/deploy.sh uat` từ repo ứng dụng |
| Đổi cấu hình API | Sửa `envs/uat/api.env` rồi push: ConfigMap đổi tên (hash) nên pod tự khởi động lại |
| Đổi secret | Mục 3.4, rồi `kubectl rollout restart` |
| Migration DB | Flyway chạy khi `meal-api` khởi động; lỗi migration → pod không Ready, bản cũ vẫn phục vụ |

Không sửa tài nguyên bằng `kubectl edit`: `selfHeal` của Argo CD sẽ đưa về đúng nội dung Git.

### Thêm môi trường production

1. Sao chép `envs/uat` → `envs/prod`, sửa namespace, domain, `api.env`, `gateway.conf`, cách publish.
2. Sao chép `argocd/meal-uat.yaml` → `argocd/meal-prod.yaml` (`path: envs/prod`, namespace `meal-prod`);
   với production nên bỏ `automated` để sync bằng tay.
3. Đưa đúng image đã test ở UAT lên prod, không build lại: `IMAGE_TAG=<tag đang chạy ở UAT> ci/deploy.sh prod`
   (có thể thêm thành bước chạy tay trong pipeline).

## 6. Sự cố thường gặp

| Hiện tượng | Nguyên nhân thường gặp |
| ---------- | ---------------------- |
| `ImagePullBackOff` | Tag `set-by-ci` (CI chưa chạy), hoặc secret `ghcr-pull` sai/hết hạn |
| Gateway `ContainerCreating` | Thiếu secret `meal-web-tls` / `meal-api-tls` |
| `meal-api` khởi động rồi thoát | Thiếu biến: log ghi rõ (vd. `ENTRA_CLIENT_SECRET is required when ENTRA_MODE=oidc`, `COOKIE_SECURE=true is required in production`) |
| `meal-api` không Ready | `/api/health` chỉ OK khi DB trả lời: kiểm tra `DATABASE_URL`, pod `meal-postgres` |
| Đăng nhập Microsoft báo redirect URI sai | `ENTRA_REDIRECT_URI` khác Redirect URI đăng ký ở Entra |
| Đăng nhập xong vẫn bị đẩy về `/login` | Mở web qua origin khác `APP_BASE_URL` (vd. IP thay vì domain), hoặc qua HTTP |
| Không vào được 192.168.5.28:8010 | Mục 4.1 |
| CI: `push rejected` lặp lại | `GITOPS_TOKEN` thiếu quyền ghi, hoặc nhánh `main` của repo này bị branch protection chặn |

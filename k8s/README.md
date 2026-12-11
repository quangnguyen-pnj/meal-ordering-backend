# Kubernetes deployment – meal-api

The API runs on Kubernetes, deployed by Argo CD from this repository (GitOps). The web
(`meal-web`, repository meal-ordering-frontend) has the same layout in its own `k8s/` and deploys into
the same namespace.

```
k8s/
  base/                 Deployment meal-api (probes, resources, non-root), ClusterIP Service meal-api-service:3001
  components/postgres/  PostgreSQL 17 in the cluster (StatefulSet meal-postgres + PVC, Service meal-postgres:5432)
  overlays/local/       kind cluster "plc": development mode, components/postgres with a 1Gi volume
  overlays/uat/         UAT: ConfigMap, Service on 192.168.5.28:8011 (externalIPs), image set by CI,
                        components/postgres with a 5Gi volume
  overlays/prod/        production placeholder (TODOs only)
  argocd/               Argo CD Applications: meal-api-uat (auto-sync), meal-api-prod (manual, placeholder)
  jobs/                 one-off Jobs run by hand, never by Argo CD: seed-demo-data.yaml (fake UAT data)
```

## Architecture (UAT)

```
browser ──https──> 192.168.1.69  company reverse proxy: http -> https redirect, TLS ends here
                     │
                     ├─ pnjp-datcom-uat.pnj.com.vn      ──http──> 192.168.5.28:8010  Service meal-web-public (externalIPs)
                     │                                              └─> pod meal-web: nginx :8080
                     │                                                    ├─ /      -> Next.js 127.0.0.1:3000 (same pod)
                     │                                                    └─ /api/  -> meal-api-service:3001
                     │
                     └─ pnjp-datcom-api-uat.pnj.com.vn  ──http──> 192.168.5.28:8011  Service meal-api-public (externalIPs)
                                                                    └─> pod meal-api :3001 (direct access, /api/openapi.json)

namespace meal-uat:  meal-web, meal-web-service:8080, meal-api, meal-api-service:3001,
                     meal-postgres (StatefulSet, PVC data-meal-postgres-0, Service meal-postgres:5432)
meal-api ──DATABASE_URL (Secret meal-api-secrets)──> meal-postgres:5432
```

The UAT database runs inside the cluster for now (`k8s/components/postgres`). Nobody backs it up
automatically (see [Database](#database-uat)); move to a company PostgreSQL server when one exists.

- Users only use the web domain. The browser calls the same-origin `/api`, which nginx sends to the
  API; Next.js calls the API server-side at `http://meal-api-service:3001` (`API_INTERNAL_URL`).
- Inside the cluster everything is plain HTTP. There is no TLS, cert-manager or HTTPS listener here.
- The proxy must send `X-Forwarded-Proto: https` (and `X-Forwarded-Host`). nginx passes them on, and
  the API (`server.forward-headers-strategy: native`, Tomcat RemoteIpValve) trusts them from private
  addresses only: 10/8, 172.16/12, 192.168/16, 100.64/10, 127/8 (Spring Boot defaults, not
  overridden). The pod network and 192.168.1.69 are inside those ranges.
- `COOKIE_SECURE=true`: the browser only sends the session cookie over https, which is what it uses.

## First-time setup (UAT)

Order matters: the Secrets before the API, the API before the web.

1. **Platform team checks** (see the open questions below): how Services are published on
   192.168.5.28:8010/8011, whether the nodes can pull from the insecure registry 192.168.5.28:5000
   (and `postgres:17-alpine` from Docker Hub), that the cluster has a default StorageClass for the
   database volume (`kubectl get storageclass` shows one marked `(default)`), and the Argo CD
   project and destination.
2. **Self-hosted runner** in the company LAN (below), registered for both repositories.
3. **Repository settings** (Settings > Secrets and variables > Actions), in both repositories:
   variables `REGISTRY=192.168.5.28:5000` and `IMAGE_REPOSITORY=192.168.5.28:5000/meal-api` (here) /
   `192.168.5.28:5000/meal-web` (frontend); secrets `REGISTRY_USERNAME`/`REGISTRY_PASSWORD` only if
   the registry needs a login. Environments `uat` and `production` are created automatically on the
   first run; add required reviewers to `production` if wanted.
4. **First release**: push to main (or re-run the workflow). CI pushes `meal-api:uat-<sha7>` and
   commits the tag into `k8s/overlays/uat/kustomization.yaml`. Until then the overlay names the image
   tag `bootstrap`, which does not exist (pods would sit in ImagePullBackOff).
5. **Namespace and Secrets**:
   ```bash
   kubectl create namespace meal-uat
   ```
   Then the two Secrets (next section).
6. **Argo CD** (https://pnjp-argocd-uat.pnj.com.vn): connect this repository (Settings >
   Repositories), then New App > Edit as YAML with `k8s/argocd/meal-api-uat.yaml`. Then the same
   for the web with meal-ordering-frontend's `k8s/argocd/meal-web-uat.yaml`.
7. Check: `https://pnjp-datcom-api-uat.pnj.com.vn/api/health` answers `{"status":"ok"}`, and
   `https://pnjp-datcom-uat.pnj.com.vn` shows the sign-in page.

### Secrets meal-postgres and meal-api-secrets

Never in Git, and Argo CD does not manage them (it never prunes or overwrites them). Until both
exist in `meal-uat`, the pods stay in `CreateContainerConfigError: secret "..." not found`; once
they exist, the kubelet starts the pods by itself within a minute or two.

Run this on a Linux or macOS shell (Git Bash works) with `kubectl` pointed at the UAT cluster. The
values go into files **outside the repository** (so they stay out of the shell history and Git),
and the files are deleted afterwards:

```bash
# Hex only: safe inside a URL, so DATABASE_URL needs no escaping.
DB_PASSWORD=$(openssl rand -hex 24)

cat > /tmp/meal-postgres.env <<EOF
POSTGRES_USER=meal
POSTGRES_PASSWORD=${DB_PASSWORD}
POSTGRES_DB=meal
EOF

cat > /tmp/meal-api-secrets.env <<EOF
SESSION_SECRET=$(openssl rand -hex 32)
DATABASE_URL=postgresql://meal:${DB_PASSWORD}@meal-postgres:5432/meal?schema=public
ENTRA_TENANT_ID=<tenant id of the Entra app registration>
ENTRA_CLIENT_ID=<client id>
ENTRA_CLIENT_SECRET=<client secret>
DMP_SERVICE_EMAIL=
DMP_SERVICE_PASSWORD=
SEED_INITIAL_PIN=$(shuf -i 100000-999999 -n 1)
EOF
# Replace the three <...> Entra values in /tmp/meal-api-secrets.env with a text editor first.
grep SEED_INITIAL_PIN /tmp/meal-api-secrets.env   # note the demo PIN (section "Demo data (UAT)")

kubectl -n meal-uat create secret generic meal-postgres --from-env-file=/tmp/meal-postgres.env
kubectl -n meal-uat create secret generic meal-api-secrets --from-env-file=/tmp/meal-api-secrets.env
rm /tmp/meal-postgres.env /tmp/meal-api-secrets.env
unset DB_PASSWORD
```

- `ENTRA_*` are required: UAT runs with `NODE_ENV=production` and `ENTRA_MODE=oidc`, and the API
  refuses to start without them (mock sign-in is not allowed in production). **No Entra app
  registration yet?** Put `not-configured` in all three: the API starts (it contacts Microsoft only
  when someone presses the Microsoft button, which then fails with an error), and employee code +
  PIN sign-in works. Replace them once the registration exists.
- `DMP_SERVICE_*` stay empty while `DMP_MODE=mock`.
- `SEED_INITIAL_PIN` is only read by the demo-data Job (below): the starting PIN of every fake
  employee. The API itself never seeds in production.
- The database user, password and name must be the same in both Secrets.

To change a value in meal-api-secrets: `kubectl -n meal-uat delete secret meal-api-secrets`, create
it again, then `kubectl -n meal-uat rollout restart deployment/meal-api` (a Secret change does not
restart pods).

**meal-postgres is read once.** PostgreSQL creates the user and database from it only on its first
start, when the volume is empty. Changing the Secret later does not change the database password;
change it in PostgreSQL (`ALTER USER meal PASSWORD '...'` through `kubectl exec`), then in both
Secrets.

### Database (UAT)

PostgreSQL 17 runs in `meal-uat` as the StatefulSet `meal-postgres`, data on the PVC
`data-meal-postgres-0` (5Gi, the cluster's default StorageClass). Argo CD applies it in sync wave -1
and waits until it is ready before it starts meal-api, whose Flyway then creates every table on the
first start. Nothing to run by hand.

- **The data survives** pod restarts, redeploys and even deleting the Argo CD app: nobody but a
  person running `kubectl delete pvc` removes the PVC.
- **No automatic backup.** Take one before anything risky:
  ```bash
  kubectl -n meal-uat exec meal-postgres-0 -- pg_dump -U meal -d meal --format=custom > meal-uat.dump
  ```
  Restore into an empty database with `pg_restore`. TODO(platform): a scheduled backup, or a company
  PostgreSQL server.
- **A PVC stuck in Pending** means the cluster has no default StorageClass. Ask the platform team
  for one, or set `storageClassName` in `k8s/components/postgres/postgres.yaml`.
- **Moving to a company server later**: take a `pg_dump`, restore it there, set `DATABASE_URL` in
  meal-api-secrets to the new server, and remove `components/postgres` from the UAT overlay. No code
  change.
- **Look inside**: `kubectl -n meal-uat exec -it meal-postgres-0 -- psql -U meal -d meal`.

### Demo data (UAT)

On its own, UAT starts with **no data at all**: Flyway creates only the tables, the API never seeds
in production, and the nightly DMP sync (`sync-org-employees`, 02:00) only syncs factories that
already exist. So nobody can sign in. Until the real DMP sync is ready (open question 14),
`k8s/jobs/seed-demo-data.yaml` fills the database with the **development demo data**: 1 factory,
1 canteen, 4 floors, 10 cost centers, a 6-level org tree, 1,700 **fake** employees and the demo
accounts with their roles. Run it once, after meal-api is running (so the tables exist and the image
is known):

```bash
IMAGE=$(kubectl -n meal-uat get deployment meal-api -o jsonpath='{.spec.template.spec.containers[0].image}')
sed "s|image: meal-api|image: ${IMAGE}|" k8s/jobs/seed-demo-data.yaml | kubectl -n meal-uat apply -f -
kubectl -n meal-uat wait --for=condition=complete job/meal-api-seed-demo-data --timeout=300s
kubectl -n meal-uat logs job/meal-api-seed-demo-data | grep 'Seed complete'
```

It prints `Seed complete: 44 org units, 1700 employees, 4 role assignments` and exits; Kubernetes
deletes the finished Job a day later. Running it again only adds what is missing. If it fails with
`SEED_INITIAL_PIN must be exactly 6 digits`, add the PIN to the Secret and run it again:

```bash
kubectl -n meal-uat patch secret meal-api-secrets --type merge -p '{"stringData":{"SEED_INITIAL_PIN":"<6 digits>"}}'
kubectl -n meal-uat delete job meal-api-seed-demo-data
```

**Signing in.** Fake employees have fake e-mail addresses (`@pnjp.test`), so the Microsoft button
cannot match them. Use **employee code + PIN** on https://pnjp-datcom-uat.pnj.com.vn, with the
`SEED_INITIAL_PIN`; every account must choose its own PIN at the first sign-in.

| Employee code | Demo role |
|---|---|
| PNJP000001 | employee |
| PNJP000002 | department admin (production) |
| PNJP000003 | HC admin |
| PNJP000004 | system admin (`FIRST_SYSTEM_ADMIN_CODE`) |
| PNJP000005 | department admin (jewelry) |

**Security.** UAT is reachable by anyone on the company network, and every fake account starts with
the same PIN. Use a random PIN (the Secret recipe above does), keep it to the testers, and sign in as
PNJP000004 first so the system admin's PIN is changed before anyone else tries it. Five wrong PINs
lock an account for 15 minutes (settings `pin.maxAttempts`, `pin.lockMinutes`).

**Moving to real data.** The fake factory, org tree and employees must not be mixed with DMP's real
ones. Before switching UAT to `DMP_MODE=http`, start from an empty database: delete the Argo CD app's
PostgreSQL data (`kubectl -n meal-uat delete statefulset meal-postgres` then
`kubectl -n meal-uat delete pvc data-meal-postgres-0`, and let Argo CD create both again), or point
`DATABASE_URL` at the company server.

The non-secret settings are in `overlays/uat/kustomization.yaml` (`configMapGenerator`); a change
there gets a new ConfigMap name and rolls the pods by itself.

If the registry needs credentials for pulls:

```bash
kubectl -n meal-uat create secret docker-registry registry-credentials \
  --docker-server=192.168.5.28:5000 --docker-username=<user> --docker-password=<password>
```

and uncomment the `imagePullSecrets` patch in both UAT overlays.

## Self-hosted GitHub runner

GitHub-hosted runners cannot reach 192.168.5.28:5000, so the release job runs on a runner inside the
company network. Pull-request checks stay on `ubuntu-latest`; only pushes to main and `v*` tags use
the self-hosted runner, so code from a fork's pull request never runs on it.

1. A Linux x64 machine in the LAN that reaches `http://192.168.5.28:5000/v2/` and github.com, with
   Docker Engine, git and curl. Check the registry: `curl http://192.168.5.28:5000/v2/_catalog`.
2. Docker must allow the plain-HTTP registry. `/etc/docker/daemon.json`:
   ```json
   { "insecure-registries": ["192.168.5.28:5000"] }
   ```
   then `sudo systemctl restart docker`. (The workflow also tells BuildKit, which pushes from its own
   container, through `buildkitd-config-inline`.)
3. Register it: Settings > Actions > Runners > New self-hosted runner (or at the organisation, then
   give both repositories access to its runner group), and follow the commands shown there. The
   default labels `self-hosted`, `Linux`, `X64` match the workflow's `["self-hosted","linux"]`.
   Run it as a service (`sudo ./svc.sh install && sudo ./svc.sh start`) as a user in the `docker` group.
4. Different labels? Set the repository variable `RELEASE_RUNNER_LABELS`, e.g.
   `["self-hosted","linux","pnjp-lan"]`. It is the only place to change.

## How a release flows

```
push to main ─> CI: ./mvnw -B verify (ubuntu-latest)
             └> release (self-hosted): docker build ─> push 192.168.5.28:5000/meal-api:uat-<sha7>
                ─> yq writes newTag into k8s/overlays/uat/kustomization.yaml
                ─> commit "chore(deploy): meal-api uat -> uat-<sha7> [skip ci]" to main (GITHUB_TOKEN)
                ─> Argo CD meal-api-uat sees the commit and syncs (automated, prune, selfHeal)
                ─> rolling update: new pod starts (Flyway migrates), becomes ready, old pod stops

git tag v1.2.0 on a main commit && git push origin v1.2.0
             ─> same build, image prod-v1.2.0, k8s/overlays/prod on main
             ─> Argo CD meal-api-prod shows OutOfSync; a person reviews the diff and presses Sync
```

Commits that only touch `k8s/`, `docs/` or Markdown build nothing; Argo CD applies manifest changes
directly. Roll back by reverting the overlay commit (or pointing `newTag` at an older image) on main.

## Replicas

UAT runs 1 replica. Checked for more than one:

- **Sessions** are rows in PostgreSQL (`AuthSession`, `SessionService`), not memory: any pod can serve
  any request. The Entra sign-in transaction is a signed cookie (HMAC with `SESSION_SECRET`), also
  stateless.
- **Scheduled jobs**: every `@Scheduled` method in `Jobs` (sync-org-employees, menu-publish-warning,
  close-week, reselect-deadline, poll-attendance, sync-leave, close-day) has `@SchedulerLock`, through
  the `shedlock` table with database time.
- **Flyway** takes a PostgreSQL advisory lock while migrating, so two pods starting together migrate
  once. (A rolling update already runs two pods side by side for a moment.)

So the API can run several replicas. Before doing it in production, also mind that every replica
opens its own Hikari pool (10 connections by default) against the database's connection limit, and
that a migration that is not backwards compatible breaks the old pod during the rollout.

## Local cluster (kind)

Uses the existing kind cluster `plc` (context `kind-plc`, Traefik Gateway API on host port 8082) in
its own namespace `meal-local`; nothing of PLC is touched.

```bash
# in meal-ordering-backend
docker build -t meal-api:local .
kind load docker-image meal-api:local --name plc
kubectl --context kind-plc create namespace meal-local
kubectl --context kind-plc apply -k k8s/overlays/local
# in meal-ordering-frontend
docker build -t meal-web:local .
kind load docker-image meal-web:local --name plc
kubectl --context kind-plc apply -k k8s/overlays/local
```

Open http://meal.localhost:8082 and sign in with "Đăng nhập Microsoft" (mock page: type e.g.
`an.nguyen@pnjp.test`) or a PIN (initial PIN 123456). On the very first start the API may restart a
few times while PostgreSQL initialises its volume. Remove everything with
`kubectl --context kind-plc delete namespace meal-local`.

## Open questions for the platform team

1. **API domain**: we were given `pnjp-datcom-api-uat.com.vn`, which does not resolve;
   `pnjp-datcom-api-uat.pnj.com.vn` does and is used here. Which is right?
2. **Publishing on 192.168.5.28:8010 / :8011**: the cluster has no LoadBalancer implementation (a
   LoadBalancer Service stayed `<pending>`), so meal-web-public and meal-api-public use
   `externalIPs: [192.168.5.28]`. Is 192.168.5.28 a cluster node, and does the cluster allow
   externalIPs (no `DenyServiceExternalIPs`)? If not: NodePort (30000-32767, the proxy then targets
   that port) or a route through the existing Traefik. Only `overlays/uat/service-public.yaml` changes.
3. **Registry 192.168.5.28:5000**: do the cluster nodes trust it as an insecure (HTTP) registry for
   pulls (containerd `hosts.toml` / k3s `registries.yaml`)? Does it need credentials (push or pull)?
4. **Self-hosted GitHub runner** inside the LAN: who hosts it, at repository or organisation level?
5. **Argo CD**: which project, and which destination cluster (is UAT the cluster Argo CD runs in)?
   May an Application create its namespace (`CreateNamespace=true`)?
6. **Namespace naming**: is `meal-uat` (both apps in one namespace) acceptable?
7. **UAT PostgreSQL**: UAT runs its own PostgreSQL in the cluster for now. Is there a default
   StorageClass, and is its storage durable (not a node's local disk that disappears with the
   node)? Is there a company PostgreSQL server (version 17) with backups to move to, and who
   creates the user?
8. **Secret management**: plain `kubectl create secret` for now. Sealed Secrets, External Secrets or
   SOPS?
9. **Forwarded headers**: does the proxy at 192.168.1.69 send `X-Forwarded-Proto: https` and
   `X-Forwarded-Host` (and keep `Host`)? Without `X-Forwarded-Proto` the API sees plain http.
10. **Entra**: is `https://pnjp-datcom-uat.pnj.com.vn/api/auth/entra/callback` registered as a redirect
    URI of the app registration (tenant, client id and secret go into the Secret)?
11. **Branch protection**: may `github-actions[bot]` push the overlay commit to main? If main is
    protected, allow it (or move manifests to a separate branch/repository).
12. **Repository URLs**: the clones point at personal forks (`quangnguyen-pnj/...`). Argo CD and the
    runner should use the organisation repositories (assumed `project-pnjp/meal-ordering-*`).
13. **Production**: domains, cluster, registry, database, exposure, Entra registration. Everything in
    `overlays/prod` and `argocd/*-prod.yaml` is a placeholder.
14. **UAT data**: with `NODE_ENV=production` the seed refuses to run, so UAT starts with an empty
    database. How are the factory, the org tree and the first system admin created (DMP sync needs
    the DMP service account, the DMP UAT URL and the company code, open question Q1)? Until then
    `DMP_MODE=mock` and fake data from `k8s/jobs/seed-demo-data.yaml` ("Demo data (UAT)").

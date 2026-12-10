# Kubernetes deployment – meal-api

The API runs on Kubernetes, deployed by Argo CD from this repository (GitOps). The web
(`meal-web`, repository meal-ordering-frontend) has the same layout in its own `k8s/` and deploys into
the same namespace.

```
k8s/
  base/                 Deployment meal-api (probes, resources, non-root), ClusterIP Service meal-api-service:3001
  overlays/local/       kind cluster "plc": development mode, its own PostgreSQL 17 (StatefulSet + PVC)
  overlays/uat/         UAT: ConfigMap, LoadBalancer Service on port 8011, image set by CI
  overlays/prod/        production placeholder (TODOs only)
  argocd/               Argo CD Applications: meal-api-uat (auto-sync), meal-api-prod (manual, placeholder)
```

## Architecture (UAT)

```
browser ──https──> 192.168.1.69  company reverse proxy: http -> https redirect, TLS ends here
                     │
                     ├─ pnjp-datcom-uat.pnj.com.vn      ──http──> 192.168.5.28:8010  Service meal-web-public (LoadBalancer)
                     │                                              └─> pod meal-web: nginx :8080
                     │                                                    ├─ /      -> Next.js 127.0.0.1:3000 (same pod)
                     │                                                    └─ /api/  -> meal-api-service:3001
                     │
                     └─ pnjp-datcom-api-uat.pnj.com.vn  ──http──> 192.168.5.28:8011  Service meal-api-public (LoadBalancer)
                                                                    └─> pod meal-api :3001 (direct access, /api/openapi.json)

namespace meal-uat:  meal-web, meal-web-service:8080, meal-api, meal-api-service:3001
meal-api ──> company PostgreSQL (DATABASE_URL in Secret meal-api-secrets)
```

- Users only use the web domain. The browser calls the same-origin `/api`, which nginx sends to the
  API; Next.js calls the API server-side at `http://meal-api-service:3001` (`API_INTERNAL_URL`).
- Inside the cluster everything is plain HTTP. There is no TLS, cert-manager or HTTPS listener here.
- The proxy must send `X-Forwarded-Proto: https` (and `X-Forwarded-Host`). nginx passes them on, and
  the API (`server.forward-headers-strategy: native`, Tomcat RemoteIpValve) trusts them from private
  addresses only: 10/8, 172.16/12, 192.168/16, 100.64/10, 127/8 (Spring Boot defaults, not
  overridden). The pod network and 192.168.1.69 are inside those ranges.
- `COOKIE_SECURE=true`: the browser only sends the session cookie over https, which is what it uses.

## First-time setup (UAT)

Order matters: the Secret before the API, the API before the web.

1. **Platform team checks** (see the open questions below): how Services are published on
   192.168.5.28:8010/8011, whether the nodes can pull from the insecure registry 192.168.5.28:5000,
   the UAT PostgreSQL database, and the Argo CD project and destination.
2. **Self-hosted runner** in the company LAN (below), registered for both repositories.
3. **Repository settings** (Settings > Secrets and variables > Actions), in both repositories:
   variables `REGISTRY=192.168.5.28:5000` and `IMAGE_REPOSITORY=192.168.5.28:5000/meal-api` (here) /
   `192.168.5.28:5000/meal-web` (frontend); secrets `REGISTRY_USERNAME`/`REGISTRY_PASSWORD` only if
   the registry needs a login. Environments `uat` and `production` are created automatically on the
   first run; add required reviewers to `production` if wanted.
4. **First release**: push to main (or re-run the workflow). CI pushes `meal-api:uat-<sha7>` and
   commits the tag into `k8s/overlays/uat/kustomization.yaml`. Until then the overlay names the image
   tag `bootstrap`, which does not exist (pods would sit in ImagePullBackOff).
5. **Namespace and Secret**:
   ```bash
   kubectl create namespace meal-uat
   ```
   Then the Secret (next section).
6. **Argo CD** (https://pnjp-argocd-uat.pnj.com.vn): connect this repository (Settings >
   Repositories), then New App > Edit as YAML with `k8s/argocd/meal-api-uat.yaml`. Then the same
   for the web with meal-ordering-frontend's `k8s/argocd/meal-web-uat.yaml`.
7. Check: `https://pnjp-datcom-api-uat.pnj.com.vn/api/health` answers `{"status":"ok"}`, and
   `https://pnjp-datcom-uat.pnj.com.vn` shows the sign-in page.

### Secret meal-api-secrets

Never in Git. Write the values into a file **outside the repository** (so they stay out of the shell
history), create the Secret, then delete the file:

```bash
cat > /tmp/meal-api-secrets.env <<'EOF'
SESSION_SECRET=<64 hex characters: openssl rand -hex 32>
ENTRA_TENANT_ID=<tenant id of the Entra app registration>
ENTRA_CLIENT_ID=<client id>
ENTRA_CLIENT_SECRET=<client secret>
DATABASE_URL=postgresql://<user>:<password>@<host>:5432/<database>?schema=public
DMP_SERVICE_EMAIL=<DMP service account, empty while DMP_MODE=mock>
DMP_SERVICE_PASSWORD=<DMP service account password, empty while DMP_MODE=mock>
SEED_INITIAL_PIN=<6 digits; unused in production, where the seed refuses to run>
EOF
kubectl -n meal-uat create secret generic meal-api-secrets --from-env-file=/tmp/meal-api-secrets.env
rm /tmp/meal-api-secrets.env
```

To change a value: `kubectl -n meal-uat delete secret meal-api-secrets`, create it again, then
`kubectl -n meal-uat rollout restart deployment/meal-api` (a Secret change does not restart pods).
Argo CD does not manage this Secret, so it never prunes or overwrites it.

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
2. **Publishing on 192.168.5.28:8010 / :8011**: what is the cluster (k3s, kubeadm, RKE2…) and its
   LoadBalancer implementation (k3s ServiceLB, MetalLB with 192.168.5.28 in a pool, none)? If none,
   should we use NodePort (is 8010/8011 in the node-port range?), a Gateway listener, or hostPort?
   Only `overlays/uat/service-public.yaml` changes.
3. **Registry 192.168.5.28:5000**: do the cluster nodes trust it as an insecure (HTTP) registry for
   pulls (containerd `hosts.toml` / k3s `registries.yaml`)? Does it need credentials (push or pull)?
4. **Self-hosted GitHub runner** inside the LAN: who hosts it, at repository or organisation level?
5. **Argo CD**: which project, and which destination cluster (is UAT the cluster Argo CD runs in)?
   May an Application create its namespace (`CreateNamespace=true`)?
6. **Namespace naming**: is `meal-uat` (both apps in one namespace) acceptable?
7. **UAT PostgreSQL**: which server and database, who creates the user, and how is it backed up?
   PostgreSQL 17 is what the API is tested with.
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
    `DMP_MODE=mock`.

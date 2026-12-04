# deploy/

`gitops/` là nội dung khởi tạo của repo **meal-ordering-gitops** (Kubernetes manifests mà Argo CD theo
dõi). Nó tạm nằm ở đây vì repo đó chưa được tạo. Sau khi tạo repo private `meal-ordering-gitops` và
đẩy nội dung thư mục này lên nhánh `main`, xoá thư mục `deploy/` khỏi repo này: từ đó repo GitOps là
nơi duy nhất giữ manifests (CI ghi image tag vào đó).

```bash
cp -r deploy/gitops /tmp/meal-ordering-gitops && cd /tmp/meal-ordering-gitops
git init -b main && git add -A && git commit -m "Initial manifests: UAT"
git remote add origin https://github.com/quangnguyen-pnj/meal-ordering-gitops.git && git push -u origin main
```

Hướng dẫn đầy đủ: [gitops/README.md](gitops/README.md).
